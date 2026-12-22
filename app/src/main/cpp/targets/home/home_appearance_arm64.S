// SPDX-License-Identifier: AGPL-3.0-or-later
.text
.macro entry name
.p2align 2
.hidden \name
.global \name
.type \name, %function
\name:
    hint #38
.endm

.macro load_value symbol
    adrp x16, \symbol
    add x16, x16, :lo12:\symbol
    ldar w16, [x16]
.endm

// ShortcutIconWidget.buildIconWidget returns the visual child before layout
// adds the label. Mirror HyperTransform.scale using only the Dart TLAB.
.macro icon name, lo, hi, translation, center
entry \name
    load_value home_icon_value
    cbz w16, 2f
    cmp w0, w22
    b.eq 2f
    ldp x9, x10, [x26, #0x60]
    adds x11, x9, #80
    b.cs 2f
    cmp x11, x10
    b.hs 2f
    fmov d16, #1.0
    add w16, w16, #1000
    cbnz w16, 1f
    // A transparent child avoids a singular hit-test transform at -100%.
    fmov d16, xzr
    mov w16, #1000
1:
    scvtf d17, w16
    mov w16, #1000
    scvtf d18, w16
    fdiv d17, d17, d18
    movz w12, #\lo
    movk w12, #\hi, lsl #16
    str x12, [x9]
    stp w22, w0, [x9, #8]
    str d16, [x9, #16]
    ldr x12, [x27, #\translation]
    str w12, [x9, #24]
    stur d17, [x9, #28]
    stp w22, w22, [x9, #36]
    stur xzr, [x9, #44]
    add x12, x27, #8, lsl #12
    ldr x12, [x12, #\center]
    str w12, [x9, #52]
    stp w22, w22, [x9, #56]
    add w12, w22, #0x30
    stp w12, w22, [x9, #64]
    stp w22, w22, [x9, #72]
    str x11, [x26, #0x60]
    add x0, x9, #1
2:
    mov x15, x29
    br x17
.size \name, .-\name
.endm
icon home_icon_scale,     0x451c, 0x01ec, 0x1de8, 0x2c8
icon home_icon_scale_338, 0xd51c, 0x0209, 0x1e28, 0x3c8
// 8.01.03.1383 HyperTransform and DockGlassWidget allocation stubs.
icon home_icon_scale_8_01_03_1383, 0xd51c, 0x0216, 0x1e38, 0x450

.macro factor
    add w16, w16, #100
    scvtf d16, w16
    mov w16, #100
    scvtf d17, w16
    fdiv d16, d16, d17
.endm

.macro radius name, slot, gesture=0
entry \name
    .if \gesture
    // The thumbnail has already applied its radius at either call site.
    adrp x16, home_thumbnail_callers
    add x16, x16, :lo12:home_thumbnail_callers
    ldar x16, [x16]
    cmp x16, x30
    b.eq 1f
    adrp x16, home_thumbnail_callers
    add x16, x16, :lo12:home_thumbnail_callers
    add x16, x16, #8
    ldar x16, [x16]
    cmp x16, x30
    b.eq 1f
    .endif
    load_value home_radius_value
    cbz w16, 1f
    factor
    fmov d17, #1.0
    fmin d17, d0, d17
    fmul d0, d0, d16
    fmax d0, d0, d17
1:
    stur d0, [x29, #-\slot]
    br x17
.size \name, .-\name
.endm
radius home_thumbnail, 0xa8
radius home_anim, 0x18
radius home_stacked, 0x30
radius home_gesture, 0x28, 1

.macro recent name, drag
entry \name
    load_value home_recents_value
    cbz w16, 1f
    factor
    fmul d0, d0, d16
1:
    .if \drag
    mov v2.16b, v0.16b
    .else
    stur d0, [x0, #7]
    .endif
    br x17
.size \name, .-\name
.endm
recent home_recent_state, 0
recent home_recent_drag, 1
// BlurLayerParams.getShortcutShowParams. Leave scale and timing untouched.
entry shortcut_scene
    load_value shortcut_blur
    cbz w16, 1f
    factor
    ldur d17, [x0, #7]
    fmul d17, d17, d16
    stur d17, [x0, #7]
1:
    load_value shortcut_dim
    cmp w16, #100
    b.eq 2f
    sub w16, w16, #100
    factor
    stur d16, [x0, #15]
2:
    mov x15, x29
    br x17
.size shortcut_scene, .-shortcut_scene

// Only replace the child under ShortcutMenu's rounded clip. During open
// and close the stock filter owns the moving bounds of a full-screen overlay.
// Reserve widget and clip together so low space leaves the original tree intact.
.macro menu_widget name, hi, lo
entry \name
    load_value shortcut_glass
    cbz w16, 2f
    ldur w12, [x1, #0x4b]
    cmp w12, w22
    b.eq 2f
    ldp x9, x10, [x26, #0x60]
    adds x11, x9, #64
    b.cs 2f
    cmp x11, x10
    b.hs 2f
    movz w16, #\lo
    movk w16, #\hi, lsl #16
    str x16, [x9]
    str w22, [x9, #8]
    // Private non-Dock marker, read only by home_full_glass::island_program.
    movz w16, #0x4d00
    movk w16, #0x4843, lsl #16
    stur x16, [x9, #12]
    add w16, w22, #0x30
    stp w16, w12, [x9, #20]
    str w22, [x9, #28]
    add x9, x9, #1
    // The freshly allocated clip might be old space after a slow allocation.
    // Clone its 32-byte layout in young space instead of skipping a barrier.
    ldur x12, [x0, #-1]
    lsr x12, x12, #12
    and x12, x12, #0xfffff
    lsl x12, x12, #12
    mov w16, #0x21c
    orr x12, x12, x16
    stur x12, [x9, #31]
    ldur x12, [x0, #7]
    stur x12, [x9, #39]
    stur w9, [x9, #43]
    ldur x12, [x0, #15]
    stur x12, [x9, #47]
    ldur x12, [x0, #23]
    stur x12, [x9, #55]
    str x11, [x26, #0x60]
    add x0, x9, #32
2:
    mov x15, x29
    br x17
.size \name, .-\name
.endm
menu_widget shortcut_static,     0x22b, 0x121c
menu_widget shortcut_static_338, 0x24a, 0x921c
menu_widget shortcut_static_8_01_03_1383, 0x259, 0x021c

.macro menu_caller index
    adrp x16, home_menu_callers
    add x16, x16, :lo12:home_menu_callers
    add x16, x16, #(\index * 8)
    ldar x16, [x16]
    eor x16, x15, x16
    cbz x16, 1f
.endm

// Only verified menu-item builders get the local brightness override.
entry shortcut_color
    load_value shortcut_color_mode
    cbz w16, 3f
    ldr x15, [x29, #8]
    .irp index,0,1,2,3,4,5
    menu_caller \index
    .endr
    b 3f
1:
    load_value shortcut_color_mode
    sub w16, w16, #2
    cbz w16, 2f
    sub w16, w16, #1
    cbnz w16, 3f
    mov w16, #3
    add x0, x22, #0x30 // dark foreground uses the light theme palette.
    b 4f
2:
    mov w16, #2
    add x0, x22, #0x20 // light foreground uses the dark theme palette.
4:
    adrp x15, shortcut_color_hit
    add x15, x15, :lo12:shortcut_color_hit
    stlr w16, [x15]
3:
    mov x15, x29 // replay the displaced epilogue instruction.
    br x17
.size shortcut_color, .-shortcut_color
.section .note.GNU-stack,"",%progbits
