// SPDX-License-Identifier: AGPL-3.0-or-later
// Dart AOT leaf for libapp.so 8.01.02.9239, after FolderGridView.build has
// produced its original viewport in x0. Object headers and fields below
// match this image's generated allocators and constructor stores.
.text
.p2align 2
.hidden folder_background_return
.global folder_background_return
.type folder_background_return, %function
folder_background_return:
    hint #38 // BTI JC, for the indirect branch from the island.
    tbz w0, #0, .Lreturn
    ldur w1, [x0, #-1]
    ubfx w1, w1, #12, #20
    // The original viewport's allocator has header 0x01f0031c.
    mov w2, #0x1f00
    cmp w1, w2
    b.ne .Lreturn
    ldp x1, x2, [x26, #0x60] // Dart thread's young-space top and end.
    adds x3, x1, #272
    b.cs .Lreturn
    cmp x2, x3
    b.ls .Lreturn

    // All objects are new-space allocations in a single reservation.
    // No runtime call or safepoint occurs between initialization and return.
    // Raw object layout within the reservation, including 8-byte headers.
    .equ fill, 0
    .equ stroke, 48
    .equ radius, 96
    .equ corners, 128
    .equ side, 160
    .equ shape, 192
    .equ decoration, 208
    .equ widget, 240

    .macro header offset, low, high
    mov w2, #\low
    movk w2, #\high, lsl #16
    str x2, [x1, #\offset]
    .endm

    // Color stores four doubles in a/r/g/b order and an sRGB reference.
    add x4, x27, #0xc, lsl #12
    ldr w4, [x4, #0x9f0]
    adr x5, .Lcolors
    // BlurUtilities caches the system setting here. Its observer updates this
    // slot on material_style changes. The value 1 is the Dart Smi 2.
    ldr x6, [x26, #0x78]
    ldr w6, [x6, #0x25c8]
    cmp w6, #2
    b.eq .Lpalette_ready
    adr x5, .Lfrost_colors
.Lpalette_ready:
    header fill, 0x531c, 0x24d
    ldp x6, x7, [x5]
    stp x6, x7, [x1, #fill + 8]
    ldp x6, x7, [x5, #16]
    stp x6, x7, [x1, #fill + 24]
    stp w4, wzr, [x1, #fill + 40]
    header stroke, 0x531c, 0x24d
    ldp x6, x7, [x5, #32]
    stp x6, x7, [x1, #stroke + 8]
    ldp x6, x7, [x5, #48]
    stp x6, x7, [x1, #stroke + 24]
    stp w4, wzr, [x1, #stroke + 40]

    header radius, 0x421c, 0x24e
    adrp x4, folder_background_radius
    add x4, x4, :lo12:folder_background_radius
    ldar w4, [x4]
    // Convert -64..96 to 0..80 logical pixels with 32 at the default 0.
    add w4, w4, #64
    scvtf d0, w4
    fmov d1, #0.5
    fmul d0, d0, d1
    fmov x4, d0
    stp x4, x4, [x1, #radius + 8]
    str xzr, [x1, #radius + 24]
    header corners, 0x721c, 0x16a
    add w4, w1, #radius + 1
    stp w4, w4, [x1, #corners + 8]
    stp w4, w4, [x1, #corners + 16]
    str xzr, [x1, #corners + 24]

    header side, 0xe21c, 0x19e
    add w4, w1, #stroke + 1
    str w4, [x1, #side + 8]
    ldp x6, x7, [x5, #64] // Width and inward stroke alignment.
    stur x6, [x1, #side + 12]
    add x4, x27, #0x66, lsl #12
    ldr w4, [x4, #0xdb8]
    str w4, [x1, #side + 20]
    str x7, [x1, #side + 24]
    // RoundedSuperellipseBorder(side, borderRadius).
    header shape, 0x611c, 0x171
    add w4, w1, #side + 1
    add w5, w1, #corners + 1
    stp w4, w5, [x1, #shape + 8]

    // ShapeDecoration(color, gradient, image, shadows, shape).
    header decoration, 0xb21c, 0x1ab
    add w4, w1, #fill + 1
    stp w4, w22, [x1, #decoration + 8]
    stp w22, w22, [x1, #decoration + 16]
    add w4, w1, #shape + 1
    stp w4, w22, [x1, #decoration + 24]

    header widget, 0x221c, 0x1ef
    add x6, x1, #widget
    stp w22, w0, [x6, #8] // Key, original child.
    add w4, w1, #decoration + 1
    add x5, x27, #0x73, lsl #12
    ldr w5, [x5, #0xf0] // DecorationPosition.background.
    stp w4, w5, [x6, #16]
    stp w22, w22, [x6, #24]
    str x3, [x26, #0x60]
    add x0, x6, #1
.Lreturn:
    mov x15, x29
    ldp x29, x30, [x15], #0x10
    ret
.size folder_background_return, .-folder_background_return

.p2align 2
.hidden folder_background_paint_bounds
.global folder_background_paint_bounds
.type folder_background_paint_bounds, %function
folder_background_paint_bounds:
    hint #38
    // The original Offset.& returned a fresh Rect in x0. The painter holds
    // its own ShapeDecoration at +0xb. Scope by class and our stroke alignment.
    ldur x9, [x29, #-8]
    ldur w9, [x9, #0xb]
    add x9, x9, x28, lsl #32
    ldur w9, [x9, #0x17]
    add x9, x9, x28, lsl #32
    ldur w10, [x9, #-1]
    ubfx w10, w10, #12, #20
    mov w11, #0x1716
    cmp w10, w11
    b.ne .Lpaint_resume
    ldur w9, [x9, #7]
    add x9, x9, x28, lsl #32
    ldur x10, [x9, #0x17]
    adr x11, .Lcolors
    ldr x11, [x11, #72]
    cmp x10, x11
    b.ne .Lpaint_resume

    // Expand the paint rectangle in logical pixels, especially below the
    // last row's labels. Only the fresh paint bounds change.
    fmov d4, #8.0
    fmov d5, #14.0
    ldur d0, [x0, #7]
    ldur d1, [x0, #0x17]
    ldur d2, [x0, #0x1f]
    fsub d0, d0, d4
    fadd d1, d1, d4
    fadd d2, d2, d5
    stur d0, [x0, #7]
    stur d1, [x0, #0x17]
    stur d2, [x0, #0x1f]
.Lpaint_resume:
    mov x4, x0
    br x17
.size folder_background_paint_bounds, .-folder_background_paint_bounds

.p2align 3
.Lcolors:
    .double 0.24, 0.682352941, 0.725490196, 0.756862745
    .double 0.57, 0.937254902, 0.976470588, 1.0
    .double 0.75, -0.9921875
.Lfrost_colors:
    .double 0.36, 0.74, 0.76, 0.78
    .double 0.34, 0.94, 0.96, 0.98
    .double 0.75, -0.9921875
.section .note.GNU-stack,"",%progbits
