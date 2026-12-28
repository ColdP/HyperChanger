// SPDX-License-Identifier: AGPL-3.0-or-later
// Pure leaf ARM64 gate replacing `tbnz w2, #4, stock_branch` inside
// com.miui.home's `UriIconMixin.setUriIconImage`. Controls `skipApplyStyle`
// per pinned shortcut according to `shortcut_nomask_active_slot`:
//   bits [2:1] = mode (0=disabled, 1=skip, 2=force, 3=skip_all)
//   bit  [0]   = active double-buffer slot (0 or 1)
//
//   - mode 1 (skip):     forces `skipApplyStyle = true` for listed shortcuts.
//   - mode 2 (force):    forces `skipApplyStyle = false` for listed shortcuts
//                        (jumping straight to `call_decode` with `x4 = model, x2 = Dart false`)
//                        so stock HyperOS squircle masking applies.
//   - mode 3 (skip_all): forces `skipApplyStyle = true` for all shortcuts.
//
// Entry contract (reached via allocate_branch island):
//   x1  = uriDrawable (LIVE - MUST BE PRESERVED!)
//   d0  = width (LIVE - MUST BE PRESERVED!)
//   x2  = skipApplyStyle Dart bool (bit 4 == 0 => true => fall through to skip applyStyle)
//   x17 = fallthrough address (`gate_addr + 4`, sets skipApplyStyle = true)
//   x22 = Dart NULL singleton
//   x28 = Dart compressed-pointer heap base (upper 32 bits)
//   x29 = Dart FP
// Preserves x1, x15, x17..x30, sp, and all SIMD registers; uses only dead
// scratch regs x0, x2..x14, x16.
.text
.p2align 2
.hidden shortcut_nomask_gate
.global shortcut_nomask_gate
.type shortcut_nomask_gate, %function
shortcut_nomask_gate:
    hint #38

    // Capture original `skipApplyStyle` bit (1 if Dart true / skip, 0 if Dart false / stock).
    tst  w2, #0x10
    cset w4, eq                        // bit 0 temporarily = orig_skip

    // Single atomic acquire read of `shortcut_nomask_active_slot`:
    //   bits [2:1] = mode (0=disabled, 1=skip, 2=force, 3=skip_all)
    //   bit  [0]   = active buffer slot (0 or 1)
    adrp x9, shortcut_nomask_active_slot
    add  x9, x9, :lo12:shortcut_nomask_active_slot
    ldar w10, [x9]
    lsr  w5, w10, #1                   // w5 = mode
    cbz  w5, .Lorig_exit
    cmp  w5, #3
    b.eq .Lskip_all_hit

    // Fast path in skip mode (mode 1): if stock already skips applyStyle, skip immediately.
    cmp  w5, #1
    b.ne .Lpack_flags
    cbnz w4, .Lskip_style

.Lpack_flags:
    // Pack into w4 (preserved across table scan):
    //   bits [3:2] = mode (1=skip, 2=force)
    //   bit  [1]   = orig_skip
    //   bit  [0]   = id_is_two_byte (filled below)
    lsl  w4, w4, #1
    orr  w4, w4, w5, lsl #2

    // Compute active buffer pointer in x9 BEFORE clobbering w10.
    and  w10, w10, #1
    adrp x9, shortcut_nomask_buf
    add  x9, x9, :lo12:shortcut_nomask_buf
    add  x9, x9, x10, lsl #14          // slot * 16384

    // Load ShortcutInfoModel: model = *(x29 + model_off).
    adrp  x0, shortcut_nomask_model_off
    add   x0, x0, :lo12:shortcut_nomask_model_off
    ldrsw x16, [x0]
    cbz   x16, .Lorig_packed
    ldr   x10, [x29, x16]              // x10 = ShortcutInfoModel
    cmp   w10, w22
    b.eq  .Lorig_packed
    tbz   w10, #0, .Lorig_packed

    // Load pkg_str = decompress(*(model + pkg_off)) and validate OneByteString.
    adrp  x0, shortcut_nomask_pkg_off
    add   x0, x0, :lo12:shortcut_nomask_pkg_off
    ldrsw x16, [x0]
    cmp   x16, #7
    b.lt  .Lorig_packed
    ldr   w0, [x10, x16]
    add   x0, x0, x28, lsl #32
    cmp   w0, w22
    b.eq  .Lorig_packed
    tbz   w0, #0, .Lorig_packed
    ldur  w12, [x0, #7]                // Smi length
    tbnz  w12, #0, .Lorig_packed
    asr   w12, w12, #1
    cmp   w12, #1
    b.lt  .Lorig_packed
    cmp   w12, #255
    b.gt  .Lorig_packed
    mov   x11, x0                      // x11 = pkg_str
    ldur  x8, [x11, #-1]
    ubfx  x8, x8, #12, #20             // x8  = OneByteString classId

    // Load id_str = decompress(*(model + id_off)) and validate String (1B or 2B).
    adrp  x0, shortcut_nomask_id_off
    add   x0, x0, :lo12:shortcut_nomask_id_off
    ldrsw x16, [x0]
    cmp   x16, #7
    b.lt  .Lorig_packed
    ldr   w0, [x10, x16]
    add   x0, x0, x28, lsl #32
    cmp   w0, w22
    b.eq  .Lorig_packed
    tbz   w0, #0, .Lorig_packed
    ldur  w14, [x0, #7]                // Smi length
    tbnz  w14, #0, .Lorig_packed
    asr   w14, w14, #1
    cmp   w14, #1
    b.lt  .Lorig_packed
    cmp   w14, #512
    b.gt  .Lorig_packed
    mov   x13, x0                      // x13 = id_str
    ldur  x0, [x13, #-1]
    ubfx  x0, x0, #12, #20             // id_str classId
    cmp   x8, x0
    cset  w0, ne                       // 1 if TwoByteString, 0 if OneByteString
    orr   w4, w4, w0

.Lnext_entry:
    // Entry layout: [u16 pkg_len][u16 id_len][pkg ASCII (even-padded)][id utf16le]
    ldrh w0, [x9, #0]                  // w0 = entry_pkg_len
    cbz  w0, .Lorig_packed             // 0 = end of table
    ldrh w5, [x9, #2]                  // w5 = entry_id_len

    // Precompute next entry pointer in x2 so any mismatch advances cleanly.
    add  w2, w0, #1
    and  w2, w2, #0xfffffffe
    add  w2, w2, #4
    add  w2, w2, w5, lsl #1
    add  x2, x9, x2

    cmp  w0, w12
    b.ne .Ladvance
    cmp  w5, w14
    b.ne .Ladvance

    // Compare packageName bytes.
    add  x3, x9, #4
    add  x6, x11, #15
    mov  w7, #0
.Lcmp_pkg:
    ldrb w16, [x3, x7]
    ldrb w10, [x6, x7]
    cmp  w16, w10
    b.ne .Ladvance
    add  w7, w7, #1
    cmp  w7, w0
    b.lt .Lcmp_pkg

    // Compare shortcutId code units (against OneByteString or TwoByteString).
    add  w3, w0, #1
    and  w3, w3, #0xfffffffe
    add  w3, w3, #4
    add  x3, x9, x3
    add  x6, x13, #15
    mov  w7, #0
.Lcmp_id:
    ldrh w16, [x3, x7, lsl #1]
    tbnz w4, #0, .Lcmp_id_u16
    ldrb w10, [x6, x7]
    b    .Lcmp_id_check
.Lcmp_id_u16:
    ldrh w10, [x6, x7, lsl #1]
.Lcmp_id_check:
    cmp  w16, w10
    b.ne .Ladvance
    add  w7, w7, #1
    cmp  w7, w5
    b.lt .Lcmp_id

    // Exact (packageName, shortcutId) match -> dispatch by mode (w4 >> 2).
    lsr  w5, w4, #2
    adrp x9, shortcut_nomask_hit
    add  x9, x9, :lo12:shortcut_nomask_hit
    stlr w5, [x9]
    cmp  w5, #2
    b.eq .Lforce_style
    b    .Lskip_style

.Lskip_all_hit:
    adrp x9, shortcut_nomask_hit
    add  x9, x9, :lo12:shortcut_nomask_hit
    mov  w16, #3
    stlr w16, [x9]
    b    .Lskip_style

.Lforce_style:
    // Force `skipApplyStyle = false` (`x2 = x22 + 0x30`, `x4 = model`) and jump to `call_decode`.
    adrp  x0, shortcut_nomask_model_off
    add   x0, x0, :lo12:shortcut_nomask_model_off
    ldrsw x16, [x0]
    ldr   x4, [x29, x16]
    add   x2, x22, #0x30
    adrp  x16, shortcut_nomask_force_delta
    add   x16, x16, :lo12:shortcut_nomask_force_delta
    ldrsw x16, [x16]
    add   x16, x17, x16
    br    x16

.Ladvance:
    mov  x9, x2
    b    .Lnext_entry

.Lorig_exit:
    cbnz w4, .Lskip_style
    b    .Lstock

.Lorig_packed:
    tbnz w4, #1, .Lskip_style

.Lstock:
    adrp  x16, shortcut_nomask_stock_delta
    add   x16, x16, :lo12:shortcut_nomask_stock_delta
    ldrsw x16, [x16]
    add   x16, x17, x16
    br    x16

.Lskip_style:
    br   x17
.size shortcut_nomask_gate, .-shortcut_nomask_gate
.section .note.GNU-stack,"",%progbits
