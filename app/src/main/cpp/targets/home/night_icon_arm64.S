// SPDX-License-Identifier: AGPL-3.0-or-later
// Pure leaf ARM64 gates enabling Dark Mode static icons (`nightmode/res/...`) and
// live Dark Mode hot-refresh inside com.miui.home without restarting the launcher:
//
//   1. `night_icon_prefix_gate` replaces `tbnz w2, #4, empty_prefix` in
//      `ThemeResources._getIconBitmapLocal`. When enabled and global
//      `ThemeResourcesSystem._nightModeEnable` is Dart true, the top overlay node
//      (`this._wrapped != null`, i.e. `/data/system/theme/icons`) uses `"nightmode/"`,
//      while fallback nodes (`this._wrapped == null`, `/product/media/theme/default/icons`)
//      retain stock daytime behavior for unadapted icons.
//   2. `night_icon_apply_epilogue_gate` replaces `mov x0, x22` at the changed-path
//      epilogue of `ThemeResourcesSystem.applyNightMode`. Pops `applyNightMode`'s
//      Dart frame cleanly and tail-calls `IconPackageRefresher.refreshPackageIcons("")`
//      so every Dart stack frame retains valid AOT GC stack maps.
//   3. `night_refresh_collect_gate` and `night_refresh_v1_gate` recognize the empty
//      packageName sentinel `""` (never a valid Android package) to collect all
//      package-bearing workspace/drawer items and evict all V1 icon cache keys.
//
// Preserves x15, x17..x30, sp, and all SIMD registers across leaf exits.
.text
.p2align 2

// ThemeResources._getIconBitmapLocal (`tbnz w2, #4, empty_prefix`):
//   x0  = this (ThemeResources, dead after gate)
//   w2  = this._nightModeEnable Dart bool (bit 4 == 0 => true => fall through to "nightmode/")
//   x17 = fallthrough address (`gate_addr + 4`, loads "nightmode/")
//   x22 = Dart NULL, x26 = Dart THR, x28 = Dart compressed heap base
.hidden night_icon_prefix_gate
.global night_icon_prefix_gate
.type night_icon_prefix_gate, %function
night_icon_prefix_gate:
    hint #38

    // Honor stock per-node `_nightModeEnable == true` unconditionally.
    tbz  w2, #4, .Lprefix_night

    // Check HyperChanger Dark Mode static icon flag.
    adrp x9, night_icon_enabled
    add  x9, x9, :lo12:night_icon_enabled
    ldar w16, [x9]
    cbz  w16, .Lprefix_day

    // Apply only to top theme overlay node (`this._wrapped != null`).
    cmp  w0, w22
    b.eq .Lprefix_day
    tbz  w0, #0, .Lprefix_day
    adrp x9, night_icon_wrapped_off
    add  x9, x9, :lo12:night_icon_wrapped_off
    ldrsw x16, [x9]
    cmp  x16, #7
    b.lt .Lprefix_day
    ldr  w2, [x0, x16]                 // compressed this._wrapped
    cmp  w2, w22
    b.eq .Lprefix_day

    // Check global ThemeResourcesSystem._nightModeEnable (Dart true => bit 4 == 0).
    adrp x9, night_icon_thr_globals_off
    add  x9, x9, :lo12:night_icon_thr_globals_off
    ldr  w16, [x9]
    cbz  w16, .Lprefix_day
    ldr  x2, [x26, x16]                // THR->field_table_values
    cbz  x2, .Lprefix_day
    adrp x9, night_icon_global_off
    add  x9, x9, :lo12:night_icon_global_off
    ldr  w16, [x9]
    cbz  w16, .Lprefix_day
    ldr  x2, [x2, x16]                 // global _nightModeEnable Dart bool
    add  x16, x22, #0x20               // Dart true singleton
    cmp  w2, w16
    b.ne .Lprefix_day

    adrp x9, night_icon_hit
    add  x9, x9, :lo12:night_icon_hit
    mov  w16, #1
    stlr w16, [x9]

.Lprefix_night:
    br   x17

.Lprefix_day:
    adrp  x16, night_icon_prefix_day_delta
    add   x16, x16, :lo12:night_icon_prefix_day_delta
    ldrsw x16, [x16]
    add   x16, x17, x16
    br    x16
.size night_icon_prefix_gate, .-night_icon_prefix_gate

// ThemeResourcesSystem.applyNightMode (`mov x0, x22`):
//   x17 = fallthrough (`mov x15, x29; ldp x29, x30, [x15], #0x10; ret`)
//   x22 = Dart NULL, x27 = Dart PP, x29 = Dart FP
.p2align 2
.hidden night_icon_apply_epilogue_gate
.global night_icon_apply_epilogue_gate
.type night_icon_apply_epilogue_gate, %function
night_icon_apply_epilogue_gate:
    hint #38

    adrp x9, night_icon_enabled
    add  x9, x9, :lo12:night_icon_enabled
    ldar w16, [x9]
    cbz  w16, .Lapply_stock

    adrp x9, night_icon_refresh_fn
    add  x9, x9, :lo12:night_icon_refresh_fn
    ldar x16, [x9]
    cbz  x16, .Lapply_stock

    // Load empty Dart string "" from PP and verify it is a valid zero-length String.
    adrp x9, night_icon_empty_pool_off
    add  x9, x9, :lo12:night_icon_empty_pool_off
    ldr  w9, [x9]
    cbz  w9, .Lapply_stock
    ldr  x1, [x27, x9]
    cmp  w1, w22
    b.eq .Lapply_stock
    tbz  w1, #0, .Lapply_stock
    ldur w9, [x1, #7]                  // Smi length must be 0
    cbnz w9, .Lapply_stock

    adrp x9, night_icon_hit
    add  x9, x9, :lo12:night_icon_hit
    mov  w2, #2
    stlr w2, [x9]

    // Pop applyNightMode's Dart frame and tail-call IconPackageRefresher.refreshPackageIcons("").
    mov  x15, x29
    ldp  x29, x30, [x15], #0x10
    br   x16

.Lapply_stock:
    mov  x0, x22
    br   x17
.size night_icon_apply_epilogue_gate, .-night_icon_apply_epilogue_gate

// IconPackageRefresher.refreshPackageIcons.collect (`ldur x4, [x0, #-0x1]`):
//   x0  = itemPkg (Dart String or NULL)
//   x3  = targetPkg (Dart String)
//   x17 = fallthrough (`ubfx x4, x4, #12, #20`)
.p2align 2
.hidden night_refresh_collect_gate
.global night_refresh_collect_gate
.type night_refresh_collect_gate, %function
night_refresh_collect_gate:
    hint #38

    adrp x16, night_icon_enabled
    add  x16, x16, :lo12:night_icon_enabled
    ldar w16, [x16]
    cbz  w16, .Lcollect_stock

    // Trigger wildcard match ONLY for empty-string sentinel `targetPkg == ""`.
    cmp  w3, w22
    b.eq .Lcollect_stock
    tbz  w3, #0, .Lcollect_stock
    ldur w16, [x3, #7]
    cbnz w16, .Lcollect_stock

    // Skip non-package items (null itemPkg), match every item with a packageName.
    cmp  w0, w22
    b.eq .Lcollect_skip
    adrp  x16, night_icon_collect_match_delta
    add   x16, x16, :lo12:night_icon_collect_match_delta
    ldrsw x16, [x16]
    add   x16, x17, x16
    br    x16

.Lcollect_skip:
    adrp  x16, night_icon_collect_skip_delta
    add   x16, x16, :lo12:night_icon_collect_skip_delta
    ldrsw x16, [x16]
    add   x16, x17, x16
    br    x16

.Lcollect_stock:
    ldur x4, [x0, #-0x1]
    br   x17
.size night_refresh_collect_gate, .-night_refresh_collect_gate

// IconPackageRefresher._clearPackageIconCacheV1 (`tbnz w0, #4, skip`):
//   w0  = key.startsWith("${pkg}_") Dart bool (bit 4 == 0 => true => fall through to evict)
//   x17 = fallthrough (evict entry)
//   x29 = Dart FP (`[x29 + v1_pkg_off]` = pkg parameter)
.p2align 2
.hidden night_refresh_v1_gate
.global night_refresh_v1_gate
.type night_refresh_v1_gate, %function
night_refresh_v1_gate:
    hint #38

    tbz  w0, #4, .Lv1_evict

    adrp x16, night_icon_enabled
    add  x16, x16, :lo12:night_icon_enabled
    ldar w16, [x16]
    cbz  w16, .Lv1_skip

    adrp  x16, night_icon_v1_pkg_off
    add   x16, x16, :lo12:night_icon_v1_pkg_off
    ldrsw x16, [x16]
    cbz   x16, .Lv1_skip
    ldr   x16, [x29, x16]
    cmp   w16, w22
    b.eq  .Lv1_skip
    tbz   w16, #0, .Lv1_skip
    ldur  w16, [x16, #7]               // Smi length == 0 iff pkg == ""
    cbz   w16, .Lv1_evict

.Lv1_skip:
    adrp  x16, night_icon_v1_skip_delta
    add   x16, x16, :lo12:night_icon_v1_skip_delta
    ldrsw x16, [x16]
    add   x16, x17, x16
    br    x16

.Lv1_evict:
    br   x17
.size night_refresh_v1_gate, .-night_refresh_v1_gate
.section .note.GNU-stack,"",%progbits
