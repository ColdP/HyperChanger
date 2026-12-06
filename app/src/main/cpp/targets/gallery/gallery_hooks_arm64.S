// SPDX-License-Identifier: AGPL-3.0-or-later
// ARM64 Dart AOT (3.10.1 / Flutter 3.38) hook leaves for com.miui.gallery 5.4.3.12-1116-cn.
// Strictly preserves Dart AOT ABI:
//   x15 = Dart Stack Pointer (DSP)
//   x21 = DispatchTable
//   x22 = Null (true = x22 + 0x20, false = x22 + 0x30)
//   x26 = Thread (TLAB top = [x26, #0x60], TLAB end = [x26, #0x68])
//   x27 = ObjectPool (PP)
//   x28 = HeapBase (compressed pointer high 32 bits in x28 << 32)

#if defined(__aarch64__)

.text
.balign 4

// Config flag bit indices (matching gallery_config.h)
.equ BIT_ENABLED,                  0
.equ BIT_TOPBAR_FLOATING_PILLS,    1
.equ BIT_TOPBAR_CENTER_TITLE,      2
.equ BIT_TOPBAR_MORE_REPLACES,     3
.equ BIT_TOPBAR_PILL_BORDER,       4
.equ BIT_BOTTOM_SPLIT_LAYOUT,      5
.equ BIT_BOTTOM_REORDER_ITEMS,     6
.equ BIT_BOTTOM_HIDE_LABELS,       7
.equ BIT_BOTTOM_CUSTOM_ICONS,      8
.equ BIT_BOTTOM_RED_FAVORITE,      9
.equ BIT_BOTTOM_SHOW_INFO,         10
.equ BIT_INFO_SHEET_ENABLED,       11
.equ BIT_INFO_SHEET_SHOW_ADJUST,   12
.equ BIT_INFO_SHEET_SHOW_BADGES,   13
.equ BIT_INFO_SHEET_SHOW_EXIF,     14
.equ BIT_INFO_SHEET_SHOW_LOCATION, 15
.equ BIT_INFO_SHEET_SHOW_PATH,     16
.equ BIT_INFO_SHEET_SHOW_SYNC,     17
.equ BIT_INFO_SHEET_COMPACT,       18

// GalleryConfig struct offsets
.equ CFG_FLAGS,               8
.equ CFG_BADGE_CLICK_MODE,    16
.equ CFG_TOPBAR_RADIUS,       24
.equ CFG_TOPBAR_OPACITY,      32
.equ CFG_BOTTOM_ICON_SIZE,    40
.equ CFG_BOTTOM_LABEL_SIZE,   48
.equ CFG_BOTTOM_PILL_GAP,     56
.equ CFG_BOTTOM_HORIZ_PAD,    64
.equ CFG_SHEET_RADIUS,        72
.equ CFG_SHEET_OPACITY,       80

// GalleryPhotoInfoSnapshot offsets
.equ INFO_VISIBLE,            0x000
.equ INFO_HAS_BADGES,         0x004
.equ INFO_PHOTO_ID,           0x008
.equ INFO_DATE_LINE,          0x010
.equ INFO_FILENAME_LINE,      0x158
.equ INFO_ADJUST_LABEL,       0x2a0
.equ INFO_DEVICE_LINE,        0x3e8
.equ INFO_BADGE_LINE,         0x530
.equ INFO_LENS_LINE,          0x678
.equ INFO_RESOLUTION_LINE,    0x7c0
.equ INFO_EXIF_LINE,          0x908
.equ INFO_LOCATION_LINE,      0xa50
.equ INFO_PATH_LINE,          0xb98

// Custom PUA vector glyph codepoints (injected by gallery_font_hook.cpp)
.equ CP_SHARE,          0x0F8E01
.equ CP_EDIT,           0x0F8E02
.equ CP_FAVORITES,      0x0F8E03
.equ CP_FAVORITES_FILL, 0x0F8E04
.equ CP_DELETE,         0x0F8E05
.equ CP_MORE_CIRCLE,    0x0F8E06
.equ CP_INFO,           0x0F8E07
.equ CP_INFO_FILL,      0x0F8E08

// Magic sentinel tag stored in MenuActionBarAdapter.#0xf (unboxed double) for split-pill index offset
.equ ADAPTER_OFFSET_MAGIC_HI, 0x7ff84843

// Helper macro: load g_gallery_libapp_base into reg
.macro LOAD_BASE reg
    adrp \reg, g_gallery_libapp_base
    ldr  \reg, [\reg, :lo12:g_gallery_libapp_base]
.endm

// Helper macro: load &g_gallery_config into reg
.macro LOAD_CFG reg
    adrp \reg, g_gallery_config
    add  \reg, \reg, :lo12:g_gallery_config
.endm

// Helper macro: load &g_gallery_photo_info into reg
.macro LOAD_INFO reg
    adrp \reg, g_gallery_photo_info
    add  \reg, \reg, :lo12:g_gallery_photo_info
.endm

// Helper macro: call Dart AOT function at RVA inside libapp.so (clobbers x16, x17, x30)
.macro CALL_DART rva
    LOAD_BASE x16
    mov  x17, #(\rva & 0xffff)
    movk x17, #((\rva >> 16) & 0xffff), lsl #16
    add  x16, x16, x17
    blr  x16
.endm

// Helper macro: jump to Dart AOT address at RVA inside libapp.so (clobbers x16, x17)
.macro JMP_DART rva
    LOAD_BASE x16
    mov  x17, #(\rva & 0xffff)
    movk x17, #((\rva >> 16) & 0xffff), lsl #16
    add  x16, x16, x17
    br   x16
.endm

// Helper macro: load ObjectPool entry at offset > 0xfff into dst
.macro LOAD_PP dst, off
    add  \dst, x27, #((\off >> 12) & 0xfff), lsl #12
    ldr  \dst, [\dst, #(\off & 0xfff)]
.endm

// ============================================================================
// INTERNAL DART AOT BUILDER HELPERS (called via bl from hook leaves)
// All preserve x19-x28, use Dart stack x15 for Dart frame/locals!
// ============================================================================

// Allocate boxed _Double from d0 -> returns tagged _Double in x0.
gallery_alloc_double:
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    ldp  x0, x1, [x26, #0x60]
    add  x0, x0, #0x10
    cmp  x1, x0
    b.ls 1f
    str  x0, [x26, #0x60]
    sub  x0, x0, #0xf
    mov  x1, #0xe15c
    movk x1, #3, lsl #16
    stur x1, [x0, #-1]
    stur d0, [x0, #7]
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret
1:
    str  q0, [x15, #-0x10]!
    CALL_DART 0x15e24bc
    ldr  q0, [x15], #0x10
    stur d0, [x0, #7]
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret

// Allocate Color(a=d0, r=d1, g=d2, b=d3) with ColorSpace.sRGB -> returns tagged Color in x0.
gallery_alloc_color:
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    sub  x15, x15, #0x20
    stur d0, [x29, #-0x08]
    stur d1, [x29, #-0x10]
    stur d2, [x29, #-0x18]
    stur d3, [x29, #-0x20]
    CALL_DART 0x13e95a4
    ldr  x1, [x27, #0x6a88]       // ColorSpace.sRGB
    stur w1, [x0, #0x27]
    ldur d0, [x29, #-0x08]
    stur d0, [x0, #7]
    ldur d1, [x29, #-0x10]
    stur d1, [x0, #0xf]
    ldur d2, [x29, #-0x18]
    stur d2, [x0, #0x17]
    ldur d3, [x29, #-0x20]
    stur d3, [x0, #0x1f]
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret

// Allocate Dart _TwoByteString from Utf16Line* in x1 -> returns tagged String in x0 (or empty string).
gallery_alloc_utf16_str:
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    sub  x15, x15, #0x10
    stur x1, [x29, #-0x08]
    ldr  w3, [x1, #0]             // length
    cbz  w3, 2f
    lsl  x2, x3, #1               // Smi length
    CALL_DART 0x139ef38           // _TwoByteString._allocate
    ldur x1, [x29, #-0x08]
    ldr  w3, [x1, #0]
    add  x4, x1, #8               // src chars[]
    add  x5, x0, #0xf             // dst [x0 + 0xf]
1:
    cbz  w3, 3f
    ldrh w6, [x4], #2
    strh w6, [x5], #2
    sub  w3, w3, #1
    b    1b
2:
    ldr  x0, [x27, #0x920]        // PP[0x920] = ''
3:
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret

// Append tagged Dart object x2 to _GrowableList x1 (with grow + GC write barrier).
gallery_list_append:
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    sub  x15, x15, #0x20
    stur x1, [x29, #-0x08]        // list
    stur x2, [x29, #-0x10]        // elem
    ldur w3, [x1, #0xb]           // len smi
    ldur w4, [x1, #0xf]           // backing _List compressed
    add  x4, x4, x28, lsl #32
    ldur w5, [x4, #0xb]           // cap smi
    sbfx x3, x3, #1, #0x1f        // len
    stur x3, [x29, #-0x18]
    sbfx x5, x5, #1, #0x1f        // cap
    cmp  x3, x5
    b.ne 1f
    CALL_DART 0x6980f8            // _GrowableList._grow(x1)
1:
    ldur x2, [x29, #-0x08]        // list
    ldur x3, [x29, #-0x18]        // old len
    add  x4, x3, #1
    lsl  x4, x4, #1
    stur w4, [x2, #0xb]           // list.length = len + 1
    ldur w1, [x2, #0xf]           // backing _List
    add  x1, x1, x28, lsl #32
    ldur x0, [x29, #-0x10]        // elem
    add  x25, x1, x3, lsl #2
    add  x25, x25, #0xf
    str  w0, [x25]
    tbz  w0, #0, 2f
    ldurb w16, [x1, #-1]
    ldurb w17, [x0, #-1]
    and  x16, x17, x16, lsr #2
    tst  x16, x28, lsr #32
    b.eq 2f
    CALL_DART 0x15e0810           // GC write barrier
2:
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret

// Build a Text widget:
//   x1 = Utf16Line*, x2 = Color (tagged), d0 = fontSize, x3 = FontWeight (tagged or x22)
//   returns tagged Text widget in x0.
gallery_make_text:
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    sub  x15, x15, #0x30
    stur x2, [x29, #-0x08]        // color
    stur x3, [x29, #-0x10]        // fontWeight
    stur d0, [x29, #-0x28]        // fontSize
    bl   gallery_alloc_utf16_str  // x0 = String
    stur x0, [x29, #-0x18]
    ldur d0, [x29, #-0x28]
    bl   gallery_alloc_double     // x0 = boxed _Double fontSize
    stur x0, [x29, #-0x20]
    CALL_DART 0x13c6250           // TextStyle
    add  x1, x22, #0x20           // inherit = true
    stur w1, [x0, #7]
    ldur x1, [x29, #-0x08]        // color
    stur w1, [x0, #0xb]
    ldur x1, [x29, #-0x20]        // fontSize
    stur w1, [x0, #0x1f]
    ldur x1, [x29, #-0x10]        // fontWeight
    cmp  w1, w22
    b.eq 1f
    stur w1, [x0, #0x23]
1:
    stur x0, [x29, #-0x20]        // TextStyle
    CALL_DART 0x13c6638           // Text
    ldur x1, [x29, #-0x18]        // String
    stur w1, [x0, #0xb]
    ldur x1, [x29, #-0x20]        // TextStyle
    stur w1, [x0, #0x13]
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret

// Wrap child widget in a floating translucent rounded Container pill:
//   x1 = child widget
//   x2 = is_dark (0 = light, 1 = dark)
//   x3 = has_border (0/1)
//   d0 = corner radius (dp)
//   d1 = horizontal padding (dp)
//   d2 = vertical padding (dp)
//   d3 = background opacity (0..1)
// Returns tagged Container in x0.
gallery_wrap_pill_container:
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    sub  x15, x15, #0x80          // [x29, #-0x08..-0x60] locals; [x15..x15+0x1f] outgoing call args!
    stur x1, [x29, #-0x08]        // child
    stur x2, [x29, #-0x10]        // is_dark
    stur x3, [x29, #-0x18]        // has_border
    stur d0, [x29, #-0x20]        // radius
    stur d1, [x29, #-0x28]        // pad_h
    stur d2, [x29, #-0x30]        // pad_v
    stur d3, [x29, #-0x38]        // opacity

    // 1. EdgeInsets.symmetric(pad_h, pad_v)
    CALL_DART 0x13a6e54
    ldur d1, [x29, #-0x28]
    ldur d2, [x29, #-0x30]
    stur d1, [x0, #7]             // left
    stur d2, [x0, #0xf]           // top
    stur d1, [x0, #0x17]          // right
    stur d2, [x0, #0x1f]          // bottom
    stur x0, [x29, #-0x40]        // padding

    // 2. Radius & BorderRadius.circular(radius)
    CALL_DART 0x13c43dc
    ldur d0, [x29, #-0x20]
    stur d0, [x0, #7]
    stur d0, [x0, #0xf]
    stur x0, [x29, #-0x48]        // Radius
    CALL_DART 0x13c4284
    ldur x1, [x29, #-0x48]
    stur w1, [x0, #7]
    stur w1, [x0, #0xb]
    stur w1, [x0, #0xf]
    stur w1, [x0, #0x13]
    stur x0, [x29, #-0x48]        // BorderRadius

    // 3. Background Color: light=(opacity, 0.97, 0.97, 0.98), dark=(opacity, 0.16, 0.16, 0.18)
    ldur d0, [x29, #-0x38]
    ldur x2, [x29, #-0x10]
    cbnz x2, 1f
    ldr  d1, .Lconst_light_bg
    mov  v2.16b, v1.16b
    mov  v3.16b, v1.16b
    b    2f
1:
    ldr  d1, .Lconst_dark_bg
    mov  v2.16b, v1.16b
    ldr  d3, .Lconst_dark_bg_b
2:
    bl   gallery_alloc_color
    stur x0, [x29, #-0x50]        // bgColor

    // 4. Optional hairline border via Border.all (0xc5aa30)
    ldur x3, [x29, #-0x18]
    cbz  x3, 4f
    ldur x2, [x29, #-0x10]
    cbnz x2, 3f
    ldr  d0, .Lconst_border_light_a
    eor  v1.16b, v1.16b, v1.16b
    eor  v2.16b, v2.16b, v2.16b
    eor  v3.16b, v3.16b, v3.16b
    b    31f
3:
    ldr  d0, .Lconst_border_dark_a
    fmov d1, #1.0
    fmov d2, #1.0
    fmov d3, #1.0
31:
    bl   gallery_alloc_color
    ldr  x16, [x27, #0x4a48]      // PP[0x4a48] = Double(1.0)
    stp  x0, x16, [x15]
    mov  x1, x22
    LOAD_PP x4, 0xa4d88
    CALL_DART 0xc5aa30            // Border.all
    stur x0, [x29, #-0x58]
    b    5f
4:
    stur x22, [x29, #-0x58]
5:
    // 5. BoxDecoration
    CALL_DART 0x13c75a4
    ldur x1, [x29, #-0x50]        // color
    stur w1, [x0, #7]
    ldur x1, [x29, #-0x58]        // border
    stur w1, [x0, #0xf]
    ldur x1, [x29, #-0x48]        // borderRadius
    stur w1, [x0, #0x13]
    LOAD_PP x1, 0x23170           // BoxShape.rectangle
    stur w1, [x0, #0x23]
    stur x0, [x29, #-0x50]        // decoration

    // 6. Container(child, decoration, padding, height=null) via 0x13c7374 + 0x7bbd24
    CALL_DART 0x13c7374
    stur x0, [x29, #-0x60]
    ldur x30, [x29, #-0x40]       // padding
    mov  x16, x22                 // height = null
    stp  x30, x16, [x15, #0x10]
    ldur x30, [x29, #-0x08]       // child
    ldur x16, [x29, #-0x50]       // decoration
    stp  x30, x16, [x15]
    mov  x1, x0
    LOAD_PP x4, 0xbc238
    CALL_DART 0x7bbd24
    ldur x0, [x29, #-0x60]
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret

// Helper: query isDarkMode from BuildContext x1 -> returns 1 (dark) or 0 (light) in x0.
gallery_is_dark_mode:
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    CALL_DART 0x7593a8
    ldur w1, [x0, #7]
    add  x1, x1, x28, lsl #32
    // bit 4 == 0 => true (dark mode); bit 4 == 1 => false (light mode)
    tst  x1, #0x10
    cset x0, eq
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret

// Build Column(children=x1, mainAxisSize=x2, crossAxisAlignment=x3, spacing=d0) -> x0.
gallery_make_column:
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    sub  x15, x15, #0x20
    stur x1, [x29, #-0x08]
    stur x2, [x29, #-0x10]
    stur x3, [x29, #-0x18]
    stur d0, [x29, #-0x20]
    CALL_DART 0x13c738c
    ldr  x1, [x27, #0x6090]       // Axis.vertical
    stur w1, [x0, #0xf]
    LOAD_PP x1, 0x2b968           // MainAxisAlignment.start
    stur w1, [x0, #0x13]
    ldur x1, [x29, #-0x10]        // mainAxisSize
    stur w1, [x0, #0x17]
    ldur x1, [x29, #-0x18]        // crossAxisAlignment
    stur w1, [x0, #0x1b]
    LOAD_PP x1, 0x2b980           // VerticalDirection.down
    stur w1, [x0, #0x23]
    LOAD_PP x1, 0x231d8           // Clip.none
    stur w1, [x0, #0x2b]
    ldur d0, [x29, #-0x20]        // spacing
    stur d0, [x0, #0x2f]
    ldur x1, [x29, #-0x08]        // children
    stur w1, [x0, #0xb]
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret

// Build Row(children=x1, mainAxisAlignment=x2, mainAxisSize=x3, spacing=d0) -> x0.
gallery_make_row:
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    sub  x15, x15, #0x20
    stur x1, [x29, #-0x08]
    stur x2, [x29, #-0x10]
    stur x3, [x29, #-0x18]
    stur d0, [x29, #-0x20]
    CALL_DART 0x14120f0
    ldr  x1, [x27, #0x6098]       // Axis.horizontal
    stur w1, [x0, #0xf]
    ldur x1, [x29, #-0x10]        // mainAxisAlignment
    stur w1, [x0, #0x13]
    ldur x1, [x29, #-0x18]        // mainAxisSize
    stur w1, [x0, #0x17]
    LOAD_PP x1, 0x2d130           // CrossAxisAlignment.center
    stur w1, [x0, #0x1b]
    LOAD_PP x1, 0x2b980           // VerticalDirection.down
    stur w1, [x0, #0x23]
    LOAD_PP x1, 0x231d8           // Clip.none
    stur w1, [x0, #0x2b]
    ldur d0, [x29, #-0x20]        // spacing
    stur d0, [x0, #0x2f]
    ldur x1, [x29, #-0x08]        // children
    stur w1, [x0, #0xb]
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret

// Build the modern grouped-card Photo Info Sheet widget (x1 = is_dark) -> returns Widget in x0.
gallery_build_info_sheet_widget:
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    sub  x15, x15, #0x60
    stur x1, [x29, #-0x08]        // is_dark

    // Allocate text colors: primary, secondary, accent blue (#007AFF)
    cbnz x1, 1f
    // Light mode: primary=#1C1C1E, secondary=#6E6E73
    fmov d0, #1.0
    ldr  d1, .Lconst_text_dark_p
    mov  v2.16b, v1.16b
    mov  v3.16b, v1.16b
    bl   gallery_alloc_color
    stur x0, [x29, #-0x10]        // primaryColor
    fmov d0, #1.0
    ldr  d1, .Lconst_text_dark_s
    mov  v2.16b, v1.16b
    mov  v3.16b, v1.16b
    bl   gallery_alloc_color
    stur x0, [x29, #-0x18]        // secondaryColor
    b    2f
1:
    // Dark mode: primary=#F5F5F7, secondary=#AEAEB2
    fmov d0, #1.0
    ldr  d1, .Lconst_text_light_p
    mov  v2.16b, v1.16b
    mov  v3.16b, v1.16b
    bl   gallery_alloc_color
    stur x0, [x29, #-0x10]
    fmov d0, #1.0
    ldr  d1, .Lconst_text_light_s
    mov  v2.16b, v1.16b
    mov  v3.16b, v1.16b
    bl   gallery_alloc_color
    stur x0, [x29, #-0x18]
2:
    // Accent blue (#007AFF)
    fmov d0, #1.0
    eor  v1.16b, v1.16b, v1.16b
    ldr  d2, .Lconst_accent_g
    fmov d3, #1.0
    bl   gallery_alloc_color
    stur x0, [x29, #-0x20]        // accentColor

    // Allocate outer card children list
    ldr  x1, [x27, #0x6c48]       // TypeArguments<Widget>
    mov  x2, #0
    CALL_DART 0x6982c4
    stur x0, [x29, #-0x28]        // outerChildren

    // --- Top drag handle pill (36 x 4) ---
    CALL_DART 0x1408ca8           // SizedBox
    stur x0, [x29, #-0x30]
    ldr  d0, .Lconst_36
    bl   gallery_alloc_double
    ldur x1, [x29, #-0x30]
    stur w0, [x1, #0xf]           // width = 36
    fmov d0, #4.0
    bl   gallery_alloc_double
    ldur x1, [x29, #-0x30]
    stur w0, [x1, #0x13]          // height = 4
    // Wrap handle in subtle rounded Container
    ldur x1, [x29, #-0x30]
    ldur x2, [x29, #-0x08]
    eor  x2, x2, #1               // inverse tone for handle contrast
    mov  x3, #0
    fmov d0, #2.0
    eor  v1.16b, v1.16b, v1.16b
    eor  v2.16b, v2.16b, v2.16b
    ldr  d3, .Lconst_handle_a
    bl   gallery_wrap_pill_container
    // Center handle inside a Row(MainAxisAlignment.center)
    stur x0, [x29, #-0x30]
    ldr  x1, [x27, #0x6c48]
    mov  x2, #0
    CALL_DART 0x6982c4
    stur x0, [x29, #-0x38]
    mov  x1, x0
    ldur x2, [x29, #-0x30]
    bl   gallery_list_append
    ldur x1, [x29, #-0x38]
    LOAD_PP x2, 0x43458           // MainAxisAlignment.center
    LOAD_PP x3, 0x2b970           // MainAxisSize.max
    eor  v0.16b, v0.16b, v0.16b
    bl   gallery_make_row
    ldur x1, [x29, #-0x28]
    mov  x2, x0
    bl   gallery_list_append

    // --- Header Row: [Date & Time (bold 15), Adjust (blue 14)] ---
    ldr  x1, [x27, #0x6c48]
    mov  x2, #0
    CALL_DART 0x6982c4
    stur x0, [x29, #-0x38]

    LOAD_INFO x1
    add  x1, x1, #INFO_DATE_LINE
    ldur x2, [x29, #-0x10]        // primaryColor
    LOAD_PP x3, 0x73eb0           // FontWeight.w600
    fmov d0, #15.0
    bl   gallery_make_text
    ldur x1, [x29, #-0x38]
    mov  x2, x0
    bl   gallery_list_append

    LOAD_INFO x1
    ldr  w4, [x1, #INFO_ADJUST_LABEL]
    cbz  w4, 3f
    add  x1, x1, #INFO_ADJUST_LABEL
    ldur x2, [x29, #-0x20]        // accentColor
    LOAD_PP x3, 0x73ea0           // FontWeight.w500
    fmov d0, #14.0
    bl   gallery_make_text
    ldur x1, [x29, #-0x38]
    mov  x2, x0
    bl   gallery_list_append
3:
    ldur x1, [x29, #-0x38]
    LOAD_PP x2, 0x43448           // MainAxisAlignment.spaceBetween
    LOAD_PP x3, 0x2b970           // MainAxisSize.max
    fmov d0, #8.0
    bl   gallery_make_row
    ldur x1, [x29, #-0x28]
    mov  x2, x0
    bl   gallery_list_append

    // --- Filename + Sync line ---
    LOAD_INFO x1
    ldr  w4, [x1, #INFO_FILENAME_LINE]
    cbz  w4, 4f
    add  x1, x1, #INFO_FILENAME_LINE
    ldur x2, [x29, #-0x18]        // secondaryColor
    mov  x3, x22
    fmov d0, #13.0
    bl   gallery_make_text
    ldur x1, [x29, #-0x28]
    mov  x2, x0
    bl   gallery_list_append
4:
    // --- Camera / Device + Format Badges Row ---
    LOAD_INFO x4
    ldr  w5, [x4, #INFO_DEVICE_LINE]
    ldr  w6, [x4, #INFO_BADGE_LINE]
    orr  w5, w5, w6
    cbz  w5, 6f

    ldr  x1, [x27, #0x6c48]
    mov  x2, #0
    CALL_DART 0x6982c4
    stur x0, [x29, #-0x38]

    LOAD_INFO x1
    ldr  w4, [x1, #INFO_DEVICE_LINE]
    cbz  w4, 5f
    add  x1, x1, #INFO_DEVICE_LINE
    ldur x2, [x29, #-0x10]
    LOAD_PP x3, 0x73ea0           // FontWeight.w500
    fmov d0, #14.0
    bl   gallery_make_text
    ldur x1, [x29, #-0x38]
    mov  x2, x0
    bl   gallery_list_append
5:
    LOAD_INFO x1
    ldr  w4, [x1, #INFO_BADGE_LINE]
    cbz  w4, 51f
    add  x1, x1, #INFO_BADGE_LINE
    ldur x2, [x29, #-0x18]
    LOAD_PP x3, 0x73eb0           // FontWeight.w600
    fmov d0, #11.0
    bl   gallery_make_text
    // Wrap badge text in mini capsule
    mov  x1, x0
    ldur x2, [x29, #-0x08]
    mov  x3, #1
    fmov d0, #6.0
    fmov d1, #7.0
    fmov d2, #2.0
    ldr  d3, .Lconst_badge_a
    bl   gallery_wrap_pill_container
    ldur x1, [x29, #-0x38]
    mov  x2, x0
    bl   gallery_list_append
51:
    ldur x1, [x29, #-0x38]
    LOAD_PP x2, 0x43448           // MainAxisAlignment.spaceBetween
    LOAD_PP x3, 0x2b970
    fmov d0, #8.0
    bl   gallery_make_row
    ldur x1, [x29, #-0x28]
    mov  x2, x0
    bl   gallery_list_append
6:
    // --- Lens / Focal / Aperture line ---
    LOAD_INFO x1
    ldr  w4, [x1, #INFO_LENS_LINE]
    cbz  w4, 7f
    add  x1, x1, #INFO_LENS_LINE
    ldur x2, [x29, #-0x18]
    mov  x3, x22
    fmov d0, #13.0
    bl   gallery_make_text
    ldur x1, [x29, #-0x28]
    mov  x2, x0
    bl   gallery_list_append
7:
    // --- Resolution / Megapixels / Size line ---
    LOAD_INFO x1
    ldr  w4, [x1, #INFO_RESOLUTION_LINE]
    cbz  w4, 8f
    add  x1, x1, #INFO_RESOLUTION_LINE
    ldur x2, [x29, #-0x18]
    mov  x3, x22
    fmov d0, #13.0
    bl   gallery_make_text
    ldur x1, [x29, #-0x28]
    mov  x2, x0
    bl   gallery_list_append
8:
    // --- ISO / Shutter EXIF line ---
    LOAD_INFO x1
    ldr  w4, [x1, #INFO_EXIF_LINE]
    cbz  w4, 9f
    add  x1, x1, #INFO_EXIF_LINE
    ldur x2, [x29, #-0x18]
    mov  x3, x22
    fmov d0, #12.0
    bl   gallery_make_text
    ldur x1, [x29, #-0x28]
    mov  x2, x0
    bl   gallery_list_append
9:
    // --- Location line ---
    LOAD_INFO x1
    ldr  w4, [x1, #INFO_LOCATION_LINE]
    cbz  w4, 10f
    add  x1, x1, #INFO_LOCATION_LINE
    ldur x2, [x29, #-0x10]
    mov  x3, x22
    fmov d0, #13.0
    bl   gallery_make_text
    ldur x1, [x29, #-0x28]
    mov  x2, x0
    bl   gallery_list_append
10:
    // --- File Path line ---
    LOAD_INFO x1
    ldr  w4, [x1, #INFO_PATH_LINE]
    cbz  w4, 11f
    add  x1, x1, #INFO_PATH_LINE
    ldur x2, [x29, #-0x18]
    mov  x3, x22
    fmov d0, #11.0
    bl   gallery_make_text
    ldur x1, [x29, #-0x28]
    mov  x2, x0
    bl   gallery_list_append
11:
    // Build inner Column(mainAxisSize=min, crossAxisAlignment=stretch, spacing=6 or 4 in compact)
    ldur x1, [x29, #-0x28]
    LOAD_PP x2, 0x2d128           // MainAxisSize.min
    LOAD_PP x3, 0x2de10           // CrossAxisAlignment.stretch
    LOAD_CFG x4
    ldr  x5, [x4, #CFG_FLAGS]
    tbnz x5, #BIT_INFO_SHEET_COMPACT, 12f
    fmov d0, #6.0
    b    13f
12:
    fmov d0, #3.0
13:
    bl   gallery_make_column
    // Wrap card in rounded floating surface Container
    mov  x1, x0
    ldur x2, [x29, #-0x08]        // is_dark
    mov  x3, #1                   // hairline rim border
    LOAD_CFG x4
    ldr  d0, [x4, #CFG_SHEET_RADIUS]
    ldr  x5, [x4, #CFG_FLAGS]
    tbnz x5, #BIT_INFO_SHEET_COMPACT, 14f
    fmov d1, #18.0
    fmov d2, #14.0
    b    15f
14:
    fmov d1, #14.0
    fmov d2, #10.0
15:
    ldr  d3, [x4, #CFG_SHEET_OPACITY]
    bl   gallery_wrap_pill_container

    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret

// ============================================================================
// 1. CUSTOM VECTOR ICON HOOKS (0x1250b24..0x1250c5c, 0x12504b8, 0xd7a414, 0xd7a3f0)
// ============================================================================

.macro DEFINE_ICON_HOOK sym, orig_rva, custom_cp
.global \sym
\sym:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 1f
    tbz  x17, #BIT_BOTTOM_CUSTOM_ICONS, 1f
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    CALL_DART 0x152182c           // HyperSymbolIcon allocator
    mov  x1, #(\custom_cp & 0xffff)
    movk x1, #((\custom_cp >> 16) & 0xffff), lsl #16
    stur x1, [x0, #7]
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret
1:
    stp  x29, x30, [x15, #-0x10]!
    JMP_DART (\orig_rva + 4)
.endm

DEFINE_ICON_HOOK gallery_hook_icon_delete,        0x1250b24, CP_DELETE
DEFINE_ICON_HOOK gallery_hook_icon_edit,          0x1250b48, CP_EDIT
DEFINE_ICON_HOOK gallery_hook_icon_favorite,      0x1250b90, CP_FAVORITES
DEFINE_ICON_HOOK gallery_hook_icon_more,          0x1250bb4, CP_MORE_CIRCLE
DEFINE_ICON_HOOK gallery_hook_icon_share,         0x1250c5c, CP_SHARE
DEFINE_ICON_HOOK gallery_hook_icon_favorite_fill, 0x0d7a414, CP_FAVORITES_FILL

// DETAILS icon (0x12504b8): return vector Info (U+0F8E07) or InfoFill (U+0F8E08 when sheet open)
.global gallery_hook_icon_details
gallery_hook_icon_details:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 2f
    tbz  x17, #BIT_BOTTOM_CUSTOM_ICONS, 2f
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    CALL_DART 0x152182c
    LOAD_INFO x16
    ldr  w17, [x16, #INFO_VISIBLE]
    cbnz w17, 1f
    mov  x1, #(CP_INFO & 0xffff)
    movk x1, #((CP_INFO >> 16) & 0xffff), lsl #16
    b    11f
1:
    mov  x1, #(CP_INFO_FILL & 0xffff)
    movk x1, #((CP_INFO_FILL >> 16) & 0xffff), lsl #16
11:
    stur x1, [x0, #7]
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret
2:
    stp  x29, x30, [x15, #-0x10]!
    JMP_DART 0x12504bc

// Filled favorite color (0xd7a3f0): return crimson #FA382E when red_favorite is enabled
.global gallery_hook_color_favorite_fill
gallery_hook_color_favorite_fill:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 1f
    tbz  x17, #BIT_BOTTOM_RED_FAVORITE, 1f
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    fmov d0, #1.0
    ldr  d1, .Lconst_fav_r        // 250/255
    ldr  d2, .Lconst_fav_g        // 56/255
    ldr  d3, .Lconst_fav_b        // 46/255
    bl   gallery_alloc_color
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret
1:
    ldur w2, [x1, #7]
    JMP_DART 0xd7a3f4

// 0xd79f58: IconWidget converter (stur w1, [x0, #0xb]; fmov d0, #28.0; stur d0, [x0, #0xf])
// Applies configurable bottom_bar_icon_size when enabled!
.global gallery_hook_icon_size
gallery_hook_icon_size:
    stur w1, [x0, #0xb]
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 1f
    ldr  d0, [x16, #CFG_BOTTOM_ICON_SIZE]
    b    2f
1:
    fmov d0, #28.0
2:
    stur d0, [x0, #0xf]
    JMP_DART 0xd79f64

// ============================================================================
// 2. TOP BAR HOOKS: More replaces MotionPhoto Play & swaps with Rotate + Floating Pills
// ============================================================================

// 0xdacdc4: tbz w0, #4, #0xdace80 (skip MotionPhoto Play button [▷] when More replaces it)
.global gallery_hook_topbar_skip_motion
gallery_hook_topbar_skip_motion:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 1f
    tbnz x17, #BIT_TOPBAR_MORE_REPLACES, 2f
1:
    tbz  w0, #4, 2f
    JMP_DART 0xdacdc8
2:
    JMP_DART 0xdace80

// 0xdad044: tbnz w0, #4, #0xdad1b0 (keep More popup button path enabled AFTER Rotate!)
.global gallery_hook_topbar_force_more
gallery_hook_topbar_force_more:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 1f
    tbnz x17, #BIT_TOPBAR_MORE_REPLACES, 2f
1:
    tbnz w0, #4, 3f
2:
    JMP_DART 0xdad048
3:
    JMP_DART 0xdad1b0

// 0xdad0c8: ldur x1, [x29, #-8]; bl #0xd79f98 (getBarItems for TopBar)
// When on phone (isBottomMenuMode) & More moved to TopBar, return empty barItems so ONLY
// the More popup button (_cSb) is appended after Rotate!
.global gallery_hook_topbar_empty_bar
gallery_hook_topbar_empty_bar:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 1f
    tbz  x17, #BIT_TOPBAR_MORE_REPLACES, 1f
    // Check if bottom menu is active (normal phone mode) -> return empty GrowableList<DHb>
    LOAD_PP x1, 0x4ac08           // TypeArguments<DHb>
    mov  x2, #0
    CALL_DART 0x6982c4
    JMP_DART 0xdad0d0
1:
    ldur x1, [x29, #-8]
    JMP_DART 0xdad0cc

// 0xdac9c4: bl #0x13c738c (TopBar Title+Subtitle Column build)
// Centers title+subtitle and wraps in floating capsule pill when enabled.
.global gallery_hook_topbar_title_column
gallery_hook_topbar_title_column:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 9f
    tst  x17, #((1 << BIT_TOPBAR_FLOATING_PILLS) | (1 << BIT_TOPBAR_CENTER_TITLE))
    b.eq 9f

    // Build centered Column([title, subtitle]) with MainAxisSize.min, CrossAxisAlignment.center
    ldur x1, [x29, #-8]           // children list [title, subtitle]
    LOAD_PP x2, 0x2d128           // MainAxisSize.min
    LOAD_PP x3, 0x2d130           // CrossAxisAlignment.center
    eor  v0.16b, v0.16b, v0.16b
    bl   gallery_make_column
    stur x0, [x29, #-0x20]

    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_TOPBAR_FLOATING_PILLS, 2f

    // Query theme dark mode from BuildContext (stored in [x29, #0x10]->[#0x17]->[#0x13])
    ldr  x4, [x29, #0x10]
    ldur w5, [x4, #0x17]
    add  x5, x5, x28, lsl #32
    ldur w1, [x5, #0x13]
    add  x1, x1, x28, lsl #32
    bl   gallery_is_dark_mode
    mov  x2, x0                   // is_dark
    ldur x1, [x29, #-0x20]        // Column widget
    LOAD_CFG x4
    ldr  x5, [x4, #CFG_FLAGS]
    ubfx x3, x5, #BIT_TOPBAR_PILL_BORDER, #1
    ldr  d0, [x4, #CFG_TOPBAR_RADIUS]
    fmov d1, #14.0                // horizontal padding
    fmov d2, #6.0                 // vertical padding
    ldr  d3, [x4, #CFG_TOPBAR_OPACITY]
    bl   gallery_wrap_pill_container
    stur x0, [x29, #-0x20]
2:
    JMP_DART 0xdaca20
9:
    CALL_DART 0x13c738c
    JMP_DART 0xdac9c8

// 0xdafde4: TopBar Back button builder epilogue (x0 = Opacity(BackButton))
.global gallery_hook_topbar_back_pill
gallery_hook_topbar_back_pill:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 1f
    tbz  x17, #BIT_TOPBAR_FLOATING_PILLS, 1f
    stur x0, [x29, #-0x18]
    // BuildContext is in closure context ([x29, #0x10]->[#0x17]->[#0x13])
    ldr  x4, [x29, #0x10]
    ldur w5, [x4, #0x17]
    add  x5, x5, x28, lsl #32
    ldur w1, [x5, #0x13]
    add  x1, x1, x28, lsl #32
    bl   gallery_is_dark_mode
    mov  x2, x0
    ldur x1, [x29, #-0x18]
    LOAD_CFG x4
    ldr  x5, [x4, #CFG_FLAGS]
    ubfx x3, x5, #BIT_TOPBAR_PILL_BORDER, #1
    ldr  d0, [x4, #CFG_TOPBAR_RADIUS]
    fmov d1, #7.0
    fmov d2, #7.0
    ldr  d3, [x4, #CFG_TOPBAR_OPACITY]
    bl   gallery_wrap_pill_container
1:
    mov  x15, x29
    JMP_DART 0xdafde8

// 0xdad7c0: RotateLockIcon epilogue (ldur x0, [x29, #-8] -> widget)
.global gallery_hook_topbar_rotate_pill
gallery_hook_topbar_rotate_pill:
    ldur x0, [x29, #-8]
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 1f
    tbz  x17, #BIT_TOPBAR_FLOATING_PILLS, 1f
    stur x0, [x29, #-8]
    ldur x1, [x29, #-0x20]        // closure ctx -> [#0xf] = BuildContext
    ldur w1, [x1, #0xf]
    add  x1, x1, x28, lsl #32
    bl   gallery_is_dark_mode
    mov  x2, x0
    ldur x1, [x29, #-8]
    LOAD_CFG x4
    ldr  x5, [x4, #CFG_FLAGS]
    ubfx x3, x5, #BIT_TOPBAR_PILL_BORDER, #1
    ldr  d0, [x4, #CFG_TOPBAR_RADIUS]
    fmov d1, #6.0
    fmov d2, #6.0
    ldr  d3, [x4, #CFG_TOPBAR_OPACITY]
    bl   gallery_wrap_pill_container
1:
    JMP_DART 0xdad7c4

// 0xdad4b4: TopBar More popup button (_cSb) appended into list ([x29, #-0x40])
// Wrap the newly created _cSb ([x29, #-8]) in a floating pill before returning!
.global gallery_hook_topbar_more_pill
gallery_hook_topbar_more_pill:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 1f
    tbz  x17, #BIT_TOPBAR_FLOATING_PILLS, 1f
    // Replace the last element of list [x29, #-0x40] (which is [x29, #-8]) with pill-wrapped widget
    // Use light/dark from last slot? Actually we don't have BuildContext in 0xdad1d0 frame;
    // keep pill neutral translucent glass that looks crisp in both light & dark!
    ldur x1, [x29, #-8]           // _cSb widget
    mov  x2, #0                   // clean frosted light-neutral pill
    LOAD_CFG x4
    ldr  x5, [x4, #CFG_FLAGS]
    ubfx x3, x5, #BIT_TOPBAR_PILL_BORDER, #1
    ldr  d0, [x4, #CFG_TOPBAR_RADIUS]
    fmov d1, #6.0
    fmov d2, #6.0
    ldr  d3, [x4, #CFG_TOPBAR_OPACITY]
    bl   gallery_wrap_pill_container
    stur x0, [x29, #-8]
    // Store wrapped widget back into last slot of list [x29, #-0x40]
    ldur x2, [x29, #-0x40]
    ldur w3, [x2, #0xb]           // len smi
    sbfx x3, x3, #1, #0x1f
    sub  x3, x3, #1
    ldur w1, [x2, #0xf]
    add  x1, x1, x28, lsl #32
    add  x25, x1, x3, lsl #2
    add  x25, x25, #0xf
    str  w0, [x25]
    tbz  w0, #0, 1f
    ldurb w16, [x1, #-1]
    ldurb w17, [x0, #-1]
    and  x16, x17, x16, lsr #2
    tst  x16, x28, lsr #32
    b.eq 1f
    CALL_DART 0x15e0810
1:
    ldur x2, [x29, #-0x40]
    JMP_DART 0xdad4bc

// ============================================================================
// 3. TOP-LEFT DYNAMIC / MOTION PHOTO BADGE HOOKS (0x1136978, 0x1136558 & 0x15a3edc)
// ============================================================================

// 0x1136978: isCapsuleUnclickable(x1 = BuildContext, x2 = capsule NWa enum)
// Polarity verified at 0x113650c & 0x15a38fc: tbnz w0, #4 (false = x22+0x30) ALLOWS click;
// true (x22+0x20) DISABLES click!
.global gallery_hook_capsule_can_click
gallery_hook_capsule_can_click:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 9f
    // Check if x2 is motionPhoto (PP[0x20118]), livephoto4k (PP[0x20120]), or livephoto8k (PP[0x20128])
    LOAD_PP x17, 0x20118
    cmp  w2, w17
    b.eq 1f
    LOAD_PP x17, 0x20120
    cmp  w2, w17
    b.eq 1f
    LOAD_PP x17, 0x20128
    cmp  w2, w17
    b.ne 9f
1:
    ldr  w17, [x16, #CFG_BADGE_CLICK_MODE]
    cbz  w17, 2f                  // 0 = Play Motion Photo -> return false (clickable!)
    cmp  w17, #2
    b.eq 3f                       // 2 = Disabled -> return true (unclickable!)
    b    9f                       // 1 = Original editor -> fall through
2:
    add  x0, x22, #0x30           // false => clickable!
    ret
3:
    add  x0, x22, #0x20           // true => disabled!
    ret
9:
    stp  x29, x30, [x15, #-0x10]!
    JMP_DART 0x113697c

// 0x1136558: tbnz w0, #4, #0x11365ac (inside 0x11364d4 motionPhoto arrow check)
// When badge_click_mode == 0 (Play Motion Photo), force proceeding to 0x113655c so
// MainCapsule shows the arrow and attaches GestureDetector.onTap even if motion edit is unsupported!
.global gallery_hook_capsule_motion_arrow
gallery_hook_capsule_motion_arrow:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 1f
    ldr  w17, [x16, #CFG_BADGE_CLICK_MODE]
    cbz  w17, 2f                  // 0 = Play Motion Photo -> always allow arrow/tap!
1:
    tbnz w0, #4, 3f
2:
    JMP_DART 0x113655c
3:
    JMP_DART 0x11365ac

// 0x15a3edc: MainCapsule.onTap matched livephoto8k/livephoto4k/motionPhoto
// [x29, #-0x20]->[#0x13] = PhotoViewController, [x29, #-0x30] = currentPhotoInfo
.global gallery_hook_capsule_on_tap_motion
gallery_hook_capsule_on_tap_motion:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 9f
    ldr  w17, [x16, #CFG_BADGE_CLICK_MODE]
    cbz  w17, 1f                  // 0 = Play Motion Photo
    cmp  w17, #2
    b.eq 8f                       // 2 = Disabled -> no-op async completion
    b    9f                       // 1 = Original editor
1:
    // Exact verified startPlayMotionPhoto sequence from 0xdae2bc..0xdae350:
    // 1. Call 0x90efb0(ctrl, PP[0x2c0])
    ldur x0, [x29, #-0x20]
    ldur w1, [x0, #0x13]
    add  x1, x1, x28, lsl #32     // PhotoViewController
    ldr  x4, [x27, #0x2c0]
    CALL_DART 0x90efb0
    // 2. Box photoId = [currentPhotoInfo, #7]
    ldur x0, [x29, #-0x30]
    ldur x2, [x0, #7]
    sbfiz x0, x2, #1, #0x1f
    cmp  x2, x0, asr #1
    b.eq 2f
    CALL_DART 0x15e27ec
    stur x2, [x0, #7]
2:
    // 3. Call 0x7d4570(ctrl, boxedPhotoId) -> MotionPhotoPlayerController
    ldur x3, [x29, #-0x20]
    ldur w1, [x3, #0x13]
    add  x1, x1, x28, lsl #32
    mov  x2, x0
    CALL_DART 0x7d4570
    cmp  w0, w22
    b.eq 8f
    // 4. Call 0x14b8468(playerCtrl, PP[0x2c0]) -> startPlayMotionPhoto!
    mov  x1, x0
    ldr  x4, [x27, #0x2c0]
    CALL_DART 0x14b8468
8:
    JMP_DART 0x15a4204            // clean async Future completion
9:
    mov  x1, x2
    JMP_DART 0x15a3ee0

// ============================================================================
// 4. MENU MANAGER REORDERING & 3-PART SPLIT FLOATING BOTTOM BAR
// ============================================================================

// 0x13d5e78: PhotoViewMenuManager before publishing barMenu ([x29, #-0x18]) & moreMenu ([x29, #-0x38])
.global gallery_hook_menu_publish
gallery_hook_menu_publish:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 9f
    tbz  x17, #BIT_BOTTOM_REORDER_ITEMS, 9f

    // Reserve native stack buffer for up to 16 compressed pointers + saved Dart regs
    sub  sp, sp, #0x80
    stp  x15, x29, [sp, #0x00]
    stp  x30, x28, [sp, #0x10]

    ldur x0, [x29, #-0x18]        // bar_list_tagged
    ldur x1, [x29, #-0x38]        // more_list_tagged
    lsl  x2, x28, #32             // heap_base_shifted
    LOAD_PP x3, 0x21420           // SEND
    LOAD_PP x4, 0x21718           // FAVORITE
    LOAD_PP x5, 0x217e0           // DETAILS
    LOAD_PP x6, 0x1ccf0           // EDIT
    LOAD_PP x7, 0x1cd18           // EDIT_VIDEO
    LOAD_PP x8, 0x217d8           // DELETE
    LOAD_PP x9, 0x21798           // MORE
    add  x10, sp, #0x30           // out_items[16]
    mov  x11, #16
    // Stack args for AAPCS64 (args 8..11 on sp)
    sub  sp, sp, #0x20
    stp  x8, x9, [sp, #0x00]
    stp  x10, x11, [sp, #0x10]
    bl   gallery_plan_reordered_bar_menu
    add  sp, sp, #0x20

    ldp  x15, x29, [sp, #0x00]
    ldp  x30, x28, [sp, #0x10]
    cbz  x0, 8f

    // Allocate a fresh _GrowableList with TypeArgs PP[0x21448] and append planned items with GC barrier
    str  x0, [sp, #0x20]          // save count
    LOAD_PP x1, 0x21448
    mov  x2, #0
    CALL_DART 0x6982c4
    str  x0, [sp, #0x28]          // save new_bar_list

    mov  x9, #0                   // idx
1:
    ldr  x10, [sp, #0x20]
    cmp  x9, x10
    b.ge 2f
    add  x11, sp, #0x30
    ldr  w2, [x11, x9, lsl #2]    // compressed item
    add  x2, x2, x28, lsl #32
    ldr  x1, [sp, #0x28]
    str  x9, [sp, #0x18]          // preserve loop idx across call
    bl   gallery_list_append
    ldr  x9, [sp, #0x18]
    add  x9, x9, #1
    b    1b
2:
    ldr  x0, [sp, #0x28]
    stur x0, [x29, #-0x18]        // replace barMenu with reordered list!
8:
    add  sp, sp, #0x80
9:
    ldur x0, [x29, #-0x10]
    JMP_DART 0x13d5e7c

// Helper: populate a single EHb (HyperBottomMenuBar) pill inside BottomMenuBar.build's frame!
//   x1 = sub-barItems (List<DHb>)
//   x2 = MenuActionBarAdapter (tagged)
//   x3 = allow_more (0 = hide moreIcon, 1 = keep stock moreIcon)
//   x4 = caller_fp (BottomMenuBar.build's x29)
// NOTE: Dart AOT callees clobber x19/x20/x23/x24/x25; all live state is saved in [x29, #-...]!
// Returns tagged EHb in x0.
gallery_build_ehb_pill:
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    sub  x15, x15, #0x30
    stur x1, [x29, #-0x08]        // subItems
    stur x2, [x29, #-0x10]        // adapter
    stur x3, [x29, #-0x18]        // allow_more
    stur x4, [x29, #-0x28]        // caller_fp

    CALL_DART 0x14f4fa8           // alloc EHb
    stur x0, [x29, #-0x20]
    ldur x1, [x29, #-0x08]
    stur w1, [x0, #0xb]           // barItems

    // onBarItemTap closure (PP[0x7c0c8], context = adapter)
    ldur x2, [x29, #-0x10]
    LOAD_PP x1, 0x7c0c8
    CALL_DART 0x15e1898
    mov  x1, x0
    ldur x0, [x29, #-0x20]
    stur w1, [x0, #0xf]
    stur xzr, [x0, #0x13]

    // Configurable iconSize, labelSize, spacing
    LOAD_CFG x4
    ldr  d0, [x4, #CFG_BOTTOM_ICON_SIZE]
    stur d0, [x0, #0x23]
    ldr  d0, [x4, #CFG_BOTTOM_LABEL_SIZE]
    stur d0, [x0, #0x2b]
    fmov d0, #2.0
    stur d0, [x0, #0x33]

    ldur x9, [x29, #-0x28]        // caller_fp
    ldur x1, [x9, #-0x70]
    stur w1, [x0, #0x3f]
    ldr  x1, [x27, #0x77d0]
    stur w1, [x0, #0x47]
    LOAD_PP x1, 0x2e2c8
    stur w1, [x0, #0x4b]
    add  x17, x27, #0x28, lsl #12
    ldr  d0, [x17, #0x770]
    stur d0, [x0, #0x4f]
    LOAD_PP x1, 0x28778
    stur w1, [x0, #0x57]

    ldur x3, [x29, #-0x18]
    cbz  x3, 1f
    ldur x1, [x9, #-0x40]         // moreIcon
    stur w1, [x0, #0x5b]
    ldur x1, [x9, #-0x48]         // moreItems
    stur w1, [x0, #0x5f]
    ldur x1, [x9, #-0x20]         // onMoreSelected
    stur w1, [x0, #0x63]
    b    2f
1:
    stur w22, [x0, #0x5b]         // moreIcon = null
    stur w22, [x0, #0x5f]         // moreItems = null
    stur w22, [x0, #0x63]         // onMoreSelected = null
2:
    LOAD_PP x1, 0x7e340
    mov  x2, x22
    CALL_DART 0x15e1898
    mov  x1, x0
    ldur x0, [x29, #-0x20]
    stur w1, [x0, #0x67]

    ldur x9, [x29, #-0x28]        // reload caller_fp after Dart call
    ldur x1, [x9, #-0x60]
    stur w1, [x0, #0x6f]
    LOAD_PP x1, 0x24270           // Double(inf)
    stur w1, [x0, #0x73]
    ldur x1, [x9, #-0x50]
    stur w1, [x0, #0x77]
    add  x1, x22, #0x30           // false
    stur w1, [x0, #0x7b]
    stur xzr, [x0, #0x87]
    ldur x2, [x9, #-0x78]
    sbfx x3, x2, #1, #0x1f
    stur x3, [x0, #0x8f]
    mov  x2, #1
    stur x2, [x0, #0x97]
    LOAD_PP x2, 0x49c68           // tIb['white']
    stur w2, [x0, #0xb3]
    stur w1, [x0, #0xbb]

    // hideLabel ([EHb, #0xbf]): true (x22+0x20) if BIT_BOTTOM_HIDE_LABELS set, else stock [x9, #-0x68]
    LOAD_CFG x4
    ldr  x5, [x4, #CFG_FLAGS]
    tbnz x5, #BIT_BOTTOM_HIDE_LABELS, 3f
    ldur x2, [x9, #-0x68]
    b    4f
3:
    add  x2, x22, #0x20           // hideLabel = true!
4:
    stur w2, [x0, #0xbf]
    stur w1, [x0, #0xcb]
    add  x1, x22, #0x20
    stur w1, [x0, #0xc3]
    stur w1, [x0, #0xc7]
    // key = null for split pills so Flutter reconciles cleanly by position
    stur w22, [x0, #7]

    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret

// Helper: clone MenuActionBarAdapter (x2 = orig_adapter) with magic offset sentinel in #0xf
//   x1 = offset (uint32)
//   x2 = original MenuActionBarAdapter (tagged)
// Returns tagged adapter in x0.
gallery_clone_adapter_with_offset:
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    sub  x15, x15, #0x10
    stur x1, [x29, #-0x08]
    stur x2, [x29, #-0x10]
    CALL_DART 0x1521838
    ldur x2, [x29, #-0x10]        // original adapter
    ldur w3, [x2, #7]             // PhotoViewController
    stur w3, [x0, #7]
    ldur w3, [x2, #0xb]           // BuildContext
    stur w3, [x0, #0xb]
    ldur w3, [x2, #0x17]          // isVideoMode
    stur w3, [x0, #0x17]
    // Store magic quiet-NaN tag: (0x7ff84843 << 32) | offset at [x0, #0xf]
    ldur x1, [x29, #-0x08]
    mov  x3, #0x4843
    movk x3, #0x7ff8, lsl #16
    lsl  x3, x3, #32
    orr  x3, x3, x1
    stur x3, [x0, #0xf]
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    ret

// 0xd79244: BottomMenuBar.build right before allocating EHb
// NOTE: x29 is ALWAYS preserved by Dart callees; never keep live values in x19/x20 across Dart calls!
.global gallery_hook_bottom_bar_build
gallery_hook_bottom_bar_build:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 99f

    // Sync active photo id with Photo Info Sheet so swiping closes stale card
    ldur x3, [x29, #-0x18]        // PhotoViewController
    mov  x17, #0x317
    ldr  w1, [x3, x17]
    add  x1, x1, x28, lsl #32
    ldr  x16, [x27, #0x40]        // sentinel
    cmp  w1, w16
    b.eq 1f
    ldur x2, [x1, #0x1f]
    CALL_DART 0x815350            // currentPhotoInfo
    ldur x0, [x0, #7]             // raw int64 photoId
    sub  sp, sp, #0x20
    stp  x15, x29, [sp, #0x00]
    stp  x30, x28, [sp, #0x10]
    bl   gallery_photo_info_sync_photo_id
    ldp  x15, x29, [sp, #0x00]
    ldp  x30, x28, [sp, #0x10]
    add  sp, sp, #0x20
1:
    // Reserve native stack scratch: [sp, #0x00] = N, [sp, #0x08] = loop_i, [sp, #0x10] = loop_end
    sub  sp, sp, #0x20

    // Check barItems length ([x29, #-0x38])
    ldur x4, [x29, #-0x38]
    ldur w5, [x4, #0xb]
    sbfx x9, x5, #1, #0x1f        // N = barItems.length
    str  x9, [sp, #0x00]

    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_BOTTOM_SPLIT_LAYOUT, 20f
    cmp  x9, #3
    b.lt 20f

    // --- 3-PART SPLIT FLOATING BOTTOM BAR: [Left(0)] | [Center(1..N-2)] | [Right(N-1)] ---
    sub  x15, x15, #0x30          // local Dart scratch slots on x15: [x15..x15+0x28]
    // 1. Build Left list = [barItems[0]] with exact TypeArguments<DHb> (PP[0x4ac08])
    LOAD_PP x1, 0x4ac08
    mov  x2, #0
    CALL_DART 0x6982c4
    str  x0, [x15, #0x00]
    ldur x4, [x29, #-0x38]
    ldur w5, [x4, #0xf]
    add  x5, x5, x28, lsl #32
    ldur w2, [x5, #0xf]           // barItems[0]
    add  x2, x2, x28, lsl #32
    mov  x1, x0
    bl   gallery_list_append
    mov  x1, #0
    ldur x2, [x29, #-0x28]        // orig_adapter
    bl   gallery_clone_adapter_with_offset
    mov  x2, x0
    ldr  x1, [x15, #0x00]
    mov  x3, #0
    mov  x4, x29
    bl   gallery_build_ehb_pill
    str  x0, [x15, #0x08]         // Left EHb pill

    // 2. Build Center list = [barItems[1 .. N-2]]
    LOAD_PP x1, 0x4ac08
    mov  x2, #0
    CALL_DART 0x6982c4
    str  x0, [x15, #0x00]
    mov  x9, #1
    ldr  x10, [sp, #0x00]         // N
    sub  x10, x10, #1             // end = N - 1
10:
    cmp  x9, x10
    b.ge 11f
    ldur x4, [x29, #-0x38]
    ldur w5, [x4, #0xf]
    add  x5, x5, x28, lsl #32
    add  x6, x5, x9, lsl #2
    ldur w2, [x6, #0xf]
    add  x2, x2, x28, lsl #32
    ldr  x1, [x15, #0x00]
    stp  x9, x10, [sp, #0x08]
    bl   gallery_list_append
    ldp  x9, x10, [sp, #0x08]
    add  x9, x9, #1
    b    10b
11:
    mov  x1, #1                   // index offset = +1
    ldur x2, [x29, #-0x28]        // orig_adapter
    bl   gallery_clone_adapter_with_offset
    mov  x2, x0
    ldr  x1, [x15, #0x00]
    mov  x3, #0
    mov  x4, x29
    bl   gallery_build_ehb_pill
    str  x0, [x15, #0x10]         // Center EHb pill

    // 3. Build Right list = [barItems[N-1]]
    LOAD_PP x1, 0x4ac08
    mov  x2, #0
    CALL_DART 0x6982c4
    str  x0, [x15, #0x00]
    ldr  x9, [sp, #0x00]          // N
    sub  x9, x9, #1               // N - 1
    ldur x4, [x29, #-0x38]
    ldur w5, [x4, #0xf]
    add  x5, x5, x28, lsl #32
    add  x6, x5, x9, lsl #2
    ldur w2, [x6, #0xf]
    add  x2, x2, x28, lsl #32
    mov  x1, x0
    bl   gallery_list_append
    ldr  x1, [sp, #0x00]          // N
    sub  x1, x1, #1               // index offset = +(N-1)
    ldur x2, [x29, #-0x28]        // orig_adapter
    bl   gallery_clone_adapter_with_offset
    mov  x2, x0
    ldr  x1, [x15, #0x00]
    mov  x3, #0
    mov  x4, x29
    bl   gallery_build_ehb_pill
    str  x0, [x15, #0x18]         // Right EHb pill

    // 4. Assemble horizontal Row(spaceBetween, [Left, Center, Right])
    ldr  x1, [x27, #0x6c48]       // TypeArguments<Widget>
    mov  x2, #0
    CALL_DART 0x6982c4
    str  x0, [x15, #0x00]
    mov  x1, x0
    ldr  x2, [x15, #0x08]
    bl   gallery_list_append
    ldr  x1, [x15, #0x00]
    ldr  x2, [x15, #0x10]
    bl   gallery_list_append
    ldr  x1, [x15, #0x00]
    ldr  x2, [x15, #0x18]
    bl   gallery_list_append

    ldr  x1, [x15, #0x00]
    LOAD_PP x2, 0x43448           // MainAxisAlignment.spaceBetween
    LOAD_PP x3, 0x2b970           // MainAxisSize.max
    LOAD_CFG x4
    ldr  d0, [x4, #CFG_BOTTOM_PILL_GAP]
    bl   gallery_make_row
    str  x0, [x15, #0x20]

    // Wrap Row in Padding(horizontal = bottom_bar_horiz_padding)
    CALL_DART 0x13a6e54
    LOAD_CFG x4
    ldr  d0, [x4, #CFG_BOTTOM_HORIZ_PAD]
    stur d0, [x0, #7]             // left
    stur xzr, [x0, #0xf]          // top
    stur d0, [x0, #0x17]          // right
    stur xzr, [x0, #0x1f]         // bottom
    str  x0, [x15, #0x00]
    CALL_DART 0x13c662c           // Padding
    ldr  x1, [x15, #0x00]
    stur w1, [x0, #0xf]
    ldr  x1, [x15, #0x20]
    stur w1, [x0, #0xb]

    add  x15, x15, #0x30
    b    30f

20:
    // --- SINGLE FLOATING PILL MODE (customized icon size / hide labels / optional no-more) ---
    ldur x1, [x29, #-0x38]        // barItems
    ldur x2, [x29, #-0x28]        // adapter
    LOAD_CFG x4
    ldr  x5, [x4, #CFG_FLAGS]
    tst  x5, #(1 << BIT_TOPBAR_MORE_REPLACES)
    cset x3, eq                   // allow_more = !moreReplacesMotion
    mov  x4, x29
    bl   gallery_build_ehb_pill

30:
    // x0 = bottomBarWidget. Check if Photo Info Sheet is currently visible!
    stur x0, [x29, #-0x80]
    LOAD_INFO x4
    ldr  w5, [x4, #INFO_VISIBLE]
    cbz  w5, 40f

    // Build Photo Info Sheet Card and stack it right above bottomBarWidget in a Column!
    ldur x1, [x29, #-0x10]        // BuildContext
    bl   gallery_is_dark_mode
    mov  x1, x0
    bl   gallery_build_info_sheet_widget
    // Wrap sheet card in horizontal Padding(12dp)
    sub  x15, x15, #0x20
    str  x0, [x15, #0x00]
    CALL_DART 0x13a6e54
    fmov d0, #12.0
    stur d0, [x0, #7]
    stur xzr, [x0, #0xf]
    stur d0, [x0, #0x17]
    stur xzr, [x0, #0x1f]
    str  x0, [x15, #0x08]
    CALL_DART 0x13c662c
    ldr  x1, [x15, #0x08]
    stur w1, [x0, #0xf]
    ldr  x1, [x15, #0x00]
    stur w1, [x0, #0xb]
    str  x0, [x15, #0x00]         // paddedSheet

    // Create Column([paddedSheet, bottomBarWidget], mainAxisSize=min, crossAxisAlignment=stretch, spacing=10)
    ldr  x1, [x27, #0x6c48]
    mov  x2, #0
    CALL_DART 0x6982c4
    str  x0, [x15, #0x10]
    mov  x1, x0
    ldr  x2, [x15, #0x00]
    bl   gallery_list_append
    ldr  x1, [x15, #0x10]
    ldur x2, [x29, #-0x80]
    bl   gallery_list_append
    ldr  x1, [x15, #0x10]
    LOAD_PP x2, 0x2d128           // MainAxisSize.min
    LOAD_PP x3, 0x2de10           // CrossAxisAlignment.stretch
    fmov d0, #10.0
    bl   gallery_make_column
    add  x15, x15, #0x20
    stur x0, [x29, #-0x80]

40:
    ldur x0, [x29, #-0x80]
    add  sp, sp, #0x20
    JMP_DART 0xd79364

99:
    CALL_DART 0x14f4fa8
    JMP_DART 0xd79248

// 0xd7c3a4: onBarItemTap(x1 = MenuActionBarAdapter, x2 = index Smi)
// Decodes magic offset tag from [x1, #0xf] so split-pill taps map to exact original index!
.global gallery_hook_bottom_bar_item_tap
gallery_hook_bottom_bar_item_tap:
    ldur x16, [x1, #0xf]
    lsr  x17, x16, #32
    mov  x9, #0x4843
    movk x9, #0x7ff8, lsl #16
    cmp  x17, x9
    b.ne 1f
    and  x16, x16, #0xff          // offset
    add  x2, x2, x16, lsl #1      // Smi index += (offset << 1)
1:
    stp  x29, x30, [x15, #-0x10]!
    JMP_DART 0xd7c3a8

// ============================================================================
// 5. PHOTO INFO SHEET INTERCEPT (0x14b057c)
// ============================================================================

// 0x14b057c(x1 = BuildContext, x2 = argument_json String, x3 = isFromLocked)
.global gallery_hook_detail_jump
gallery_hook_detail_jump:
    LOAD_CFG x16
    ldr  x17, [x16, #CFG_FLAGS]
    tbz  x17, #BIT_ENABLED, 9f
    tbz  x17, #BIT_INFO_SHEET_ENABLED, 9f

    // Save Dart registers & call C++ JSON parser/toggler
    sub  sp, sp, #0x40
    stp  x15, x29, [sp, #0x00]
    stp  x30, x28, [sp, #0x10]
    stp  x1,  x2,  [sp, #0x20]
    str  x3,       [sp, #0x30]
    mov  x0, x2                   // tagged Dart String argument_json
    bl   gallery_on_detail_jump_dart_str
    mov  x9, x0                   // handled (0 or 1)
    ldp  x15, x29, [sp, #0x00]
    ldp  x30, x28, [sp, #0x10]
    ldp  x1,  x2,  [sp, #0x20]
    ldr  x3,       [sp, #0x30]
    add  sp, sp, #0x40
    cbz  x9, 9f

    // Handled! Set up the exact 0x14b057c async frame so 0x14b06cc returns Future.value(null),
    // AND trigger Obx(BottomMenuBar) rebuild via RxList.addAll([]) on menuManager._barMenuList!
    stp  x29, x30, [x15, #-0x10]!
    mov  x29, x15
    sub  x15, x15, #0x28
    stur x22, [x29, #-0x08]
    stur x1,  [x29, #-0x10]       // BuildContext
    stur x2,  [x29, #-0x18]
    stur x3,  [x29, #-0x20]
    LOAD_PP x0, 0x12fe8           // TypeArguments<Map?>
    CALL_DART 0x13a1cc4           // _AsyncCompleter init

    // Notify BottomMenuBar Obx: ctrl = 0xa7e6cc(BuildContext) -> mgr = [ctrl, #0x31b] -> rx = [mgr, #0x23]
    ldur x1, [x29, #-0x10]
    CALL_DART 0xa7e6cc
    cmp  w0, w22
    b.eq 2f
    mov  x17, #0x31b
    ldr  w1, [x0, x17]
    add  x1, x1, x28, lsl #32
    ldr  x16, [x27, #0x40]        // sentinel
    cmp  w1, w16
    b.eq 2f
    cmp  w1, w22
    b.eq 2f
    ldur w2, [x1, #0x23]          // _barMenuList RxList
    add  x2, x2, x28, lsl #32
    cmp  w2, w22
    b.eq 2f
    stur x2, [x29, #-0x28]
    // Allocate empty list & call RxList.addAll([]) via DispatchTable selector 0x1ab5e (fires refresh()!)
    LOAD_PP x1, 0x21448
    mov  x2, #0
    CALL_DART 0x6982c4
    mov  x2, x0                   // empty list
    ldur x1, [x29, #-0x28]        // RxList
    ldur x0, [x1, #-1]
    ubfx x0, x0, #0xc, #0x14
    mov  x17, #0xab5e
    movk x17, #1, lsl #16
    add  x30, x0, x17
    ldr  x30, [x21, x30, lsl #3]
    blr  x30
2:
    JMP_DART 0x14b06cc            // clean Future.value(null) return!

9:
    stp  x29, x30, [x15, #-0x10]!
    JMP_DART 0x14b0580

// ============================================================================
// DOUBLE CONSTANTS
// ============================================================================
.balign 8
.Lconst_light_bg:       .double 0.9725490196078431
.Lconst_dark_bg:        .double 0.14901960784313725
.Lconst_dark_bg_b:      .double 0.16862745098039217
.Lconst_border_light_a: .double 0.08
.Lconst_border_dark_a:  .double 0.16
.Lconst_fav_r:          .double 0.9803921568627451   // 0xFA / 255
.Lconst_fav_g:          .double 0.2196078431372549   // 0x38 / 255
.Lconst_fav_b:          .double 0.1803921568627451   // 0x2E / 255
.Lconst_text_dark_p:    .double 0.10980392156862745
.Lconst_text_dark_s:    .double 0.43137254901960786
.Lconst_text_light_p:   .double 0.9607843137254902
.Lconst_text_light_s:   .double 0.6823529411764706
.Lconst_accent_g:       .double 0.47843137254901963  // #007AFF green
.Lconst_handle_a:       .double 0.28
.Lconst_badge_a:        .double 0.12
.Lconst_36:             .double 36.0

#endif
