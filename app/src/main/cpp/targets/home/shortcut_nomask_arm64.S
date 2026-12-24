// SPDX-License-Identifier: AGPL-3.0-or-later
// Pure leaf ARM64 gate replacing `tbnz w2, #4, stock_branch` inside
// com.miui.home's `UriIconMixin.setUriIconImage`. Forces `skipApplyStyle = true`
// ONLY for pinned shortcuts whose exact `(packageName, shortcutId)` appears in
// HyperChanger's active override table so adapted irregular shortcut icons render
// without a white rounded-rectangle backplate or system squircle clip, while
// unadapted shortcuts and unadapted normal apps retain HyperOS's stock mask.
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

    // 1. Honor stock `tbnz w2, #4, stock_branch`: if skipApplyStyle is already
    //    Dart true (bit 4 == 0), fall through immediately to skip applyStyle.
    tbz  w2, #4, .Lskip_style

    // 2. Acquire active slot & enabled flag (bit 1 = enabled, bit 0 = slot 0/1).
    adrp x9, shortcut_nomask_active_slot
    add  x9, x9, :lo12:shortcut_nomask_active_slot
    ldar w10, [x9]
    tbz  w10, #1, .Lstock

    // 3. Load ShortcutInfoModel: model = *(x29 + model_off).
    adrp  x9, shortcut_nomask_model_off
    add   x9, x9, :lo12:shortcut_nomask_model_off
    ldrsw x16, [x9]
    cbz   x16, .Lstock
    ldr   x10, [x29, x16]              // x10 = ShortcutInfoModel
    cmp   w10, w22
    b.eq  .Lstock
    tbz   w10, #0, .Lstock             // must be tagged Dart heap pointer

    // 4. Load pkg_str = decompress(*(model + pkg_off)) and validate OneByteString.
    adrp  x9, shortcut_nomask_pkg_off
    add   x9, x9, :lo12:shortcut_nomask_pkg_off
    ldrsw x16, [x9]
    cmp   x16, #8
    b.lt  .Lstock
    ldr   w0, [x10, x16]               // compressed packageName
    add   x0, x0, x28, lsl #32
    cmp   w0, w22
    b.eq  .Lstock
    tbz   w0, #0, .Lstock
    ldur  w12, [x0, #7]                // Smi length
    tbnz  w12, #0, .Lstock
    asr   w12, w12, #1
    cmp   w12, #1
    b.lt  .Lstock
    cmp   w12, #255
    b.gt  .Lstock
    mov   x11, x0                      // x11 = pkg_str
    ldur  x8, [x11, #-1]
    ubfx  x8, x8, #12, #20             // x8  = OneByteString classId

    // 5. Load id_str = decompress(*(model + id_off)) and validate String (1B or 2B).
    adrp  x9, shortcut_nomask_id_off
    add   x9, x9, :lo12:shortcut_nomask_id_off
    ldrsw x16, [x9]
    cmp   x16, #8
    b.lt  .Lstock
    ldr   w0, [x10, x16]               // compressed shortcutId
    add   x0, x0, x28, lsl #32
    cmp   w0, w22
    b.eq  .Lstock
    tbz   w0, #0, .Lstock
    ldur  w14, [x0, #7]                // Smi length
    tbnz  w14, #0, .Lstock
    asr   w14, w14, #1
    cmp   w14, #1
    b.lt  .Lstock
    cmp   w14, #512
    b.gt  .Lstock
    mov   x13, x0                      // x13 = id_str
    ldur  x0, [x13, #-1]
    ubfx  x0, x0, #12, #20             // id_str classId
    cmp   x8, x0
    cset  w4, ne                       // w4 = 1 if TwoByteString, 0 if OneByteString

    // 6. Compute pointer to active buffer in x9: shortcut_nomask_buf + (slot & 1) * 16384.
    adrp x9, shortcut_nomask_active_slot
    add  x9, x9, :lo12:shortcut_nomask_active_slot
    ldar w10, [x9]
    tbz  w10, #1, .Lstock
    and  w10, w10, #1
    adrp x9, shortcut_nomask_buf
    add  x9, x9, :lo12:shortcut_nomask_buf
    add  x9, x9, x10, lsl #14

.Lnext_entry:
    // Entry layout: [u16 pkg_len][u16 id_len][pkg ASCII (even-padded)][id utf16le]
    ldrh w0, [x9, #0]                  // w0 = entry_pkg_len
    cbz  w0, .Lstock                   // 0 = end of table
    ldrh w5, [x9, #2]                  // w5 = entry_id_len

    // Precompute next entry pointer in x2 so any mismatch advances cleanly.
    add  w2, w0, #1
    and  w2, w2, #0xfffffffe
    add  w2, w2, #4
    add  w2, w2, w5, lsl #1
    add  x2, x9, x2

    // Require exact length match on both packageName and shortcutId.
    cmp  w0, w12
    b.ne .Ladvance
    cmp  w5, w14
    b.ne .Ladvance

    // Compare packageName bytes.
    add  x3, x9, #4                    // entry pkg bytes
    add  x6, x11, #15                  // pkg_str data ([+0x0f])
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
    add  x3, x9, x3                    // x3 = &entry.id_utf16[0]
    add  x6, x13, #15                  // x6 = id_str data ([+0x0f])
    mov  w7, #0
.Lcmp_id:
    ldrh w16, [x3, x7, lsl #1]
    cbnz w4, .Lcmp_id_u16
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

    // Exact (packageName, shortcutId) match -> record hit and skip applyStyle!
    adrp x9, shortcut_nomask_hit
    add  x9, x9, :lo12:shortcut_nomask_hit
    mov  w16, #1
    stlr w16, [x9]

.Lskip_style:
    br   x17

.Ladvance:
    mov  x9, x2
    b    .Lnext_entry

.Lstock:
    adrp  x16, shortcut_nomask_stock_delta
    add   x16, x16, :lo12:shortcut_nomask_stock_delta
    ldrsw x16, [x16]
    add   x16, x17, x16
    br    x16
.size shortcut_nomask_gate, .-shortcut_nomask_gate
.section .note.GNU-stack,"",%progbits
