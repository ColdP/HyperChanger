// SPDX-License-Identifier: AGPL-3.0-or-later
// Dart AOT leaves for the version-gated Launcher 8.01.02.9239 profile.
.text

.macro entry name
    .p2align 2
    .hidden folder_page_\name
    .global folder_page_\name
    .type folder_page_\name, %function
folder_page_\name:
    hint #38
.endm

.macro finish name
    .size folder_page_\name, .-folder_page_\name
.endm

// The branch island supplies the original instruction's successor in x17.
.macro resume site, target
    .if \target == (\site + 4)
        br x17
    .elseif \target > (\site + 4)
        add x16, x17, #(\target - \site - 4)
        br x16
    .else
        sub x16, x17, #(\site + 4 - \target)
        br x16
    .endif
.endm

.macro heap reg, fail
    tbz w\reg, #0, \fail
    cmp w\reg, w22
    b.eq \fail
    ldr x16, [x27, #0x40] // Dart sentinel.
    cmp w\reg, w16
    b.eq \fail
.endm

.macro field reg, object, offset
    ldur w\reg, [x\object, #\offset]
    add x\reg, x\reg, x28, lsl #32
.endm

// x9 is the live ScrollPosition. x11 is AxisDirection.right or .left.
.macro horizontal_position fail
    field 10, 9, 0x27 // ScrollPosition.context (ScrollableState).
    heap 10, \fail
    field 10, 10, 0xb // State.widget.
    heap 10, \fail
    ldur w11, [x10, #0xb] // Scrollable.axisDirection.
    ldr x10, [x27, #0x6ec0]
    cmp w11, w10
    b.eq .Lhorizontal\@
    ldr x10, [x27, #0x6ec8]
    cmp w11, w10
    b.ne \fail
.Lhorizontal\@:
.endm

.macro mounted_position controller, fail
    field 9, \controller, 0xbb // FolderGridViewGetxController.scrollController.
    heap 9, \fail
    field 9, 9, 0x3b // ScrollController.positions, a GrowableList.
    ldur w10, [x9, #0xb]
    cmp w10, #2
    b.ne \fail
    field 9, 9, 0xf // Backing Array.
    field 9, 9, 0xf // Its first position, as in List.single.
    horizontal_position \fail
.endm

.macro viewport_width fail
    field 12, 9, 0x43 // ScrollPosition.viewportDimension (Double?).
    heap 12, \fail
    ldur d16, [x12, #7]
    fcmp d16, #0.0
    b.le \fail
.endm

// Stock physics can also produce a transient negative or beyond-end position.
.macro page_number pixels
    ldur d17, [x\pixels, #7]
    field 12, 9, 0x33 // ScrollPosition.maxScrollExtent (Double?).
    cmp w12, w22
    b.eq .Lpage_lower_bound\@
    ldur d18, [x12, #7]
    fmin d17, d17, d18
.Lpage_lower_bound\@:
    fmov d18, xzr
    fmax d17, d17, d18
    fdiv d17, d17, d16
    fcvtas x10, d17
.endm

.macro configuration_allows site, fail
    adrp x9, folder_pagination_image_base
    add x9, x9, :lo12:folder_pagination_image_base
    ldar x9, [x9]
    movz x10, #((\site + 4) & 0xffff)
    movk x10, #((\site + 4) >> 16), lsl #16
    sub x10, x17, x10
    cmp x9, x10
    b.ne \fail
    adrp x9, folder_viewport_flags
    add x9, x9, :lo12:folder_viewport_flags
    ldar w9, [x9]
    tbz w9, #0, \fail

    ldr x9, [x26, #0x78] // Isolate field table.
    ldr x10, [x9, #0x2840] // Folder columns.
    cmp w10, #6 // Smi(3).
    b.ne \fail
    ldr x10, [x9, #0x2988] // RotationHelper.
    heap 10, \fail
    field 10, 10, 0xb // Rotation Rx.
    heap 10, \fail
    ldur w10, [x10, #0x13] // Rx value.
    cbz w10, .Lportrait\@
    cmp w10, #4
    b.ne \fail
.Lportrait\@:
.endm

entry height
    // x3 is the chosen row count, and the local holds the native maximum.
    ldur x14, [x29, #-0x40]
    cmp x14, #3
    b.lt .Lheight_original
    mounted_position 1, .Lheight_new
    b .Lheight_paged
.Lheight_new:
    configuration_allows 0x931c18, .Lheight_original
.Lheight_paged:
    mov x3, #3
.Lheight_original:
    stur x3, [x29, #-0x18]
    resume 0x931c18, 0x931c1c
finish height

entry grid
    // The GridView.builder object and its delegate have just been constructed.
    ldur x8, [x29, #-0x18] // Closure context for _buildScrollableGrid.
    field 8, 8, 0xf // FolderGridViewGetxController, not the ScrollController at FP-8.
    ldur x9, [x8, #0x63]
    cmp x9, #3
    b.ne .Lgrid_original
    mounted_position 8, .Lgrid_new
    b .Lgrid_paged
.Lgrid_new:
    configuration_allows 0x147d888, .Lgrid_original
.Lgrid_paged:
    ldur x9, [x29, #-0x40] // The newly built GridView.
    field 10, 9, 0x5b
    ldur x11, [x10, #7]
    cmp x11, #3
    b.ne .Lgrid_original
    ldr x11, [x27, #0x5cd8] // Axis.horizontal, from SliverConstraints.axis.
    add x12, x27, #0xbb, lsl #12
    ldr x12, [x12, #0x9f0] // _PageViewState.build's const PageScrollPhysics.
    ldur x13, [x12, #-1]
    ubfx x13, x13, #12, #20
    mov x14, #0x13df
    cmp x13, x14
    b.ne .Lgrid_original
    // Keep the grid's outer height and total vertical padding. Balance it
    // around the page so the three rows sit at the center of the viewport.
    ldur x14, [x29, #-0x48] // This invocation's newly allocated EdgeInsets.
    ldur d16, [x14, #0xf]
    ldur d17, [x14, #0x1f]
    fadd d16, d16, d17
    fmov d17, #0.5
    fmul d16, d16, d17
    stur d16, [x14, #0xf]
    stur d16, [x14, #0x1f]
    stur w11, [x9, #0xb] // Canonical old-space objects require no write barrier.
    stur w12, [x9, #0x1b]
    ldur d16, [x10, #0x1f] // Positive stock childAspectRatio.
    fneg d16, d16
    stur d16, [x10, #0x1f]
.Lgrid_original:
    add x1, x27, #0xf0, lsl #12
    resume 0x147d888, 0x147d88c
finish grid

entry layout
    // Use the original regular-layout allocation and initialize its stack
    // locals with pageWidth, negative rowStride, tileWidth, and tileHeight.
    ldur x9, [x1, #0x1f]
    tbz x9, #63, .Llayout_original
    ldur d16, [x2, #0x3f] // SliverConstraints.viewportMainAxisExtent.
    ldur d17, [x2, #0x33] // crossAxisExtent, after vertical padding.
    ldur d18, [x1, #0x17] // Original horizontal gap.
    ldur d19, [x1, #0xf] // Original vertical gap.
    fmov d20, #2.0
    fmov d21, #3.0
    fmsub d22, d18, d20, d16
    fmsub d23, d19, d20, d17
    fdiv d22, d22, d21
    fdiv d23, d23, d21
    fadd d19, d19, d23
    fneg d19, d19
    mov x9, #9
    stur x9, [x29, #-0x10]
    stur d16, [x29, #-0x20]
    stur d19, [x29, #-0x18]
    stur d22, [x29, #-0x28]
    stur d23, [x29, #-0x30]
    resume 0x172eee0, 0x172ef4c
.Llayout_original:
    ldur d1, [x2, #0x33]
    resume 0x172eee0, 0x172eee4
finish layout

.macro paged_layout layout, fail
    ldur x9, [x\layout, #-1]
    ubfx x9, x9, #12, #20
    // 0x14ac does not fit in CMP's immediate.
    mov x10, #0x14ac
    cmp x9, x10
    b.ne \fail
    ldur x9, [x\layout, #0x17]
    tbz x9, #63, \fail
.endm

// The original renderer inlines this geometry calculation three times.
// All three paths still call the original allocator with its normal stack map.
.macro page_geometry index, main, cross, width, height
    mov x9, #9
    udiv x10, x\index, x9
    msub x11, x10, x9, x\index
    mov x9, #3
    udiv x12, x11, x9
    msub x11, x12, x9, x11
    ldur d16, [x0, #0xf] // Page width.
    ldur d17, [x0, #0x17] // Negative row stride.
    ldur d18, [x0, #0x1f] // Tile width.
    ldur d19, [x0, #0x27] // Tile height.
    ldur w9, [x0, #0x2f] // reverseCrossAxis.
    tbnz w9, #4, .Lrow\@
    mov x9, #2
    sub x12, x9, x12
.Lrow\@:
    fsub d20, d16, d18
    fmov d21, #0.5
    fmul d20, d20, d21 // (pageWidth - tileWidth) / 2 = columnStride.
    scvtf d21, x11
    scvtf d22, x10
    fmul d22, d22, d16
    fmadd d21, d21, d20, d22
    scvtf d20, x12
    fnmul d20, d20, d17
    stur d21, [x29, #\main]
    stur d20, [x29, #\cross]
    stur d18, [x29, #\width]
    stur d19, [x29, #\height]
.endm

entry first_geometry
    ldur x0, [x29, #-0x18]
    paged_layout 0, .Lfirst_geometry_original
    page_geometry 3, -0x90, -0x88, -0x78, -0x70
    resume 0xf9375c, 0xf937e0
.Lfirst_geometry_original:
    resume 0xf9375c, 0xf93760
finish first_geometry

.macro other_geometry name, site, allocator
entry \name
    mov x1, x2
    ldur x0, [x29, #-0x18]
    paged_layout 0, .Loriginal_geometry\@
    page_geometry 2, -0xa0, -0x98, -0x90, -0x88
    resume \site, \allocator
.Loriginal_geometry\@:
    resume \site, (\site + 8)
finish \name
.endm

other_geometry leading_geometry, 0xf93bf4, 0xf93c80
other_geometry trailing_geometry, 0xf94190, 0xf9421c

entry initial_extent
    paged_layout 4, .Linitial_extent_original
    fmov d1, d0 // Eliminate the ordinary deduction of the trailing cell gap.
    resume 0xf93960, 0xf93964
.Linitial_extent_original:
    ldur d1, [x4, #0x1f]
    resume 0xf93960, 0xf93964
finish initial_extent

entry extent
    // The layout local can already be reused by the original extent estimator.
    ldur x14, [x29, #-0x10] // RenderSliverGrid.
    field 14, 14, 0x7b // SliverGridDelegate.
    ldur x9, [x14, #-1]
    ubfx x9, x9, #12, #20
    mov x10, #0x14a8 // SliverGridDelegateWithFixedCrossAxisCount.
    cmp x9, x10
    b.ne .Lextent_original
    ldur x9, [x14, #0x1f]
    tbz x9, #63, .Lextent_original
    ldur x9, [x29, #-0x20] // SliverMultiBoxAdaptorElement.
    field 9, 9, 0x17 // Its widget.
    field 9, 9, 0xb // SliverChildBuilderDelegate.
    ldur w10, [x9, #0xb] // childCount, a Smi for Launcher folders.
    tbnz w10, #0, .Lextent_original
    asr w10, w10, #1
    add w10, w10, #8
    mov w11, #9
    udiv w10, w10, w11
    scvtf d4, w10
    ldur x14, [x29, #-8] // SliverConstraints.
    ldur d16, [x14, #0x3f]
    fmul d4, d4, d16 // Every page has a full viewport, including the last one.
    ldur d17, [x29, #-0x70] // End of the currently laid-out children.
    fdiv d17, d17, d16
    frintp d17, d17
    fmul d17, d17, d16
    fmin d17, d17, d4
    stur d17, [x29, #-0x70]
.Lextent_original:
    ldur d3, [x29, #-0x80]
    resume 0xf94604, 0xf94608
finish extent

entry first_index
    mov x9, x0
    horizontal_position .Lfirst_index_original
    viewport_width .Lfirst_index_original
    page_number 1
    mov x11, #9
    mul x0, x10, x11
    resume 0x9349e4, 0x934a58
.Lfirst_index_original:
    ldur x0, [x29, #-8]
    resume 0x9349e4, 0x9349e8
finish first_index

entry refresh_index
    mov x9, x0
    horizontal_position .Lrefresh_index_original
    viewport_width .Lrefresh_index_original
    page_number 1
    add x10, x10, x10, lsl #1
    scvtf d0, x10 // The controller later multiplies by its three columns.
    resume 0x934360, 0x93437c
.Lrefresh_index_original:
    ldur x0, [x29, #-8]
    resume 0x934360, 0x934364
finish refresh_index

.macro visible_rows name, local
entry \name
    ldur x8, [x29, #\local]
    mounted_position 8, .Lrows_original\@
    mov x16, #3
    br x17
.Lrows_original\@:
    mov x16, #6
    br x17
finish \name
.endm

visible_rows visible_rows, -8
visible_rows drag_rows, -0x18

entry hit_cell
    ldur x8, [x29, #-8]
    mounted_position 8, .Lhit_original
    viewport_width .Lhit_original
    field 13, 9, 0x3f // ScrollPosition.pixels.
    heap 13, .Lhit_original
    // Local touch coordinates. d2 already excludes the top padding.
    ldur d17, [x29, #-0x40]
    ldr x10, [x27, #0x6ec8]
    cmp w11, w10
    b.ne .Lhit_ltr
    fsub d17, d16, d17
.Lhit_ltr:
    fcmp d17, #0.0
    b.lt .Lhit_empty
    fcmp d17, d16
    b.ge .Lhit_empty
    fcmp d2, #0.0
    b.lt .Lhit_empty

    ldur d18, [x13, #7]
    fadd d17, d17, d18
    fcmp d17, #0.0
    b.lt .Lhit_empty
    fdiv d18, d17, d16
    fcvtms x10, d18
    scvtf d18, x10
    fmsub d17, d18, d16, d17 // Position within the page.
    ldur d18, [x8, #0x43] // Horizontal gap.
    fadd d18, d16, d18
    fmov d19, #3.0
    fdiv d18, d18, d19
    fdiv d17, d17, d18
    fcvtms x11, d17
    cmp x11, #3
    b.hs .Lhit_empty

    ldur d17, [x8, #0x5b]
    fsub d17, d17, d0 // Top padding was returned in d0.
    ldr x13, [x26, #0x78]
    ldr x13, [x13, #0x42e8] // Bottom padding Double.
    heap 13, .Lhit_original
    ldur d18, [x13, #7]
    fsub d17, d17, d18
    // d2 used the original top inset. Match the balanced page padding.
    fsub d20, d0, d18
    fmov d21, #0.5
    fmadd d2, d20, d21, d2
    fcmp d2, #0.0
    b.lt .Lhit_empty
    ldur d18, [x8, #0x3b] // Vertical gap.
    fadd d17, d17, d18
    fdiv d17, d17, d19
    fcmp d17, #0.0
    b.le .Lhit_empty
    fdiv d18, d2, d17
    fcvtms x12, d18
    cmp x12, #3
    b.hs .Lhit_empty
    mov x9, #9
    madd x10, x10, x9, x11
    mov x9, #3
    madd x0, x12, x9, x10
    ldur x1, [x29, #-8]
    resume 0x147d374, 0x147d4ec
.Lhit_empty:
    resume 0x147d374, 0x147d398
.Lhit_original:
    ldur d0, [x29, #-0x48]
    resume 0x147d374, 0x147d378
finish hit_cell

entry edge_lines
    mounted_position 1, .Ledge_original
    // Keep the original transparent edge colors assigned on folder open.
    resume 0xbbf05c, 0xbbf3c4
.Ledge_original:
    mov x0, x2
    resume 0xbbf05c, 0xbbf060
finish edge_lines

entry shrink
    ldur x8, [x29, #-8]
    mounted_position 8, .Lshrink_original
    viewport_width .Lshrink_original
    // x0 holds the updated item count. Aim at the final existing page.
    subs x10, x0, #1
    csel x10, x10, xzr, ge
    mov x11, #9
    udiv x10, x10, x11
    scvtf d17, x10
    fmul d1, d17, d16
    mov x0, x8
    resume 0x9333e0, 0x9334e8
.Lshrink_original:
    stur x0, [x29, #-0x18]
    resume 0x9333e0, 0x9333e4
finish shrink

entry scroll_to_item
    mounted_position 0, .Lscroll_original
    viewport_width .Lscroll_original
    ldur x10, [x29, #-0x10] // Original logical item index.
    mov x11, #9
    sdiv x10, x10, x11
    scvtf d17, x10
    fmul d4, d17, d16
    resume 0x17b284c, 0x17b2850
.Lscroll_original:
    fmul d4, d1, d2
    resume 0x17b284c, 0x17b2850
finish scroll_to_item

entry close_alignment
    ldur x8, [x29, #-0x10]
    mounted_position 8, .Lclose_original
    // Use the stock async return after the frame's initialization.
    resume 0x19e4ad4, 0x19e4e58
.Lclose_original:
    ldr x0, [x26, #0x78]
    resume 0x19e4ad4, 0x19e4ad8
finish close_alignment

entry drag_edge
    ldur x0, [x29, #-8]
    mounted_position 0, .Ldrag_edge_original
    viewport_width .Ldrag_stop
    ldr x10, [x26, #0x78]
    ldr x10, [x10, #0x3778] // FolderClingGetxController.
    heap 10, .Ldrag_stop
    ldur d17, [x10, #0xdb] // Grid's global left edge.
    ldur x12, [x29, #-0x10]
    field 12, 12, 0x2f // DragObject position Offset.
    ldur d18, [x12, #7]
    fsub d2, d18, d17
    ldr x10, [x27, #0x6ec8]
    cmp w11, w10
    b.ne .Ldrag_edge_width
    fsub d2, d16, d2
.Ldrag_edge_width:
    fmov d0, d16
    resume 0xbb12ec, 0xbb12f4
.Ldrag_stop:
    resume 0xbb12ec, 0xbb136c
.Ldrag_edge_original:
    resume 0xbb12ec, 0xbb12f0
finish drag_edge

entry drag_step
    mov x9, x1
    horizontal_position .Ldrag_step_original
    viewport_width .Ldrag_step_original
    page_number 2
    ldur x11, [x0, #0x4b]
    add x10, x10, x11
    scvtf d17, x10
    fmul d2, d17, d16 // The stock path clamps this to the scroll extents.
    resume 0x1a2c84c, 0x1a2c858
.Ldrag_step_original:
    scvtf d0, x3
    resume 0x1a2c84c, 0x1a2c850
finish drag_step

entry drag_duration
    ldur x8, [x29, #-0x10]
    mounted_position 8, .Lduration_original
    // Reuse the Duration from the original content-shrink scroll animation.
    add x3, x27, #0xf, lsl #12
    ldr x3, [x3, #0xc08]
    resume 0x1a2c8e0, 0x1a2c8e4
.Lduration_original:
    ldr x3, [x3, #0xe58]
    resume 0x1a2c8e0, 0x1a2c8e4
finish drag_duration
