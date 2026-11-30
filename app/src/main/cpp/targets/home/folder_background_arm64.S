// SPDX-License-Identifier: AGPL-3.0-or-later
// Dart AOT leaves for com.miui.home 8.01.02.9239 (libapp.so).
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

// GradientBlurWidget's stock build computes normalized endpoints. Its unused
// double slot identifies these instances and its reference slot roots the child.
.equ folder_gradient_marker, 0x48595045
.macro folder_gradient offset, child, start, end
    object \offset, 0x01fe551c
    str w22, [x12, #8]
    stur d\start, [x12, #12]
    stur d16, [x12, #20]
    str w\child, [x12, #28]
    movz w10, #(folder_gradient_marker & 0xffff)
    movk w10, #(folder_gradient_marker >> 16), lsl #16
    stur x10, [x12, #32]
    stur d\end, [x12, #40]
    stur d19, [x12, #48]
    stur d19, [x12, #56]
    stp xzr, xzr, [x12, #64]
.endm

// Wrap the GridView at its original NotificationListener child assignment.
// The glass panel is a sibling outside this subtree.
edge_entry wrap
    edge_enabled 0x147d8c0, .Ledge_wrap_resume
    ldur w9, [x0, #0xb]
    ldr x10, [x27, #0x6eb8] // Axis.vertical from GridView.builder.
    cmp w9, w10
    b.ne .Ledge_wrap_resume
    ldur x9, [x29, #-0x18]
    ldur w9, [x9, #0xf]
    add x9, x9, x28, lsl #32
    ldur x10, [x29, #-0x20] // Total vertical rows.
    ldur x11, [x9, #0x63] // Native visible rows.
    cmp x10, x11
    b.le .Ledge_wrap_resume
    ldur d16, [x9, #0x5b] // Grid viewport height.
    fmov d17, #24.0
    fcmp d16, d17
    b.le .Ledge_wrap_resume
    fmov d18, #0.125
    fmul d17, d16, d18
    fmov d18, #24.0
    fmin d17, d17, d18 // Edge width is at most 24 logical pixels.
    fsub d18, d16, d17
    fmov d19, #9.0
    fmov d21, xzr

    ldp x2, x11, [x26, #0x60]
    adds x14, x2, #192
    b.cs .Ledge_wrap_resume
    cmp x11, x14
    b.ls .Ledge_wrap_resume
    mov x6, x3
    folder_gradient 0, 0, 21, 17
    reference 13, 0
    folder_gradient 80, 13, 16, 18
    object 160, 0x01f1e21c // ClipRect.
    reference 10, 80
    stp w22, w10, [x12, #8]
    pool 10, 0x1e, 0xe90
    stp w22, w10, [x12, #16]
    str xzr, [x12, #24]
    str x14, [x26, #0x60]
    add x0, x12, #1
    mov x3, x6
.Ledge_wrap_resume:
    stur w0, [x3, #0xb]
    br x17
.size folder_edge_blur_wrap, .-folder_edge_blur_wrap

// Keep the stock ImageFilterCompat.blur call and stack map. Scope the
// direction adjustment to our two GradientBlurWidget objects.
edge_entry endpoints
    ldur x1, [x29, #-8]
    ldur x9, [x1, #0x1f]
    movz w10, #(folder_gradient_marker & 0xffff)
    movk w10, #(folder_gradient_marker >> 16), lsl #16
    cmp x9, x10
    b.ne .Ledge_endpoints_resume
    ldur x9, [x29, #-0x10]
    ldur d16, [x1, #0xb]
    ldur d17, [x1, #0x13]
    fdiv d16, d16, d17
    stur d16, [x9, #0xf]
.Ledge_endpoints_resume:
    br x17
.size folder_edge_blur_endpoints, .-folder_edge_blur_endpoints

// Use ImageFiltered (child pixels) with the gradient filter the Launcher
// just built. The stock instances still construct their BackdropFilter.
edge_entry filter
    ldur x9, [x29, #-8]
    ldur x10, [x9, #0x1f]
    movz w11, #(folder_gradient_marker & 0xffff)
    movk w11, #(folder_gradient_marker >> 16), lsl #16
    cmp x10, x11
    b.ne .Ledge_filter_stock
    ldur w13, [x9, #0x1b]
    ldp x2, x11, [x26, #0x60]
    adds x14, x2, #32
    b.cs .Ledge_filter_child
    cmp x11, x14
    b.ls .Ledge_filter_child
    object 0, 0x01eee21c // ImageFiltered.
    stp w22, w13, [x12, #8]
    add w10, w22, #0x20
    stp w0, w10, [x12, #16]
    str xzr, [x12, #24]
    str x14, [x26, #0x60]
    add x0, x12, #1
    b .Ledge_filter_return
.Ledge_filter_child:
    add x0, x13, x28, lsl #32
.Ledge_filter_return:
    add x16, x17, #(0x15058d8 - 0x150576c)
    br x16
.Ledge_filter_stock:
    stur x0, [x29, #-8]
    br x17
.size folder_edge_blur_filter, .-folder_edge_blur_filter

edge_entry lines
    stur w1, [x0, #0x13]
    edge_enabled 0x147cd28, .Ledge_lines_stock
    stur w1, [x0, #0x17]
    stur w1, [x0, #0x1b]
    stur w1, [x0, #0x1f]
    stur w22, [x0, #0xb] // Leave the original Positioned with no painted child.
    add x16, x17, #(0x147cd3c - 0x147cd28)
    br x16
.Ledge_lines_stock:
    br x17
.size folder_edge_blur_lines, .-folder_edge_blur_lines

.macro field reg, object, offset, fail=.Lchildren_resume
    ldur w\reg, [x\object, #\offset]
    add x\reg, x\reg, x28, lsl #32
    tbz w\reg, #0, \fail
    cmp w\reg, w22
    b.eq \fail
    cmp w\reg, w8
    b.eq \fail
.endm

.macro uniform_corners corners_offset, radius_offset
    object \corners_offset, 0x016a721c
    reference 3, \radius_offset
    stp w3, w3, [x12, #8]
    stp w3, w3, [x12, #16]
    str xzr, [x12, #24]
.endm

// Receives the original GrowableList in x1 immediately before Stack allocation.
// The replacement list adds a positioned backdrop before the original edge
// and grid. The viewport, GlobalKey, and original grid subtree stay in place.
.p2align 2
.hidden folder_background_children
.global folder_background_children
.type folder_background_children, %function
folder_background_children:
    hint #38
    stur w0, [x1, #0xb] // Displaced instruction: length = Smi(2).
    adrp x3, folder_background_enabled
    add x3, x3, :lo12:folder_background_enabled
    ldar w3, [x3]
    cbz w3, .Lchildren_resume

    ldr x8, [x27, #0x40] // Late initialization sentinel.
    ldr x4, [x26, #0x78]
    ldr x4, [x4, #0x3778] // FolderClingGetxController.
    tbz w4, #0, .Lchildren_resume
    cmp w4, w22
    b.eq .Lchildren_resume
    cmp w4, w8
    b.eq .Lchildren_resume
    field 5, 4, 0x43 // FolderAnimController.
    field 6, 5, 0x8b // Collapsed icon's Folme opacity Value.

    // The continuation and the two closure entries are in the same AOT image.
    pool 7, 0x8f, 0x78
    tbz w7, #0, .Lchildren_resume
    ldur x9, [x7, #7]
    sub x10, x17, #5, lsl #12
    sub x10, x10, #0x930 // 0x147cb9c - 0x147726c.
    cmp x9, x10
    b.ne .Lchildren_resume
    pool 11, 0xe3, 0x388
    tbz w11, #0, .Lchildren_resume
    ldur x13, [x11, #7]
    sub x10, x17, #0x22e, lsl #12
    sub x10, x10, #0x470 // 0x147cb9c - 0x124e72c.
    cmp x13, x10
    b.ne .Lchildren_resume

    .equ material_context, 0
    .equ material_closure, 32
    .equ material_obx, 80
    .equ radius, 96
    .equ corners, 128
    .equ glass_radius, 160
    .equ glass_corners, 192
    .equ animation_context, 224
    .equ animation_closure, 256
    .equ animation_builder, 304
    .equ ignore_pointer, 336
    .equ horizontal_inset, 368
    .equ top_inset, 384
    .equ bottom_inset, 400
    .equ positioned, 416
    .equ array, 464
    .equ list, 496
    .equ allocation_size, 528
    .equ panel_marker, 0x7a

    ldp x2, x3, [x26, #0x60]
    adds x14, x2, #allocation_size
    b.cs .Lchildren_resume
    cmp x3, x14
    b.ls .Lchildren_resume

    // Publish the new-space objects after initializing all fields. This leaf
    // has no safepoint or runtime call and writes no young references to old objects.
    object material_context, 0x0001d21c
    mov w3, #4
    stp w3, w22, [x12, #8]
    mov w3, #panel_marker
    stp w22, w3, [x12, #16] // Optional BuildContext and panel marker.
    reference 3, corners
    reference 10, glass_corners
    stp w3, w10, [x12, #24]
    object material_closure, 0x0003935c
    stp w22, w22, [x12, #8]
    stp w22, w11, [x12, #16]
    reference 3, material_context
    stp w3, w22, [x12, #24]
    stp x13, xzr, [x12, #32]
    object material_obx, 0x022e911c
    reference 3, material_closure
    stp w22, w3, [x12, #8]

    object radius, 0x024e421c
    adrp x3, folder_background_radius
    add x3, x3, :lo12:folder_background_radius
    ldar w3, [x3]
    add w3, w3, #64
    scvtf d0, w3, #1 // Map -64..96 to 0..80 logical pixels.
    stp d0, d0, [x12, #8]
    str xzr, [x12, #24]
    uniform_corners corners, radius
    // GlassOs4Background uses the same explicit radius for the filter and clip.
    // Its minimum of 1 avoids the glass shader's automatic shape at zero.
    object glass_radius, 0x024e421c
    fmov d1, #1.0
    fmax d0, d0, d1
    stp d0, d0, [x12, #8]
    str xzr, [x12, #24]
    uniform_corners glass_corners, glass_radius

    object animation_context, 0x0001d21c
    mov w3, #3
    stp w3, w22, [x12, #8]
    mov w3, #panel_marker
    stp w3, w4, [x12, #16]
    // Use the same Value that drives the Launcher's folder progress listener.
    // The collapsed opacity Value remains usable before progress is initialized.
    ldur w10, [x5, #0x77]
    add x10, x10, x28, lsl #32
    cmp w10, w22
    b.eq .Lno_progress
    cmp w10, w8
    b.eq .Lno_progress
    tbz w10, #0, .Lno_progress
    ldur w10, [x10, #0x47]
    cmp w10, w22
    b.eq .Lno_progress
    cmp w10, w8
    b.eq .Lno_progress
    tbz w10, #0, .Lno_progress
    mov w6, w10
    b .Lcapture_progress
.Lno_progress:
    mov w10, w22
.Lcapture_progress:
    stp w10, w22, [x12, #24]
    object animation_closure, 0x0003935c
    stp w22, w22, [x12, #8]
    stp w22, w7, [x12, #16]
    reference 3, animation_context
    stp w3, w22, [x12, #24]
    stp x9, xzr, [x12, #32]
    object animation_builder, 0x0233821c
    stp w22, w6, [x12, #8]
    reference 3, animation_closure
    reference 5, material_obx
    stp w3, w5, [x12, #16]
    stp w22, w22, [x12, #24]
    object ignore_pointer, 0x01efc21c // Same IgnorePointer as _buildGridEdge.
    reference 3, animation_builder
    stp w22, w3, [x12, #8]
    add w3, w22, #0x20
    stp w3, w22, [x12, #16]
    stp w22, w22, [x12, #24]

    object horizontal_inset, 0x0003e15c
    fmov d0, #-16.0
    str d0, [x12, #8]
    object top_inset, 0x0003e15c
    fmov d0, #-6.0
    str d0, [x12, #8]
    object bottom_inset, 0x0003e15c
    fmov d0, #-20.0
    str d0, [x12, #8]
    object positioned, 0x01f3831c
    reference 3, ignore_pointer
    stp w22, w3, [x12, #8]
    pool 3, 0x26, 0x8a0
    reference 5, horizontal_inset
    stp w3, w5, [x12, #16] // Parent data type arguments, left.
    reference 3, top_inset
    stp w3, w5, [x12, #24] // Top, right.
    reference 3, bottom_inset
    stp w3, w22, [x12, #32] // Bottom, width.
    stp w22, w22, [x12, #40] // Height, padding.

    object array, 0x0005a21c
    ldur w3, [x1, #0xf]
    add x3, x3, x28, lsl #32
    ldur w5, [x3, #7]
    mov w8, #6 // Smi(3).
    stp w5, w8, [x12, #8]
    reference 5, positioned
    ldur w8, [x3, #0xf] // Original edge.
    stp w5, w8, [x12, #16]
    ldur w8, [x3, #0x13] // Original grid.
    stp w8, w22, [x12, #24]
    object list, 0x0005c21c
    ldur w3, [x1, #7]
    mov w5, #6
    stp w3, w5, [x12, #8]
    reference 3, array
    stp w3, w22, [x12, #16]
    stp w22, w22, [x12, #24]
    str x14, [x26, #0x60]
    add x12, x12, #1
    stur x12, [x29, #-8] // Original Stack initializer's child-list local.
.Lchildren_resume:
    br x17
.size folder_background_children, .-folder_background_children

.macro check_panel resume, capture=0xf, arg=0x20
    ldr x9, [x29, #\arg]
    ldur w9, [x9, #0x17]
    add x9, x9, x28, lsl #32
    ldur w10, [x9, #\capture]
    cmp w10, #panel_marker
    b.ne \resume
.endm

.p2align 2
.hidden folder_background_progress
.global folder_background_progress
.type folder_background_progress, %function
folder_background_progress:
    hint #38
    ldur w0, [x1, #0x8b]
    check_panel .Lprogress_resume
    ldur w10, [x9, #0x17]
    cmp w10, w22
    csel w0, w0, w10, eq
.Lprogress_resume:
    br x17
.size folder_background_progress, .-folder_background_progress

// Apply the folder icon's own Folme progress to the same two measured bounds
// as the system preview animation. Only the separate backdrop moves.
.p2align 2
.hidden folder_background_transform
.global folder_background_transform
.type folder_background_transform, %function
folder_background_transform:
    hint #38
    ldur d0, [x1, #7]
    check_panel .Ltransform_resume
    ldur w10, [x9, #0x17]
    fmov d1, #1.0
    cmp w10, w22
    b.ne .Lhave_fraction
    fsub d0, d1, d0 // Before progress is initialized, use collapsed icon opacity.
.Lhave_fraction:
    fcmp d0, d0
    b.vs .Ltransform_hide
    fmov d3, xzr
    fmax d0, d0, d3
    fmin d0, d0, d1
    adrp x10, folder_background_enabled
    add x10, x10, :lo12:folder_background_enabled
    ldar w10, [x10]
    cbz w10, .Ltransform_hide
    adrp x10, folder_background_scale
    add x10, x10, :lo12:folder_background_scale
    ldar w10, [x10]
    adds w10, w10, #100
    b.le .Ltransform_hide
    fcmp d0, #0.0
    b.le .Ltransform_resume
    scvtf d2, w10
    adr x10, .Lscale_unit
    ldr d3, [x10]
    fmul d2, d2, d3

    // Default to the existing native center-scaled widget when its render
    // geometry is still unavailable, or if the young generation has no space.
    ldr x8, [x27, #0x40]
    field 9, 9, 0x13, .Ltransform_resume
    // The progress controller's grid bounds already include this layout scale.
    // Undo it before mixing the measured bounds with local panel insets.
    field 10, 9, 0xaf, .Ltransform_resume
    field 10, 10, 0x13, .Ltransform_resume // RxObjectMixin.value's boxed double.
    ldur x11, [x10, #-1]
    ubfx x11, x11, #12, #20
    cmp w11, #0x3e
    b.ne .Ltransform_resume
    ldur d24, [x10, #7]
    fcmp d24, #0.0
    b.le .Ltransform_resume
    fmov d3, #16.0
    fcmp d24, d3
    b.gt .Ltransform_resume
    field 9, 9, 0x43, .Ltransform_resume
    field 9, 9, 0x77, .Ltransform_resume
    field 10, 9, 0x43, .Ltransform_resume // Collapsed icon bounds.
    field 11, 9, 0x3f, .Ltransform_resume // Expanded icon grid bounds.
    ldur d16, [x10, #7]
    ldur d17, [x10, #0xf]
    ldur d18, [x10, #0x17]
    ldur d19, [x10, #0x1f]
    ldur d20, [x11, #7]
    ldur d21, [x11, #0xf]
    ldur d22, [x11, #0x17]
    ldur d23, [x11, #0x1f]
    fsub d18, d18, d16
    fsub d19, d19, d17
    fsub d22, d22, d20
    fsub d23, d23, d21
    fdiv d18, d18, d24
    fdiv d19, d19, d24
    fdiv d22, d22, d24
    fdiv d23, d23, d24
    fmov d3, #16.0
    fadd d3, d3, d3
    fadd d22, d22, d3
    fmov d3, #26.0
    fadd d23, d23, d3
    fcmp d18, #0.0
    b.le .Ltransform_resume
    fcmp d19, #0.0
    b.le .Ltransform_resume
    fcmp d22, #0.0
    b.le .Ltransform_resume
    fcmp d23, #0.0
    b.le .Ltransform_resume

    // RenderHyperTransform applies raw matrices about their alignment. Use a
    // top-left alignment so the translations here are grid-local coordinates.
    fdiv d18, d18, d22
    fdiv d19, d19, d23
    fsub d16, d16, d20
    fsub d17, d17, d21
    fdiv d16, d16, d24
    fdiv d17, d17, d24
    fmov d3, #16.0
    fadd d16, d16, d3
    fmov d3, #6.0
    fadd d17, d17, d3
    fsub d3, d1, d2
    fmov d4, #0.5
    fmul d3, d3, d4
    fmul d20, d22, d3
    fmul d21, d23, d3
    fsub d22, d2, d18
    fsub d23, d2, d19
    fsub d20, d20, d16
    fsub d21, d21, d17
    fmadd d18, d22, d0, d18
    fmadd d19, d23, d0, d19
    fmadd d16, d20, d0, d16
    fmadd d17, d21, d0, d17

    .equ matrix, 0
    .equ matrix_storage, 16
    .equ matrix_alignment, 176
    .equ transform, 208
    .equ transform_bytes, 288
    ldp x2, x3, [x26, #0x60]
    adds x14, x2, #transform_bytes
    b.cs .Ltransform_resume
    cmp x3, x14
    b.ls .Ltransform_resume
    object matrix, 0x0168211c
    reference 3, matrix_storage
    stp w3, w22, [x12, #8]
    object matrix_storage, 0x00098a1c
    add x3, x12, #24
    stp x3, xzr, [x12, #8]
    mov w3, #32
    str w3, [x12, #20] // Smi(16), Float64List length.
    str d18, [x12, #24]
    str xzr, [x12, #32]
    stp xzr, xzr, [x12, #40]
    str xzr, [x12, #56]
    str d19, [x12, #64]
    stp xzr, xzr, [x12, #72]
    stp xzr, xzr, [x12, #88]
    str d1, [x12, #104]
    str xzr, [x12, #112]
    stp d16, d17, [x12, #120]
    str xzr, [x12, #136]
    str d1, [x12, #144]
    str xzr, [x12, #152]
    object matrix_alignment, 0x016ae21c
    fmov d3, #-1.0
    stp d3, d3, [x12, #8]
    str xzr, [x12, #24]
    object transform, 0x01ec451c
    stp w22, w0, [x12, #8]
    str d0, [x12, #16]
    ldr w3, [x27, #0x1de8] // Offset.zero.
    stur w3, [x12, #24]
    stur d1, [x12, #28]
    stur xzr, [x12, #36]
    stur xzr, [x12, #44] // Rotation.
    reference 3, matrix_alignment
    str w3, [x12, #52]
    str w22, [x12, #56]
    reference 3, matrix
    str w3, [x12, #60]
    add w3, w22, #0x20
    stp w3, w22, [x12, #64]
    stp w22, w22, [x12, #72]
    str x14, [x26, #0x60]
    add x0, x12, #1
    mov x15, x29
    ldp x29, x30, [x15], #0x10
    ret
.Ltransform_hide:
    fmov d0, xzr
.Ltransform_resume:
    br x17
.size folder_background_transform, .-folder_background_transform

.p2align 2
.hidden folder_background_size
.global folder_background_size
.type folder_background_size, %function
folder_background_size:
    hint #38
    fmov d0, #1.0
    check_panel .Lsize_resume
    adrp x9, folder_background_scale
    add x9, x9, :lo12:folder_background_scale
    ldar w9, [x9]
    adds w9, w9, #100
    b.le .Lsize_resume
    scvtf d0, w9
    adr x9, .Lscale_unit
    ldr d1, [x9]
    fmul d0, d0, d1
    ldur d1, [x0, #0xf] // Backdrop opacity/progress written by the native builder.
    fmov d2, #0.25
    fsub d0, d0, d2
    fmadd d0, d0, d1, d2
.Lsize_resume:
    br x17
.size folder_background_size, .-folder_background_size

// Scope each clip to the panel's private material closure. Both widgets use
// the default typed clipper (null), which produces their own geometry at layout.
.macro material_clip name, header, corner_field, glass=0
.p2align 2
.hidden folder_background_\name
.global folder_background_\name
.type folder_background_\name, %function
folder_background_\name:
    hint #38
    check_panel .Lmaterial_resume\@, 0x13, 0x10
    ldur w9, [x9, #\corner_field]
    .if \glass
    add x9, x9, x28, lsl #32
    ldur w10, [x9, #7]
    add x10, x10, x28, lsl #32
    ldur d0, [x10, #7]
    stur d0, [x0, #0x3f]
    .endif
    ldp x2, x3, [x26, #0x60]
    adds x14, x2, #32
    b.cs .Lmaterial_resume\@
    cmp x3, x14
    b.ls .Lmaterial_resume\@
    object 0, \header
    stp w22, w0, [x12, #8]
    stp w9, w22, [x12, #16] // BorderRadius and null custom clipper.
    pool 3, 0x36, 0x3c0 // Clip.antiAlias.
    add w10, w22, #0x30
    stp w3, w10, [x12, #24]
    str x14, [x26, #0x60]
    add x0, x12, #1
.Lmaterial_resume\@:
    mov x15, x29
    br x17
.size folder_background_\name, .-folder_background_\name
.endm

material_clip glass_clip, 0x01f1d21c, 0x1b, 1 // ClipRRect, as used by GlassOs4Background.
material_clip frosted_clip, 0x01f1c21c, 0x17 // ClipRSuperellipse, as used by Launcher cards.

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

// Record whether the shared window blur animation originated in the folder
// helper. Every other fastBlur caller clears the owner before its own animation.
.p2align 2
.hidden folder_fullscreen_blur_owner
.global folder_fullscreen_blur_owner
.type folder_fullscreen_blur_owner, %function
folder_fullscreen_blur_owner:
    hint #38
    stur d0, [x29, #-0x28]
    add x9, x17, #0xdc, lsl #12
    add x9, x9, #0xe4c // 0xa7e8d0 - 0x9a1a84.
    cmp x9, x30
    cset w9, eq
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
    blur_value 9
    cbz w9, .Lwindow_resume
    add x9, x9, #96
    mul x1, x1, x9
    mov x9, #96
    sdiv x1, x1, x9
.Lwindow_resume:
    br x17
.size folder_fullscreen_blur_window, .-folder_fullscreen_blur_window

.p2align 3
.Lscale_unit:
    .double 0.01
.Lblur_divisor:
    .double 96.0
.section .note.GNU-stack,"",%progbits
