// SPDX-License-Identifier: AGPL-3.0-or-later
// Pure leaf ARM64 gates for per-app icon mask control in com.miui.home:
//   - `theme_stylize_gate` replaces `b.eq apply_branch` in `ThemeIconSource.stylize`.
//     mode 1 (skip): passthrough (no mask/border) for listed apps; stock behavior for others.
//     mode 2 (force): force `IconComposer.applyStyle` for listed apps so stock squircle mask applies.
//     mode 3 (skip_all): passthrough for every app icon in com.miui.home.
//   - `composer_nomask_gate` replaces `tbnz w1, #4, themed_branch` in `IconComposer.applyStyle`.
//     mode 1 (skip): return input `ui.Image` directly via `_returnAsync` for listed apps.
//     mode 3 (skip_all): return input `ui.Image` directly when `packageName` is non-null
//     (preserving null-package callers such as `ImageTransformUtil.fileToImage`).
//
// Preserves x15, x17..x30, sp, and all SIMD registers; uses only scratch regs x0..x14, x16.
.text
.p2align 2

// ThemeIconSource.stylize (`b.eq apply_branch`):
//   w0  = LegacyStyledIconQuirk result (Dart true = x22 + 0x20)
//   x17 = fallthrough address (`gate_addr + 4`, passthrough branch)
//   x22 = Dart NULL, x28 = Dart compressed heap base, x29 = Dart FP
.hidden theme_stylize_gate
.global theme_stylize_gate
.type theme_stylize_gate, %function
theme_stylize_gate:
    hint #38

    // Capture original `cmp w0, (x22 + 0x20)` decision into w13 (1 = applyStyle, 0 = passthrough).
    add  x16, x22, #0x20
    cmp  w0, w16
    cset w13, eq

    // Single atomic acquire read of `app_nomask_active_slot`:
    //   bits [2:1] = mode (0=disabled, 1=skip, 2=force, 3=skip_all)
    //   bit  [0]   = active buffer slot (0 or 1)
    adrp x9, app_nomask_active_slot
    add  x9, x9, :lo12:app_nomask_active_slot
    ldar w10, [x9]
    lsr  w14, w10, #1                  // w14 = mode
    cbz  w14, .Ltheme_stock
    cmp  w14, #3
    b.eq .Ltheme_matched               // mode 3 (skip_all) -> skip applyStyle for all theme icons

    // Compute active table buffer base in x9 before clobbering w10.
    and  w10, w10, #1
    adrp x9, app_nomask_buf
    add  x9, x9, :lo12:app_nomask_buf
    add  x9, x9, x10, lsl #17          // slot * 131072

    // Load IconLoadContext: ctx = *(x29 + theme_ctx_off).
    adrp  x0, app_nomask_theme_ctx_off
    add   x0, x0, :lo12:app_nomask_theme_ctx_off
    ldrsw x16, [x0]
    cbz   x16, .Ltheme_stock
    ldr   x10, [x29, x16]              // x10 = ctx
    cmp   w10, w22
    b.eq  .Ltheme_stock
    tbz   w10, #0, .Ltheme_stock

    // Load pkg_str = decompress(*(ctx + theme_pkg_off)).
    adrp  x0, app_nomask_theme_pkg_off
    add   x0, x0, :lo12:app_nomask_theme_pkg_off
    ldrsw x16, [x0]
    cmp   x16, #7
    b.lt  .Ltheme_stock
    ldr   w0, [x10, x16]
    add   x0, x0, x28, lsl #32
    cmp   w0, w22
    b.eq  .Ltheme_stock
    tbz   w0, #0, .Ltheme_stock
    ldur  w12, [x0, #7]                // Smi length
    tbnz  w12, #0, .Ltheme_stock
    asr   w12, w12, #1
    cmp   w12, #1
    b.lt  .Ltheme_stock
    cmp   w12, #255
    b.gt  .Ltheme_stock
    mov   x11, x0                      // x11 = pkg_str
    ldur  x8, [x11, #-1]
    ubfx  x8, x8, #12, #20             // x8 = OneByteString classId

    // Load optional act_str = decompress(*(ctx + theme_act_off)).
    mov   w4, #0                       // w4 = act_len (0 if absent/non-OneByteString)
    mov   x7, #0
    adrp  x0, app_nomask_theme_act_off
    add   x0, x0, :lo12:app_nomask_theme_act_off
    ldrsw x16, [x0]
    cmp   x16, #7
    b.lt  .Ltheme_scan
    ldr   w0, [x10, x16]
    add   x0, x0, x28, lsl #32
    cmp   w0, w22
    b.eq  .Ltheme_scan
    tbz   w0, #0, .Ltheme_scan
    ldur  x2, [x0, #-1]
    ubfx  x2, x2, #12, #20
    cmp   x2, x8
    b.ne  .Ltheme_scan
    ldur  w2, [x0, #7]
    tbnz  w2, #0, .Ltheme_scan
    asr   w2, w2, #1
    cmp   w2, #1
    b.lt  .Ltheme_scan
    cmp   w2, #512
    b.gt  .Ltheme_scan
    mov   x7, x0                       // x7 = act_str
    mov   w4, w2                       // w4 = act_len

.Ltheme_scan:
    // Entry layout: [u16 pkg_len][u16 act_len (0=wildcard)][pkg ASCII][act ASCII][0..1 pad]
    ldrh  w0, [x9, #0]
    cbz   w0, .Ltheme_stock
    ldrh  w5, [x9, #2]

    add   w2, w0, w5
    add   w2, w2, #5
    and   w2, w2, #0xfffffffe
    add   x2, x9, x2                   // x2 = next entry

    cmp   w0, w12
    b.ne  .Ltheme_advance

    // Compare packageName ASCII bytes.
    add   x3, x9, #4
    add   x6, x11, #15
    mov   w10, #0
.Ltheme_cmp_pkg:
    ldrb  w16, [x3, x10]
    ldrb  w1, [x6, x10]
    cmp   w16, w1
    b.ne  .Ltheme_advance
    add   w10, w10, #1
    cmp   w10, w0
    b.lt  .Ltheme_cmp_pkg

    // Wildcard activity (entry_act_len == 0) matches any/null activity.
    cbz   w5, .Ltheme_matched
    cmp   w5, w4
    b.ne  .Ltheme_advance

    // Compare exact activityName ASCII bytes.
    add   x3, x3, x0                   // &entry.act[0]
    add   x6, x7, #15
    mov   w10, #0
.Ltheme_cmp_act:
    ldrb  w16, [x3, x10]
    ldrb  w1, [x6, x10]
    cmp   w16, w1
    b.ne  .Ltheme_advance
    add   w10, w10, #1
    cmp   w10, w5
    b.lt  .Ltheme_cmp_act

.Ltheme_matched:
    adrp  x9, app_nomask_hit
    add   x9, x9, :lo12:app_nomask_hit
    stlr  w14, [x9]
    cmp   w14, #2
    b.eq  .Ltheme_apply                // mode 2 (force)       -> force applyStyle
    b     .Ltheme_passthrough          // mode 1/3 (skip/all)  -> skip applyStyle

.Ltheme_advance:
    mov   x9, x2
    b     .Ltheme_scan

.Ltheme_stock:
    cbz   w13, .Ltheme_passthrough

.Ltheme_apply:
    adrp  x16, app_nomask_theme_apply_delta
    add   x16, x16, :lo12:app_nomask_theme_apply_delta
    ldrsw x16, [x16]
    add   x16, x17, x16
    br    x16

.Ltheme_passthrough:
    br    x17
.size theme_stylize_gate, .-theme_stylize_gate

// IconComposer.applyStyle (`tbnz w1, #4, themed_branch`):
//   x0  = IconConfig._instance (preserved onto stock exit)
//   w1  = IconConfig.isFullMask Dart bool (bit 4 == 0 => true => fall through to renderWithPathMask)
//   x17 = fallthrough address (`gate_addr + 4`, renderWithPathMask branch)
//   x22 = Dart NULL, x29 = Dart FP
.p2align 2
.hidden composer_nomask_gate
.global composer_nomask_gate
.type composer_nomask_gate, %function
composer_nomask_gate:
    hint #38

    // Preserve x0 and full 64-bit x1 for stock exit.
    mov  x14, x0
    mov  x13, x1

    // Bypass IconComposer.applyStyle in skip (1) or skip_all (3) mode.
    adrp x9, app_nomask_active_slot
    add  x9, x9, :lo12:app_nomask_active_slot
    ldar w10, [x9]
    lsr  w3, w10, #1                   // w3 = mode (preserved until scan loop)
    cmp  w3, #1
    b.eq .Lcomp_check_pkg
    cmp  w3, #3
    b.ne .Lcomp_stock

.Lcomp_check_pkg:
    and  w10, w10, #1
    adrp x9, app_nomask_buf
    add  x9, x9, :lo12:app_nomask_buf
    add  x9, x9, x10, lsl #17          // slot * 131072

    // Load full 64-bit packageName pointer from stack slot [x29 + comp_pkg_off].
    // Always validate pkg_str even in skip_all mode so callers with packageName == null
    // (such as ImageTransformUtil.fileToImage) still execute stock applyStyle safely.
    adrp  x0, app_nomask_comp_pkg_off
    add   x0, x0, :lo12:app_nomask_comp_pkg_off
    ldrsw x16, [x0]
    cbz   x16, .Lcomp_stock
    ldr   x0, [x29, x16]
    cmp   w0, w22
    b.eq  .Lcomp_stock
    tbz   w0, #0, .Lcomp_stock
    ldur  w12, [x0, #7]
    tbnz  w12, #0, .Lcomp_stock
    asr   w12, w12, #1
    cmp   w12, #1
    b.lt  .Lcomp_stock
    cmp   w12, #255
    b.gt  .Lcomp_stock
    cmp   w3, #3
    b.eq  .Lcomp_matched               // mode 3 (skip_all) with valid packageName -> passthrough
    mov   x11, x0                      // x11 = pkg_str
    ldur  x8, [x11, #-1]
    ubfx  x8, x8, #12, #20             // x8 = OneByteString classId

    // Load optional full 64-bit activityName pointer from [x29 + comp_act_off].
    mov   w4, #0
    mov   x7, #0
    adrp  x0, app_nomask_comp_act_off
    add   x0, x0, :lo12:app_nomask_comp_act_off
    ldrsw x16, [x0]
    cbz   x16, .Lcomp_scan
    ldr   x0, [x29, x16]
    cmp   w0, w22
    b.eq  .Lcomp_scan
    tbz   w0, #0, .Lcomp_scan
    ldur  x2, [x0, #-1]
    ubfx  x2, x2, #12, #20
    cmp   x2, x8
    b.ne  .Lcomp_scan
    ldur  w2, [x0, #7]
    tbnz  w2, #0, .Lcomp_scan
    asr   w2, w2, #1
    cmp   w2, #1
    b.lt  .Lcomp_scan
    cmp   w2, #512
    b.gt  .Lcomp_scan
    mov   x7, x0                       // x7 = act_str
    mov   w4, w2                       // w4 = act_len

.Lcomp_scan:
    ldrh  w0, [x9, #0]
    cbz   w0, .Lcomp_stock
    ldrh  w5, [x9, #2]

    add   w2, w0, w5
    add   w2, w2, #5
    and   w2, w2, #0xfffffffe
    add   x2, x9, x2

    cmp   w0, w12
    b.ne  .Lcomp_advance

    add   x3, x9, #4
    add   x6, x11, #15
    mov   w10, #0
.Lcomp_cmp_pkg:
    ldrb  w16, [x3, x10]
    ldrb  w1, [x6, x10]
    cmp   w16, w1
    b.ne  .Lcomp_advance
    add   w10, w10, #1
    cmp   w10, w0
    b.lt  .Lcomp_cmp_pkg

    cbz   w5, .Lcomp_matched
    cmp   w5, w4
    b.ne  .Lcomp_advance

    add   x3, x3, x0
    add   x6, x7, #15
    mov   w10, #0
.Lcomp_cmp_act:
    ldrb  w16, [x3, x10]
    ldrb  w1, [x6, x10]
    cmp   w16, w1
    b.ne  .Lcomp_advance
    add   w10, w10, #1
    cmp   w10, w5
    b.lt  .Lcomp_cmp_act

.Lcomp_matched:
    // Load input `image` from [x29 + comp_img_off] and tail-return via `_returnAsync`.
    adrp  x1, app_nomask_comp_img_off
    add   x1, x1, :lo12:app_nomask_comp_img_off
    ldrsw x16, [x1]
    cbz   x16, .Lcomp_stock
    ldr   x0, [x29, x16]
    cmp   w0, w22
    b.eq  .Lcomp_stock

    adrp  x1, app_nomask_return_async
    add   x1, x1, :lo12:app_nomask_return_async
    ldar  x16, [x1]
    cbz   x16, .Lcomp_stock

    adrp  x9, app_nomask_hit
    add   x9, x9, :lo12:app_nomask_hit
    mov   w2, #3
    stlr  w2, [x9]
    br    x16

.Lcomp_advance:
    mov   x9, x2
    b     .Lcomp_scan

.Lcomp_stock:
    mov   x0, x14
    mov   x1, x13
    tbz   w1, #4, .Lcomp_path_mask
    adrp  x16, app_nomask_comp_themed_delta
    add   x16, x16, :lo12:app_nomask_comp_themed_delta
    ldrsw x16, [x16]
    add   x16, x17, x16
    br    x16

.Lcomp_path_mask:
    br    x17
.size composer_nomask_gate, .-composer_nomask_gate
.section .note.GNU-stack,"",%progbits
