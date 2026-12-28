// SPDX-License-Identifier: AGPL-3.0-or-later
// Pure register-only leaf ARM64 gates implementing in-launcher pinned shortcut icon
// override (day + night PNGs, zero SQLite DB pollution, live Dark Mode hot-refresh)
// inside com.miui.home's libapp.so:
//
//   1. `shortcut_icon_sc_gate`    (UriIconMixin.setUriDrawableWithShortcutId @ `bl getShortcutIconDrawable`)
//   2. `shortcut_icon_bytes_gate` (UriIconMixin.setUriDrawableWithIcon       @ `bl getDrawableFromBytes`)
//   3. `shortcut_icon_uri_gate`   (UriIconMixin.setUriDrawableWithIconUri    @ `bl getDrawableFromUri`)
//      Preserves live Dart argument registers (`x1, x2, x3`) strictly in registers (NEVER
//      touching C `sp` or Dart `x15`, since Dart AOT parks `sp` at `saved_stack_limit_ - 4096`),
//      looks up `(model.packageName, model.shortcutId)` in `shortcut_icon_buf`, selects
//      `night_path` when Dark Mode icons are enabled & global `_nightModeEnable == true`
//      else `day_path`, publishes `(tpidr_el0, func_id, path)` for synchronous consumption
//      inside `frb_pde_ffi_dispatcher_primary`, sets `x30 = x17` (the real libapp.so return
//      PC with valid Dart AOT GC stack map), and tail-branches to the original target.
//   4. `shortcut_icon_persist_gate` (UriIconMixin._persistUriIconToDb @ `b.ne skip_return`)
//      Skips persisting our adapted icon bytes back into SQLite `favorites.icon`.
//   5. `shortcut_icon_refresh_gate` (IconPackageRefresher.refreshPackageIcons @ `bl _notifyIdUpdate`)
//      When Dark Mode toggles, reroutes matched shortcuts with a night icon from
//      `_notifyIdUpdate(ctrl, "icon")` to `UriIconMixin.setUriDrawableWithShortcutId(ctrl, model)`
//      (keeping `x30 = x17`, 100% GC-safe and register-only).
//
// Preserves x15, x17..x30 (except intentional `x30 = x17` for `bl` replacements), sp, and SIMD regs.
.text
.p2align 2

// FRB entry handoff gates (`bl <frb_wrapper>`):
//   x1..x3 = live Dart call arguments (preserved untouched across gate):
//            - getShortcutIconDrawable(user=x1, pkg=x2, id=x3)
//            - getDrawableFromBytes(bytes=x1)
//            - getDrawableFromUri(uri=x1)
//   x17    = return PC (`call_addr + 4`, placed into x30 before branching to target)
//   x22    = Dart NULL, x26 = Dart THR, x28 = Dart compressed heap base, x29 = Dart FP
// Register map inside `.Lhandoff_common` (zero sp/x15 touches, x1..x3 untouched):
//   w4     = bits[1:0] gate kind (0=sc, 1=bytes, 2=uri); bit[8] id_is_two_byte
//   x8     = next_entry ptr (after temporary OneByteString classId use)
//   x9     = current entry ptr in shortcut_icon_buf
//   x10    = model ptr
//   x11    = pkg_str, w12 = pkg_len
//   x13    = id_str,  w14 = id_len
//   x0, x5, x6, x7, x16 = scratch
.hidden shortcut_icon_sc_gate
.global shortcut_icon_sc_gate
.type shortcut_icon_sc_gate, %function
shortcut_icon_sc_gate:
    hint #38
    mov   w4, #0
    adrp  x9, shortcut_icon_sc_model_off
    add   x9, x9, :lo12:shortcut_icon_sc_model_off
    ldrsw x16, [x9]
    adrp  x9, shortcut_icon_sc_this_off
    add   x9, x9, :lo12:shortcut_icon_sc_this_off
    ldrsw x5, [x9]
    b     .Lhandoff_common
.size shortcut_icon_sc_gate, .-shortcut_icon_sc_gate

.p2align 2
.hidden shortcut_icon_bytes_gate
.global shortcut_icon_bytes_gate
.type shortcut_icon_bytes_gate, %function
shortcut_icon_bytes_gate:
    hint #38
    mov   w4, #1
    adrp  x9, shortcut_icon_bytes_model_off
    add   x9, x9, :lo12:shortcut_icon_bytes_model_off
    ldrsw x16, [x9]
    adrp  x9, shortcut_icon_bytes_this_off
    add   x9, x9, :lo12:shortcut_icon_bytes_this_off
    ldrsw x5, [x9]
    b     .Lhandoff_common
.size shortcut_icon_bytes_gate, .-shortcut_icon_bytes_gate

.p2align 2
.hidden shortcut_icon_uri_gate
.global shortcut_icon_uri_gate
.type shortcut_icon_uri_gate, %function
shortcut_icon_uri_gate:
    hint #38
    mov   w4, #2
    adrp  x9, shortcut_icon_uri_model_off
    add   x9, x9, :lo12:shortcut_icon_uri_model_off
    ldrsw x16, [x9]
    adrp  x9, shortcut_icon_uri_this_off
    add   x9, x9, :lo12:shortcut_icon_uri_this_off
    ldrsw x5, [x9]

.Lhandoff_common:
    // Record receiver (`this` = UriIconMixin controller) classId into 4-slot atomic allowlist
    // so `shortcut_icon_refresh_gate` strictly verifies `ctrl` classId before reading fields.
    // Fast path: 1 ldar + cmp + b.eq; preserves x1..x3, w4, x16 (model_off), x17.
    cbz   x5, .Lhandoff_cid_done
    ldr   x6, [x29, x5]
    cmp   w6, w22
    b.eq  .Lhandoff_cid_done
    and   x7, x6, #7
    cmp   x7, #1
    b.ne  .Lhandoff_cid_done
    ldur  x6, [x6, #-1]
    ubfx  w5, w6, #12, #20
    cbz   w5, .Lhandoff_cid_done
    adrp  x6, shortcut_icon_ctrl_cids
    add   x6, x6, :lo12:shortcut_icon_ctrl_cids
    mov   x7, #0
.Lhandoff_cid_loop:
    add   x8, x6, x7, lsl #2
    ldar  w0, [x8]
    cmp   w0, w5
    b.eq  .Lhandoff_cid_done
    cbnz  w0, .Lhandoff_cid_next
.Lhandoff_cid_cas:
    ldaxr w0, [x8]
    cmp   w0, w5
    b.eq  .Lhandoff_cid_done_clrex
    cbnz  w0, .Lhandoff_cid_next_clrex
    stlxr w9, w5, [x8]
    cbnz  w9, .Lhandoff_cid_cas
    b     .Lhandoff_cid_done
.Lhandoff_cid_done_clrex:
    clrex
    b     .Lhandoff_cid_done
.Lhandoff_cid_next_clrex:
    clrex
.Lhandoff_cid_next:
    add   x7, x7, #1
    cmp   x7, #4
    b.lt  .Lhandoff_cid_loop
.Lhandoff_cid_done:

    // Load model = *(x29 + model_off) where x16 = model_off.
    cbz  x16, .Lhandoff_clear
    ldr  x10, [x29, x16]               // x10 = ShortcutInfoModel
    cmp  w10, w22
    b.eq .Lhandoff_clear
    tbz  w10, #0, .Lhandoff_clear

    // Acquire active 4-slot ring buffer (bit 2 = enabled, bits [1:0] = slot 0..3).
    adrp x9, shortcut_icon_active_slot
    add  x9, x9, :lo12:shortcut_icon_active_slot
    ldar w0, [x9]
    tbz  w0, #2, .Lhandoff_clear
    and  w0, w0, #3
    adrp x9, shortcut_icon_buf
    add  x9, x9, :lo12:shortcut_icon_buf
    add  x9, x9, x0, lsl #17           // slot * 131072

    // Load pkg_str = decompress(*(model + pkg_off)) and validate OneByteString.
    adrp  x0, shortcut_icon_pkg_off
    add   x0, x0, :lo12:shortcut_icon_pkg_off
    ldrsw x16, [x0]
    cmp   x16, #7
    b.lt  .Lhandoff_clear
    ldr   w0, [x10, x16]
    add   x0, x0, x28, lsl #32
    cmp   w0, w22
    b.eq  .Lhandoff_clear
    tbz   w0, #0, .Lhandoff_clear
    ldur  w12, [x0, #7]                // Smi length
    tbnz  w12, #0, .Lhandoff_clear
    asr   w12, w12, #1
    cmp   w12, #1
    b.lt  .Lhandoff_clear
    cmp   w12, #255
    b.gt  .Lhandoff_clear
    mov   x11, x0                      // x11 = pkg_str
    ldur  x8, [x11, #-1]
    ubfx  x8, x8, #12, #20             // x8 = OneByteString classId

    // Load id_str = decompress(*(model + id_off)) and validate 1B/2B String.
    adrp  x0, shortcut_icon_id_off
    add   x0, x0, :lo12:shortcut_icon_id_off
    ldrsw x16, [x0]
    cmp   x16, #7
    b.lt  .Lhandoff_clear
    ldr   w0, [x10, x16]
    add   x0, x0, x28, lsl #32
    cmp   w0, w22
    b.eq  .Lhandoff_clear
    tbz   w0, #0, .Lhandoff_clear
    ldur  w14, [x0, #7]                // Smi length
    tbnz  w14, #0, .Lhandoff_clear
    asr   w14, w14, #1
    cmp   w14, #1
    b.lt  .Lhandoff_clear
    cmp   w14, #512
    b.gt  .Lhandoff_clear
    mov   x13, x0                      // x13 = id_str
    ldur  x0, [x13, #-1]
    ubfx  x0, x0, #12, #20
    cmp   x8, x0
    b.eq  .Lhandoff_scan
    orr   w4, w4, #0x100               // bit 8 = 1 => TwoByteString

.Lhandoff_scan:
    // Entry header (12 bytes):
    //   +0: u16 entry_size (0=end), +2: u16 pkg_len, +4: u16 id_len,
    //   +6: u16 id_off, +8: u16 day_off, +10: u16 night_off
    ldrh w0, [x9, #0]
    cbz  w0, .Lhandoff_clear
    add  x8, x9, x0                    // x8 = next entry

    ldrh w0, [x9, #2]                  // entry_pkg_len
    cmp  w0, w12
    b.ne .Lhandoff_next
    ldrh w0, [x9, #4]                  // entry_id_len
    cmp  w0, w14
    b.ne .Lhandoff_next

    // Compare packageName ASCII bytes (x6 = entry, x7 = Dart pkg_str, w5 = idx).
    add  x6, x9, #12
    add  x7, x11, #15
    mov  w5, #0
.Lhandoff_cmp_pkg:
    ldrb w0, [x6, x5]
    ldrb w16, [x7, x5]
    cmp  w0, w16
    b.ne .Lhandoff_next
    add  w5, w5, #1
    cmp  w5, w12
    b.lt .Lhandoff_cmp_pkg

    // Compare shortcutId code units (OneByteString or TwoByteString).
    ldrh w6, [x9, #6]                  // id_off
    add  x6, x9, x6
    add  x7, x13, #15
    mov  w5, #0
.Lhandoff_cmp_id:
    ldrh w0, [x6, x5, lsl #1]
    tbnz w4, #8, .Lhandoff_cmp_id_u16
    ldrb w16, [x7, x5]
    b    .Lhandoff_cmp_id_chk
.Lhandoff_cmp_id_u16:
    ldrh w16, [x7, x5, lsl #1]
.Lhandoff_cmp_id_chk:
    cmp  w0, w16
    b.ne .Lhandoff_next
    add  w5, w5, #1
    cmp  w5, w14
    b.lt .Lhandoff_cmp_id

    // Match! Pick night_path if night_off != 0 && night_icon_enabled != 0 && global _nightModeEnable == true.
    ldrh w5, [x9, #10]                 // night_off
    cbz  w5, .Lhandoff_use_day

    adrp x0, night_icon_enabled
    add  x0, x0, :lo12:night_icon_enabled
    ldar w0, [x0]
    cbz  w0, .Lhandoff_use_day

    adrp x0, shortcut_icon_thr_globals_off
    add  x0, x0, :lo12:shortcut_icon_thr_globals_off
    ldr  w16, [x0]
    cbz  w16, .Lhandoff_use_day
    ldr  x6, [x26, x16]                // THR->field_table_values
    cbz  x6, .Lhandoff_use_day
    adrp x0, shortcut_icon_night_global_off
    add  x0, x0, :lo12:shortcut_icon_night_global_off
    ldr  w16, [x0]
    cbz  w16, .Lhandoff_use_day
    ldr  x6, [x6, x16]                 // global _nightModeEnable Dart bool
    add  x16, x22, #0x20               // Dart true singleton
    cmp  w6, w16
    b.ne .Lhandoff_use_day

    add  x0, x9, x5                    // x0 = night relative filename
    b    .Lhandoff_publish

.Lhandoff_use_day:
    ldrh w5, [x9, #8]                  // day_off
    add  x0, x9, x5                    // x0 = day relative filename

.Lhandoff_publish:
    // Load func_id for this gate kind (w4 & 3) into w6 without touching x1..x3.
    and  w5, w4, #3
    cbz  w5, .Lhandoff_fid_sc
    cmp  w5, #1
    b.eq .Lhandoff_fid_bytes
    adrp x7, shortcut_icon_func_id_uri
    add  x7, x7, :lo12:shortcut_icon_func_id_uri
    ldr  w6, [x7]
    b    .Lhandoff_store_pending
.Lhandoff_fid_sc:
    adrp x7, shortcut_icon_func_id_sc
    add  x7, x7, :lo12:shortcut_icon_func_id_sc
    ldr  w6, [x7]
    b    .Lhandoff_store_pending
.Lhandoff_fid_bytes:
    adrp x7, shortcut_icon_func_id_bytes
    add  x7, x7, :lo12:shortcut_icon_func_id_bytes
    ldr  w6, [x7]

.Lhandoff_store_pending:
    // Publish into per-thread hashed slot in shortcut_icon_pending[8] (32 bytes/slot):
    //   +0: u64 tid, +8: i32 func_id, +16: const char* path
    // Hash above the 16 KiB Bionic TLS page offset so pthreads spread across all 8 slots.
    mrs  x5, tpidr_el0
    lsr  x8, x5, #14
    eor  x8, x8, x5, lsr #17
    eor  x8, x8, x5, lsr #20
    and  x8, x8, #7
    adrp x7, shortcut_icon_pending
    add  x7, x7, :lo12:shortcut_icon_pending
    add  x7, x7, x8, lsl #5
    add  x8, x7, #16
    stlr xzr, [x8]                     // clear path before updating metadata
    str  x5, [x7, #0]
    str  w6, [x7, #8]
    stlr x0, [x8]                      // publish path with release ordering
    b    .Lhandoff_call

.Lhandoff_next:
    mov  x9, x8
    b    .Lhandoff_scan

.Lhandoff_clear:
    // Clear any stale pending handoff belonging to this thread so an unadapted shortcut
    // can never inherit a prior path. Uses CAS so a colliding thread's fresh publish is safe.
    mrs  x5, tpidr_el0
    lsr  x8, x5, #14
    eor  x8, x8, x5, lsr #17
    eor  x8, x8, x5, lsr #20
    and  x8, x8, #7
    adrp x7, shortcut_icon_pending
    add  x7, x7, :lo12:shortcut_icon_pending
    add  x7, x7, x8, lsl #5
    add  x8, x7, #16
    ldar x0, [x8]
    cbz  x0, .Lhandoff_call
    ldr  x6, [x7, #0]
    cmp  x5, x6
    b.ne .Lhandoff_call
.Lhandoff_clear_cas:
    // ARMv8 B2.9.5: no explicit memory accesses between ldaxr and stlxr
    // (the tid check above already verified slot ownership before entering CAS).
    ldaxr x6, [x8]
    cmp   x6, x0
    b.ne  .Lhandoff_clear_clrex
    stlxr w16, xzr, [x8]
    cbnz  w16, .Lhandoff_clear_cas
    b     .Lhandoff_call
.Lhandoff_clear_clrex:
    clrex

.Lhandoff_call:
    and  w5, w4, #3
    cbz  w5, .Lhandoff_tgt_sc
    cmp  w5, #1
    b.eq .Lhandoff_tgt_bytes
    adrp x16, shortcut_icon_uri_target
    add  x16, x16, :lo12:shortcut_icon_uri_target
    ldr  x16, [x16]
    mov  x30, x17                      // genuine libapp.so return PC (GC-safe)
    br   x16
.Lhandoff_tgt_sc:
    adrp x16, shortcut_icon_sc_target
    add  x16, x16, :lo12:shortcut_icon_sc_target
    ldr  x16, [x16]
    mov  x30, x17
    br   x16
.Lhandoff_tgt_bytes:
    adrp x16, shortcut_icon_bytes_target
    add  x16, x16, :lo12:shortcut_icon_bytes_target
    ldr  x16, [x16]
    mov  x30, x17
    br   x16
.size shortcut_icon_uri_gate, .-shortcut_icon_uri_gate

// UriIconMixin._persistUriIconToDb (`b.ne skip_return`):
//   x0     = ShortcutInfoModel (preserved in x10 and restored on fallthrough)
//   w1     = compressed model.icon (compared against w22; restored to x22 on fallthrough)
//   x2..x3 = potentially live Dart registers (preserved untouched across gate)
//   x17    = fallthrough PC (proceeds to persist icon bytes to SQLite)
//   x22    = Dart NULL, x28 = Dart compressed heap base
.p2align 2
.hidden shortcut_icon_persist_gate
.global shortcut_icon_persist_gate
.type shortcut_icon_persist_gate, %function
shortcut_icon_persist_gate:
    hint #38

    // Preserve stock `if (model.icon != null) return;`.
    cmp  w1, w22
    b.ne .Lpersist_skip

    // Preserve original x0 (model) across all paths to .Lpersist_fallthrough; x1 is guaranteed == x22.
    mov  x10, x0

    // Check active 4-slot shortcut table (bit 2 = enabled, bits [1:0] = slot 0..3).
    adrp x9, shortcut_icon_active_slot
    add  x9, x9, :lo12:shortcut_icon_active_slot
    ldar w1, [x9]
    tbz  w1, #2, .Lpersist_fallthrough
    and  w1, w1, #3
    adrp x9, shortcut_icon_buf
    add  x9, x9, :lo12:shortcut_icon_buf
    add  x9, x9, x1, lsl #17

    // Validate model in x10.
    cmp  w10, w22
    b.eq .Lpersist_fallthrough
    tbz  w10, #0, .Lpersist_fallthrough

    // Load pkg_str.
    adrp  x0, shortcut_icon_pkg_off
    add   x0, x0, :lo12:shortcut_icon_pkg_off
    ldrsw x16, [x0]
    cmp   x16, #7
    b.lt  .Lpersist_fallthrough
    ldr   w0, [x10, x16]
    add   x0, x0, x28, lsl #32
    cmp   w0, w22
    b.eq  .Lpersist_fallthrough
    tbz   w0, #0, .Lpersist_fallthrough
    ldur  w12, [x0, #7]
    tbnz  w12, #0, .Lpersist_fallthrough
    asr   w12, w12, #1
    cmp   w12, #1
    b.lt  .Lpersist_fallthrough
    cmp   w12, #255
    b.gt  .Lpersist_fallthrough
    mov   x11, x0
    ldur  x8, [x11, #-1]
    ubfx  x8, x8, #12, #20

    // Load id_str.
    adrp  x0, shortcut_icon_id_off
    add   x0, x0, :lo12:shortcut_icon_id_off
    ldrsw x16, [x0]
    cmp   x16, #7
    b.lt  .Lpersist_fallthrough
    ldr   w0, [x10, x16]
    add   x0, x0, x28, lsl #32
    cmp   w0, w22
    b.eq  .Lpersist_fallthrough
    tbz   w0, #0, .Lpersist_fallthrough
    ldur  w14, [x0, #7]
    tbnz  w14, #0, .Lpersist_fallthrough
    asr   w14, w14, #1
    cmp   w14, #1
    b.lt  .Lpersist_fallthrough
    cmp   w14, #512
    b.gt  .Lpersist_fallthrough
    mov   x13, x0
    ldur  x0, [x13, #-1]
    ubfx  x0, x0, #12, #20
    cmp   x8, x0
    cset  w4, ne

.Lpersist_scan:
    ldrh w0, [x9, #0]
    cbz  w0, .Lpersist_fallthrough
    add  x8, x9, x0                    // x8 = next entry (x2..x3 untouched)

    ldrh w0, [x9, #2]                  // entry_pkg_len
    cmp  w0, w12
    b.ne .Lpersist_next
    ldrh w0, [x9, #4]                  // entry_id_len
    cmp  w0, w14
    b.ne .Lpersist_next

    add  x6, x9, #12
    add  x7, x11, #15
    mov  w5, #0
.Lpersist_cmp_pkg:
    ldrb w0, [x6, x5]
    ldrb w16, [x7, x5]
    cmp  w0, w16
    b.ne .Lpersist_next
    add  w5, w5, #1
    cmp  w5, w12
    b.lt .Lpersist_cmp_pkg

    ldrh w6, [x9, #6]
    add  x6, x9, x6
    add  x7, x13, #15
    mov  w5, #0
.Lpersist_cmp_id:
    ldrh w0, [x6, x5, lsl #1]
    cbnz w4, .Lpersist_cmp_id_u16
    ldrb w16, [x7, x5]
    b    .Lpersist_cmp_id_chk
.Lpersist_cmp_id_u16:
    ldrh w16, [x7, x5, lsl #1]
.Lpersist_cmp_id_chk:
    cmp  w0, w16
    b.ne .Lpersist_next
    add  w5, w5, #1
    cmp  w5, w14
    b.lt .Lpersist_cmp_id

    // Adapted shortcut matched -> skip DB write so favorites.icon is never polluted.
    b    .Lpersist_skip

.Lpersist_next:
    mov  x9, x8
    b    .Lpersist_scan

.Lpersist_skip:
    adrp  x16, shortcut_icon_persist_skip_delta
    add   x16, x16, :lo12:shortcut_icon_persist_skip_delta
    ldrsw x16, [x16]
    add   x16, x17, x16
    br    x16

.Lpersist_fallthrough:
    mov  x0, x10
    mov  x1, x22
    br   x17
.size shortcut_icon_persist_gate, .-shortcut_icon_persist_gate

// IconPackageRefresher.refreshPackageIcons (`bl _notifyIdUpdate`):
//   x1  = ShortcutIconGetxController (preserved untouched across gate)
//   x2  = "icon" (preserved untouched on stock path)
//   x17 = return PC (`call_addr + 4`, placed into x30 before tail-branch)
//   x22 = Dart NULL, x27 = Dart PP, x28 = Dart compressed heap base
// Register map (zero sp/x15 touches, x1 & x2 untouched until matched tail-call):
//   x8  = model (ShortcutInfoModel)
//   x9  = current entry ptr, x10 = next entry ptr
//   x11 = pkg_str, w12 = pkg_len
//   x13 = id_str,  w14 = id_len
//   w4  = id_is_two_byte
//   x0, x3, x5, x6, x7, x16 = scratch
.p2align 2
.hidden shortcut_icon_refresh_gate
.global shortcut_icon_refresh_gate
.type shortcut_icon_refresh_gate, %function
shortcut_icon_refresh_gate:
    hint #38

    // Only reroute when both shortcut icons and Dark Mode static icons are enabled.
    adrp x9, night_icon_enabled
    add  x9, x9, :lo12:night_icon_enabled
    ldar w0, [x9]
    cbz  w0, .Lrefresh_stock

    adrp x9, shortcut_icon_active_slot
    add  x9, x9, :lo12:shortcut_icon_active_slot
    ldar w0, [x9]
    tbz  w0, #2, .Lrefresh_stock
    and  w0, w0, #3
    adrp x9, shortcut_icon_buf
    add  x9, x9, :lo12:shortcut_icon_buf
    add  x9, x9, x0, lsl #17

    adrp x0, shortcut_icon_set_sc_fn
    add  x0, x0, :lo12:shortcut_icon_set_sc_fn
    ldar x0, [x0]
    cbz  x0, .Lrefresh_stock

    // Validate ctrl in x1 (Dart 64-bit HeapObject: old-space 0x...1 or new-space 0x...9 => (x1 & 7) == 1)
    // and strictly verify ctrl's classId is in `shortcut_icon_ctrl_cids` (populated by UriIconMixin
    // entry gates) BEFORE reading [x1 + ctrl_model_off] so non-shortcut controllers never read OOB.
    cmp  w1, w22
    b.eq .Lrefresh_stock
    and  x3, x1, #7
    cmp  x3, #1
    b.ne .Lrefresh_stock
    ldur x0, [x1, #-1]
    ubfx w3, w0, #12, #20              // w3 = ctrl classId
    cbz  w3, .Lrefresh_stock
    adrp x5, shortcut_icon_ctrl_cids
    add  x5, x5, :lo12:shortcut_icon_ctrl_cids
    mov  x7, #0
.Lrefresh_chk_cid:
    add  x8, x5, x7, lsl #2
    ldar w16, [x8]
    cbz  w16, .Lrefresh_stock
    cmp  w16, w3
    b.eq .Lrefresh_cid_ok
    add  x7, x7, #1
    cmp  x7, #4
    b.lt .Lrefresh_chk_cid
    b    .Lrefresh_stock
.Lrefresh_cid_ok:
    adrp  x5, shortcut_icon_ctrl_model_off
    add   x5, x5, :lo12:shortcut_icon_ctrl_model_off
    ldrsw x16, [x5]
    cmp   x16, #7
    b.lt  .Lrefresh_stock
    ubfx  x3, x0, #8, #4               // Dart SizeTag (0 => >= 256 bytes, else tag * 16 bytes)
    cbz   x3, .Lrefresh_ctrl_size_ok
    lsl   x3, x3, #4
    add   x5, x16, #5                  // tagged +1 ptr + 4-byte compressed field
    cmp   x3, x5
    b.lt  .Lrefresh_stock
.Lrefresh_ctrl_size_ok:
    ldr   w0, [x1, x16]
    // Guard against unboxed/non-pointer data before decompressing and dereferencing header:
    // Dart HeapObjects have (ptr & 7) == 1 (0x...1 old, 0x...9 new) and live above low page.
    cmp   w0, #0x1000
    b.lo  .Lrefresh_stock
    add   x8, x0, x28, lsl #32         // x8 = model
    cmp   w8, w22
    b.eq  .Lrefresh_stock
    and   x3, x8, #7
    cmp   x3, #1
    b.ne  .Lrefresh_stock

    // Verify model classId == ShortcutInfoModel cid.
    ldur  x0, [x8, #-1]
    ubfx  x0, x0, #12, #20
    adrp  x3, shortcut_icon_model_cid
    add   x3, x3, :lo12:shortcut_icon_model_cid
    ldr   w3, [x3]
    cbz   w3, .Lrefresh_stock
    cmp   w0, w3
    b.ne  .Lrefresh_stock

    // Verify model.componentName is initialized (not null and not Dart late sentinel) because
    // setUriDrawableWithShortcutId dereferences componentName.user without a null check.
    adrp  x0, shortcut_icon_comp_off
    add   x0, x0, :lo12:shortcut_icon_comp_off
    ldrsw x16, [x0]
    cmp   x16, #7
    b.lt  .Lrefresh_stock
    ldr   w0, [x8, x16]
    add   x0, x0, x28, lsl #32
    cmp   w0, w22
    b.eq  .Lrefresh_stock
    and   x3, x0, #7
    cmp   x3, #1
    b.ne  .Lrefresh_stock
    adrp  x3, shortcut_icon_late_sentinel_off
    add   x3, x3, :lo12:shortcut_icon_late_sentinel_off
    ldr   w3, [x3]
    cbz   w3, .Lrefresh_stock
    ldr   x16, [x27, x3]
    cmp   w0, w16
    b.eq  .Lrefresh_stock

    // Load pkg_str.
    adrp  x0, shortcut_icon_pkg_off
    add   x0, x0, :lo12:shortcut_icon_pkg_off
    ldrsw x16, [x0]
    cmp   x16, #7
    b.lt  .Lrefresh_stock
    ldr   w0, [x8, x16]
    add   x0, x0, x28, lsl #32
    cmp   w0, w22
    b.eq  .Lrefresh_stock
    tbz   w0, #0, .Lrefresh_stock
    ldur  w12, [x0, #7]
    tbnz  w12, #0, .Lrefresh_stock
    asr   w12, w12, #1
    cmp   w12, #1
    b.lt  .Lrefresh_stock
    cmp   w12, #255
    b.gt  .Lrefresh_stock
    mov   x11, x0
    ldur  x3, [x11, #-1]
    ubfx  x3, x3, #12, #20             // x3 = OneByteString classId

    // Load id_str.
    adrp  x0, shortcut_icon_id_off
    add   x0, x0, :lo12:shortcut_icon_id_off
    ldrsw x16, [x0]
    cmp   x16, #7
    b.lt  .Lrefresh_stock
    ldr   w0, [x8, x16]
    add   x0, x0, x28, lsl #32
    cmp   w0, w22
    b.eq  .Lrefresh_stock
    tbz   w0, #0, .Lrefresh_stock
    ldur  w14, [x0, #7]
    tbnz  w14, #0, .Lrefresh_stock
    asr   w14, w14, #1
    cmp   w14, #1
    b.lt  .Lrefresh_stock
    cmp   w14, #512
    b.gt  .Lrefresh_stock
    mov   x13, x0
    ldur  x0, [x13, #-1]
    ubfx  x0, x0, #12, #20
    cmp   x3, x0
    cset  w4, ne                       // w4 = 1 if TwoByteString, 0 if OneByteString

.Lrefresh_scan:
    ldrh w0, [x9, #0]
    cbz  w0, .Lrefresh_stock
    add  x10, x9, x0                   // x10 = next entry

    // Only shortcuts with a night variant change between Light and Dark mode.
    ldrh w3, [x9, #10]                 // night_off
    cbz  w3, .Lrefresh_next

    ldrh w0, [x9, #2]
    cmp  w0, w12
    b.ne .Lrefresh_next
    ldrh w0, [x9, #4]
    cmp  w0, w14
    b.ne .Lrefresh_next

    add  x6, x9, #12
    add  x7, x11, #15
    mov  w5, #0
.Lrefresh_cmp_pkg:
    ldrb w0, [x6, x5]
    ldrb w16, [x7, x5]
    cmp  w0, w16
    b.ne .Lrefresh_next
    add  w5, w5, #1
    cmp  w5, w12
    b.lt .Lrefresh_cmp_pkg

    ldrh w6, [x9, #6]
    add  x6, x9, x6
    add  x7, x13, #15
    mov  w5, #0
.Lrefresh_cmp_id:
    ldrh w0, [x6, x5, lsl #1]
    cbnz w4, .Lrefresh_cmp_id_u16
    ldrb w16, [x7, x5]
    b    .Lrefresh_cmp_id_chk
.Lrefresh_cmp_id_u16:
    ldrh w16, [x7, x5, lsl #1]
.Lrefresh_cmp_id_chk:
    cmp  w0, w16
    b.ne .Lrefresh_next
    add  w5, w5, #1
    cmp  w5, w14
    b.lt .Lrefresh_cmp_id

    // Matched shortcut with night icon -> tail-call setUriDrawableWithShortcutId(ctrl=x1, model=x8)!
    adrp x9, shortcut_icon_refresh_hit
    add  x9, x9, :lo12:shortcut_icon_refresh_hit
    mov  w16, #1
    stlr w16, [x9]

    mov  x2, x8                        // x2 = model (x1 is still ctrl)
    adrp x16, shortcut_icon_set_sc_fn
    add  x16, x16, :lo12:shortcut_icon_set_sc_fn
    ldar x16, [x16]
    mov  x30, x17
    br   x16

.Lrefresh_next:
    mov  x9, x10
    b    .Lrefresh_scan

.Lrefresh_stock:
    // x1 (ctrl) and x2 ("icon") are still untouched!
    adrp x16, shortcut_icon_notify_fn
    add  x16, x16, :lo12:shortcut_icon_notify_fn
    ldar x16, [x16]
    mov  x30, x17
    br   x16
.size shortcut_icon_refresh_gate, .-shortcut_icon_refresh_gate
.section .note.GNU-stack,"",%progbits
