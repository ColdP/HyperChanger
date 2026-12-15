// SPDX-License-Identifier: AGPL-3.0-or-later
// Dart AOT leaves for com.miui.home 8.01.02.9239 and 8.01.03.338 (libapp.so).
.text

.macro object offset, header
    add x12, x2, #\offset
    movz w3, #(\header & 0xffff)
    movk w3, #(\header >> 16), lsl #16
    str x3, [x12]
.endm

.macro reference reg, offset
    add w\reg, w2, #(\offset + 1)
.endm

.macro pool reg, page, offset
    add x\reg, x27, #\page, lsl #12
    ldr x\reg, [x\reg, #\offset]
.endm

.macro edge_entry name
    .p2align 2
    .hidden folder_edge_blur_\name
    .global folder_edge_blur_\name
    .type folder_edge_blur_\name, %function
folder_edge_blur_\name:
    hint #38
.endm

.macro edge_enabled next, fallback
    adrp x9, folder_edge_blur_image_base
    add x9, x9, :lo12:folder_edge_blur_image_base
    ldar x9, [x9]
    movz x10, #(\next & 0xffff)
    movk x10, #(\next >> 16), lsl #16
    sub x10, x17, x10
    cmp x9, x10
    b.ne \fallback
    adrp x9, folder_viewport_flags
    add x9, x9, :lo12:folder_viewport_flags
    ldar w9, [x9]
    tbz w9, #1, \fallback
.endm

// _buildGridEdge assigns the divider subtree to its own IgnorePointer.
// Preserve the Positioned and IgnorePointer, substituting an empty SizedBox.
.macro grid_divider name, next, box
edge_entry \name
    edge_enabled \next, .Ldivider_stock\@
    ldp x9, x10, [x26, #0x60]
    adds x11, x9, #32
    b.cs .Ldivider_stock\@
    cmp x11, x10
    b.hs .Ldivider_stock\@
    movz w10, #(\box & 0xffff)
    movk w10, #(\box >> 16), lsl #16
    str x10, [x9]
    stp w22, w22, [x9, #8]
    stp w22, w22, [x9, #16]
    stp w22, w22, [x9, #24]
    str x11, [x26, #0x60]
    add x9, x9, #1
    stur w9, [x2, #0xb]
    br x17
.Ldivider_stock\@:
    stur w0, [x2, #0xb]
    br x17
.size folder_edge_blur_\name, .-folder_edge_blur_\name
.endm

grid_divider divider,     0x147cd14, 0x01f0d21c
grid_divider divider_338, 0x16f4f3c, 0x020ee21c

// Each edge is an independent, tightly constrained sibling of the grid.
// The stock GradientBlurWidget builds its own ClipRect and BackdropFilter.
// A renderer that falls back to uniform blur is still confined to the strip.
.equ folder_gradient_marker, 0x48595045
.macro edge_strip off, bottom, gradient, ignore, positioned
    object \off, \gradient
    str w22, [x12, #8]
    stur d20, [x12, #12] // Same width and direction as the launcher.
    stur d17, [x12, #20]
    str w5, [x12, #28]
    movz w10, #(folder_gradient_marker & 0xffff)
    movk w10, #(folder_gradient_marker >> 16), lsl #16
    .if \bottom
        add w10, w10, #1
    .endif
    str x10, [x12, #32]
    str d17, [x12, #40]
    stp d19, d19, [x12, #48]
    stp w22, w22, [x12, #64]
    stp w22, w22, [x12, #72]

    object (\off + 80), \ignore
    reference 10, \off
    stp w22, w10, [x12, #8]
    add w10, w22, #0x20
    stp w10, w22, [x12, #16]
    stp w22, w22, [x12, #24]

    object (\off + 112), \positioned
    reference 10, (\off + 80)
    stp w22, w10, [x12, #8]
    stp w7, w8, [x12, #16] // StackParentData type arguments and left.
    .if \bottom
        stp w22, w8, [x12, #24]
        stp w8, w22, [x12, #32]
    .else
        stp w8, w8, [x12, #24]
        stp w22, w22, [x12, #32]
    .endif
    reference 10, 320
    stp w10, w22, [x12, #40] // Explicit height, no vertical stretching.
.endm

.macro wrap_grid name, next, axis, rows, height, gradient, ignore, positioned, stack, width, dirpage, dirslot, page, slot, types, clippage, clipslot, rotated, fade, fadepage, fadeslot
edge_entry \name
    edge_enabled \next, .Ledge_wrap_resume\@
    ldur w9, [x0, #0xb]
    ldr x10, [x27, #\axis] // Axis.vertical from GridView.builder.
    cmp w9, w10
    b.ne .Ledge_wrap_resume\@
    ldur x9, [x29, #-0x18]
    ldur w9, [x9, #0xf]
    add x9, x9, x28, lsl #32
    ldur x10, [x29, #-0x20] // Total vertical rows.
    ldur x11, [x9, #\rows] // Native visible rows.
    cmp x11, #0
    b.le .Ledge_wrap_resume\@
    cmp x10, x11
    b.le .Ledge_wrap_resume\@
    ldur d16, [x9, #\height] // Grid viewport height.
    fmov d17, #24.0
    fcmp d16, d17
    b.le .Ledge_wrap_resume\@
    fmov d18, #0.15625
    fmul d17, d16, d18
    fmov d18, #18.0
    fadd d18, d18, d18
    fmin d17, d17, d18 // Each strip is at most 36 logical pixels.
    fmov d19, #5.0

    ldp x2, x11, [x26, #0x60]
    adds x14, x2, #544
    b.cs .Ledge_wrap_resume\@
    cmp x11, x14
    b.ls .Ledge_wrap_resume\@
    mov x6, x3
    ldr d20, [x27, #\width]
    pool 5, \dirpage, \dirslot
    pool 7, \page, \slot
    ldr x8, [x27, #0x18f8] // Boxed zero.
    edge_strip 0, 0, \gradient, \ignore, \positioned
    edge_strip 160, 1, \gradient, \ignore, \positioned
    object 320, 0x0003e15c
    str d17, [x12, #8]

    // SideFadeMask paints a horizontal alpha ramp. Opposite quarter turns
    // map both ends onto the vertical viewport and restore the grid axes.
    // Keep the backdrop filters outside this layer and the grid mounted once.
    object 432, \rotated
    stp w22, w0, [x12, #8]
    mov x10, #1
    str x10, [x12, #16]
    stp w22, w22, [x12, #24]

    object 464, \fade
    reference 10, 432
    stp w22, w10, [x12, #8]
    add w10, w22, #0x20
    stp w10, w10, [x12, #16] // showStart, showEnd
    add x11, x27, #\fadepage, lsl #12
    ldr d18, [x11, #\fadeslot]
    str d18, [x12, #24]
    add w10, w22, #0x30
    stp w10, w22, [x12, #32] // isRtl = false
    stp w22, w22, [x12, #40]

    object 512, \rotated
    reference 10, 464
    stp w22, w10, [x12, #8]
    mov x10, #-1
    str x10, [x12, #16]
    stp w22, w22, [x12, #24]

    object 336, 0x0005a21c
    mov w10, #6 // Smi(3)
    stp w22, w10, [x12, #8]
    reference 11, 112
    reference 13, 512
    stp w13, w11, [x12, #16] // Only the masked grid determines layout.
    reference 11, 272
    stp w11, w22, [x12, #24]
    object 368, 0x0005c21c
    ldr x11, [x27, #\types]
    stp w11, w10, [x12, #8]
    reference 11, 336
    stp w11, w22, [x12, #16]
    stp w22, w22, [x12, #24]

    object 400, \stack
    reference 11, 368
    stp w22, w11, [x12, #8]
    pool 11, \page, (\slot + 8)
    stp w11, w22, [x12, #16]
    pool 10, \page, (\slot + 16)
    pool 11, \clippage, \clipslot
    stp w10, w11, [x12, #24]
    str x14, [x26, #0x60]
    add x0, x12, #1
    mov x3, x6
.Ledge_wrap_resume\@:
    stur w0, [x3, #0xb]
    br x17
.size folder_edge_blur_\name, .-folder_edge_blur_\name
.endm

// Pool references mirror the native grid Stack, _buildGridEdge and gradient constructor.
wrap_grid wrap, 0x147d8c0, 0x6eb8, 0x63, 0x5b, 0x01fe551c, 0x01efc21c, 0x01f3831c, 0x01e8f21c, 0x3b80, 0xa7, 0xbc8, 0x26, 0x8a0, 0x68e0, 0x1c, 0xb80, 0x01f1221c, 0x01ebb31c, 0xd, 0xb18
wrap_grid wrap_338, 0x16f5ae8, 0x6f80, 0x67, 0x5f, 0x021d351c, 0x020de21c, 0x0211a31c, 0x0206821c, 0x3bb0, 0xb2, 0xd00, 0x2b, 0xdf0, 0x6a18, 0x12, 0x880, 0x020f321c, 0x0209431c, 0x19, 0xec0

// Normalized local Y coordinates. Never replace the launcher's filter or child.
edge_entry endpoints
    ldur x1, [x29, #-8]
    ldur x9, [x1, #0x1f]
    movz w10, #(folder_gradient_marker & 0xffff)
    movk w10, #(folder_gradient_marker >> 16), lsl #16
    sub x9, x9, x10
    cmp x9, #1
    b.hi .Ledge_endpoints_resume
    ldur x10, [x29, #-0x10]
    ucvtf d16, w9
    fmov d17, #1.0
    fsub d17, d17, d16
    stur d16, [x10, #0xf]
    stur d17, [x0, #0xf]
.Ledge_endpoints_resume:
    br x17
.size folder_edge_blur_endpoints, .-folder_edge_blur_endpoints

.macro blur_value reg
    adrp x\reg, folder_fullscreen_blur
    add x\reg, x\reg, :lo12:folder_fullscreen_blur
    ldar w\reg, [x\reg]
.endm

.macro blur_factor target
    add w9, w9, #96
    scvtf d3, w9
    adr x9, .Lblur_divisor
    ldr d4, [x9]
    fdiv \target, d3, d4
.endm

// Apply the slider to both blur radii only after the native animation and
// clamping have run. The style object is freshly allocated at both sites.
.p2align 2
.hidden folder_fullscreen_blur_style
.global folder_fullscreen_blur_style
.type folder_fullscreen_blur_style, %function
folder_fullscreen_blur_style:
    hint #38
    blur_value 9
    cbz w9, .Lstyle_resume
    blur_factor d0
    ldur d1, [x0, #7]
    ldur d2, [x0, #0xf]
    fmul d1, d1, d0
    fmul d2, d2, d0
    stur d1, [x0, #7]
    stur d2, [x0, #0xf]
.Lstyle_resume:
    mov x15, x29
    br x17
.size folder_fullscreen_blur_style, .-folder_fullscreen_blur_style

.p2align 2
.hidden folder_fullscreen_blur_initial
.global folder_fullscreen_blur_initial
.type folder_fullscreen_blur_initial, %function
folder_fullscreen_blur_initial:
    hint #38
    blur_value 9
    cbz w9, .Linitial_store
    blur_factor d3
    fmul d0, d0, d3
.Linitial_store:
    stur d0, [x0, #7]
    br x17
.size folder_fullscreen_blur_initial, .-folder_fullscreen_blur_initial

// Shared fastBlur window. Owner 1 = folder, 2 = recents enter/exit.
.macro recents_owner page, enter, leave
    add x10, x17, #\page, lsl #12
    add x10, x10, #\enter
    cmp x10, x30
    b.eq .Lrecent_owner
    sub x10, x10, #(\enter - \leave)
    cmp x10, x30
    b.eq .Lrecent_owner
.endm
.p2align 2
.hidden folder_fullscreen_blur_owner_338
.global folder_fullscreen_blur_owner_338
.type folder_fullscreen_blur_owner_338, %function
folder_fullscreen_blur_owner_338:
    hint #38
    stur d0, [x29, #-0x28]
    recents_owner 0xc31, 0x8d8, 0x794
    sub x9, x17, #0x20
    b .Lcheck_blur_owner
.size folder_fullscreen_blur_owner_338, .-folder_fullscreen_blur_owner_338

.p2align 2
.hidden folder_fullscreen_blur_owner
.global folder_fullscreen_blur_owner
.type folder_fullscreen_blur_owner, %function
folder_fullscreen_blur_owner:
    hint #38
    stur d0, [x29, #-0x28]
    recents_owner 0xa4e, 0x328, 0x1ec
    add x9, x17, #0xdc, lsl #12
    add x9, x9, #0xe4c // 0xa7e8d0 - 0x9a1a84.
.Lcheck_blur_owner:
    cmp x9, x30
    cset w9, eq
    b .Lstore_owner
.Lrecent_owner:
    mov w9, #2
.Lstore_owner:
    adrp x10, folder_owns_window_blur
    add x10, x10, :lo12:folder_owns_window_blur
    str w9, [x10]
    br x17
.size folder_fullscreen_blur_owner, .-folder_fullscreen_blur_owner

.p2align 2
.hidden folder_fullscreen_blur_window
.global folder_fullscreen_blur_window
.type folder_fullscreen_blur_window, %function
folder_fullscreen_blur_window:
    hint #38
    mov x1, x0
    adrp x9, folder_owns_window_blur
    add x9, x9, :lo12:folder_owns_window_blur
    ldr w9, [x9]
    cbz w9, .Lwindow_resume
    cmp w9, #2
    b.ne .Lfolder_window
    adrp x9, home_recents_value
    add x9, x9, :lo12:home_recents_value
    ldar w9, [x9]
    cbz w9, .Lwindow_resume
    add w9, w9, #100
    mul x1, x1, x9
    mov x9, #100
    sdiv x1, x1, x9
    b .Lwindow_resume
.Lfolder_window:
    blur_value 9
    cbz w9, .Lwindow_resume
    add w9, w9, #96
    mul x1, x1, x9
    mov x9, #96
    sdiv x1, x1, x9
.Lwindow_resume:
    br x17
.size folder_fullscreen_blur_window, .-folder_fullscreen_blur_window

.p2align 3
.Lblur_divisor:
    .double 96.0
.section .note.GNU-stack,"",%progbits
