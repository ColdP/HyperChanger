// SPDX-License-Identifier: AGPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <optional>
#include <span>
#include <vector>

namespace night_icon {

struct GateSites {
    // 1. ThemeResources._getIconBitmapLocal: `tbnz w2, #4, empty_prefix`
    uintptr_t prefix_gate_addr = 0;
    uint32_t prefix_orig_insn = 0;
    int32_t prefix_day_delta = 0;
    int32_t wrapped_off = 0;
    uint32_t empty_str_pool_off = 0;

    // 2. ThemeResourcesSystem.applyNightMode: global `_nightModeEnable` + final epilogue
    uint32_t thr_globals_off = 0;
    uint32_t night_global_off = 0;
    uintptr_t apply_epilogue_addr = 0;
    uint32_t apply_epilogue_orig_insn = 0;

    // 3. Optional live Dark Mode hot-refresh sites (all 3 must resolve together to activate):
    //    - IconPackageRefresher.refreshPackageIcons entry
    //    - IconPackageRefresher.refreshPackageIcons.collect (`ldur x4, [x0, #-0x1]`)
    //    - IconPackageRefresher._clearPackageIconCacheV1 (`tbnz w0, #4, skip`)
    uintptr_t refresh_fn_addr = 0;

    uintptr_t collect_gate_addr = 0;
    uint32_t collect_orig_insn = 0;
    int32_t collect_match_delta = 0;
    int32_t collect_skip_delta = 0;

    uintptr_t v1_gate_addr = 0;
    uint32_t v1_orig_insn = 0;
    int32_t v1_pkg_off = 0;
    int32_t v1_skip_delta = 0;

    bool has_live_refresh() const {
        return apply_epilogue_addr != 0 &&
               refresh_fn_addr != 0 &&
               collect_gate_addr != 0 &&
               v1_gate_addr != 0 &&
               empty_str_pool_off != 0;
    }
};

inline int32_t sign_extend(uint32_t value, unsigned bits) {
    const uint32_t shift = 32U - bits;
    return static_cast<int32_t>(value << shift) >> shift;
}

inline std::optional<size_t> branch_target_word(std::span<const uint32_t> code, size_t idx, uint32_t opcode) {
    if (idx >= code.size()) return {};
    const uint32_t w = code[idx];
    if ((w >> 26) != opcode) return {};
    const int64_t target = static_cast<int64_t>(idx) + sign_extend(w & 0x03ffffffU, 26);
    if (target < 0 || static_cast<size_t>(target) >= code.size()) return {};
    return static_cast<size_t>(target);
}

// Decodes either `ldr x<rd>, [x27, #imm12*8]` (1 word) or
// `add x<rd>, x27, #hi, lsl #12; ldr x<rd>, [x<rd>, #lo*8]` (2 words).
inline bool decode_pp_load(
    std::span<const uint32_t> code,
    size_t idx,
    uint32_t rd,
    uint32_t &out_off,
    size_t &out_next) {
    if (idx < code.size() && (code[idx] & 0xffc003ffU) == (0xf9400360U | rd)) {
        out_off = ((code[idx] >> 10) & 0xfffU) * 8U;
        out_next = idx + 1;
        return true;
    }
    if (idx + 1 < code.size() &&
        (code[idx] & 0xffc003ffU) == (0x91400360U | rd) &&
        (code[idx + 1] & 0xffc003ffU) == (0xf9400000U | (rd << 5) | rd)) {
        const uint32_t hi = ((code[idx] >> 10) & 0xfffU) << 12;
        const uint32_t lo = ((code[idx + 1] >> 10) & 0xfffU) * 8U;
        out_off = hi + lo;
        out_next = idx + 2;
        return true;
    }
    return false;
}

inline std::optional<size_t> find_dart_prologue(std::span<const uint32_t> code, size_t from, size_t max_back) {
    const size_t lim = from < max_back ? from : max_back;
    for (size_t back = 2; back <= lim; ++back) {
        if (code[from - back] == 0xa9bf79fdU && code[from - back + 1] == 0xaa0f03fdU) {
            return from - back;
        }
    }
    return {};
}

// Locates `ThemeResources._getIconBitmapLocal` nightmode prefix branch and its caller
// `ThemeResources.getIconBitmap` to extract `wrapped_off` and `empty_str_pool_off`.
inline bool find_prefix_site(
    std::span<const uint32_t> code,
    uintptr_t base,
    GateSites &out) {
    size_t matches = 0;
    GateSites cand{};
    for (size_t p = 8; p + 12 < code.size(); ++p) {
        // ldur w2, [x0, #night_off]; add x2, x2, x28, lsl #32; tbnz w2, #4, empty_prefix
        if ((code[p - 2] & 0xffe00fffU) != 0xb8400002U) continue;
        if (code[p - 1] != 0x8b1c8042U) continue;
        const uint32_t w_tbnz = code[p];
        if ((w_tbnz & 0xfff8001fU) != 0x37200002U) continue; // tbnz w2, #4, +imm14
        const int32_t rel_words = sign_extend((w_tbnz >> 5) & 0x3fffU, 14);
        if (rel_words < 3 || rel_words > 6) continue;

        uint32_t night_pool_off = 0;
        size_t after_night = 0;
        if (!decode_pp_load(code, p + 1, 2, night_pool_off, after_night)) continue;
        if (after_night >= code.size() || (code[after_night] >> 26) != 0x05U) continue; // b join
        const auto join = branch_target_word(code, after_night, 0x05U);
        if (!join || *join <= p + static_cast<size_t>(rel_words)) continue;

        const size_t empty_idx = p + static_cast<size_t>(rel_words);
        uint32_t empty_pool_off = 0;
        size_t after_empty = 0;
        if (!decode_pp_load(code, empty_idx, 2, empty_pool_off, after_empty)) continue;
        if (after_empty != *join || empty_pool_off == 0) continue;
        if (after_empty + 3 >= code.size()) continue;

        // stur x2, [x29, #prefix_slot]; bl getSmallestScreenWidthDp; cmp x0, #0x2d0; b.lt ...
        if ((code[after_empty] & 0xffe00fffU) != 0xf80003a2U) continue;
        if (!branch_target_word(code, after_empty + 1, 0x25U)) continue;
        if (code[after_empty + 2] != 0xf10b401fU) continue; // cmp x0, #720
        if ((code[after_empty + 3] & 0xff00001fU) != 0x5400000bU) continue; // b.lt

        // Find `ThemeResources.getIconBitmap` calling `_getIconBitmapLocal` nearby,
        // and extract `this._wrapped` compressed field offset. Note that async Dart
        // functions can have an inner suspend/resume prologue between the outer entry
        // and `p`, so inspect every prologue within 160 words back.
        const auto scan_caller = [&](size_t begin, size_t end, size_t callee_entry, int32_t &out_wrapped) -> bool {
            for (size_t i = begin; i + 20 < end; ++i) {
                const auto tgt = branch_target_word(code, i, 0x25U);
                if (!tgt || *tgt != callee_entry) continue;
                for (size_t k = i + 4; k + 7 < i + 24 && k + 7 < end; ++k) {
                    // ldur x0, [x29, #this_off]; ldur w1, [x0, #flag_off]; add x1, x1, x28, lsl #32;
                    // tbnz w1, #4, ...; ldur w1, [x0, #wrapped_off]; add x1, x1, x28, lsl #32;
                    // cmp w1, w22; b.eq ...
                    if ((code[k] & 0xffe00fffU) != 0xf84003a0U) continue;
                    if ((code[k + 1] & 0xffe00fffU) != 0xb8400001U) continue;
                    if (code[k + 2] != 0x8b1c8021U) continue;
                    if ((code[k + 3] & 0xfff8001fU) != 0x37200001U) continue;
                    if ((code[k + 4] & 0xffe00fffU) != 0xb8400001U) continue;
                    if (code[k + 5] != 0x8b1c8021U) continue;
                    if (code[k + 6] != 0x6b16003fU) continue;
                    if ((code[k + 7] & 0xff00001fU) != 0x54000000U) continue;
                    const int32_t woff = sign_extend((code[k + 4] >> 12) & 0x1ffU, 9);
                    if (woff >= 7 && woff <= 256) {
                        out_wrapped = woff;
                        return true;
                    }
                }
            }
            return false;
        };

        int32_t wrapped_off = 0;
        bool found_wrapped = false;
        const size_t max_back = p < 160 ? p : 160;
        for (size_t back = 2; back <= max_back && !found_wrapped; ++back) {
            if (code[p - back] != 0xa9bf79fdU || code[p - back + 1] != 0xaa0f03fdU) continue;
            const size_t entry = p - back;
            const size_t w_begin = entry > 256 ? entry - 256 : 0;
            const size_t w_end = (entry + 256 < code.size()) ? (entry + 256) : code.size();
            found_wrapped = scan_caller(w_begin, w_end, entry, wrapped_off) ||
                            scan_caller(0, code.size(), entry, wrapped_off);
        }
        if (!found_wrapped) continue;

        cand.prefix_gate_addr = base + p * sizeof(uint32_t);
        cand.prefix_orig_insn = w_tbnz;
        cand.prefix_day_delta = (rel_words - 1) * 4;
        cand.wrapped_off = wrapped_off;
        cand.empty_str_pool_off = empty_pool_off;
        ++matches;
    }
    if (matches != 1) return false;
    out.prefix_gate_addr = cand.prefix_gate_addr;
    out.prefix_orig_insn = cand.prefix_orig_insn;
    out.prefix_day_delta = cand.prefix_day_delta;
    out.wrapped_off = cand.wrapped_off;
    out.empty_str_pool_off = cand.empty_str_pool_off;
    return true;
}

// Locates `ThemeResourcesSystem.applyNightMode` to extract `thr_globals_off`,
// `night_global_off`, and the changed-path epilogue (`mov x0, x22; mov x15, x29; ldp; ret`).
inline bool find_apply_site(
    std::span<const uint32_t> code,
    uintptr_t base,
    GateSites &out) {
    size_t matches = 0;
    uint32_t best_thr_off = 0;
    uint32_t best_night_off = 0;
    uintptr_t best_epi_addr = 0;
    uint32_t best_epi_insn = 0;

    for (size_t f = 0; f + 48 < code.size(); ++f) {
        if (code[f] != 0xa9bf79fdU || code[f + 1] != 0xaa0f03fdU) continue; // stp; mov x29, x15
        if ((code[f + 2] & 0xffc003ffU) != 0xd10001efU) continue;           // sub x15, x15, #imm
        if (code[f + 3] != 0xaa0203e0U) continue;                           // mov x0, x2
        if ((code[f + 4] & 0xffe00fffU) != 0xf80003a2U) continue;           // stur x2, [x29, #off]
        if ((code[f + 5] & 0xffc003ffU) != 0xf9400342U) continue;           // ldr x2, [x26, #thr_off]
        if ((code[f + 6] & 0xffc003ffU) != 0xf9400042U) continue;           // ldr x2, [x2, #night_off]
        if (code[f + 7] != 0x6b00005fU) continue;                           // cmp w2, w0
        if (code[f + 8] != 0x540000a1U) continue;                           // b.ne +5
        if (code[f + 9] != 0xaa1603e0U) continue;                           // mov x0, x22
        if (code[f + 10] != 0xaa1d03efU) continue;                          // mov x15, x29
        if (code[f + 11] != 0xa8c179fdU) continue;                          // ldp x29, x30, [x15], #0x10
        if (code[f + 12] != 0xd65f03c0U) continue;                          // ret
        if (code[f + 13] != 0xaa0003e2U) continue;                          // mov x2, x0

        const auto set_fn = branch_target_word(code, f + 14, 0x25U);        // bl setNightModeEnable
        const auto clr_fn = branch_target_word(code, f + 15, 0x25U);        // bl _clearRenderCaches
        if (!set_fn || !clr_fn || set_fn == clr_fn) continue;

        const uint32_t thr_off = ((code[f + 5] >> 10) & 0xfffU) * 8U;
        const uint32_t night_off = ((code[f + 6] >> 10) & 0xfffU) * 8U;
        if (thr_off == 0 || night_off == 0) continue;

        // Confirm `setNightModeEnable` writes `night_global_off` (`str x..., [x..., #night_off]`).
        bool writes_night = false;
        const size_t set_end = (*set_fn + 32 < code.size()) ? (*set_fn + 32) : code.size();
        for (size_t k = *set_fn; k < set_end; ++k) {
            if ((code[k] & 0xffc00000U) == 0xf9000000U) {
                const uint32_t imm = ((code[k] >> 10) & 0xfffU) * 8U;
                if (imm == night_off) {
                    writes_night = true;
                    break;
                }
            }
        }
        if (!writes_night) continue;

        // Locate the changed-path epilogue (`mov x0, x22; mov x15, x29; ldp; ret`).
        std::optional<size_t> epi;
        const size_t epi_end = (f + 80 < code.size() - 3) ? (f + 80) : (code.size() - 3);
        for (size_t e = f + 16; e < epi_end; ++e) {
            if (code[e] == 0xa9bf79fdU && code[e + 1] == 0xaa0f03fdU) break;
            if (code[e] == 0xaa1603e0U &&
                code[e + 1] == 0xaa1d03efU &&
                code[e + 2] == 0xa8c179fdU &&
                code[e + 3] == 0xd65f03c0U) {
                epi = e;
                break;
            }
        }
        if (!epi) continue;

        best_thr_off = thr_off;
        best_night_off = night_off;
        best_epi_addr = base + (*epi) * sizeof(uint32_t);
        best_epi_insn = code[*epi];
        ++matches;
    }

    if (matches != 1) return false;
    out.thr_globals_off = best_thr_off;
    out.night_global_off = best_night_off;
    out.apply_epilogue_addr = best_epi_addr;
    out.apply_epilogue_orig_insn = best_epi_insn;
    return true;
}

// Locates optional live-refresh sites:
//   - `IconPackageRefresher._clearPackageIconCacheV1` + its unique caller `refreshPackageIcons`
//   - `IconPackageRefresher.refreshPackageIcons.collect`
inline void find_refresh_sites(
    std::span<const uint32_t> code,
    uintptr_t base,
    GateSites &out) {
    // 1. Locate `_clearPackageIconCacheV1` (`key.startsWith("${pkg}_")`).
    size_t v1_matches = 0;
    size_t best_v1_entry = 0;
    size_t best_v1_gate = 0;
    int32_t best_v1_pkg_off = 0;
    int32_t best_v1_skip_delta = 0;

    for (size_t v = 24; v + 12 < code.size(); ++v) {
        const uint32_t w_tbnz = code[v];
        if ((w_tbnz & 0xfff8001fU) != 0x37200000U) continue; // tbnz w0, #4, skip
        if (code[v - 1] != 0xd63f03c0U) continue;            // blr x30
        if (code[v - 2] != 0xf87e7abeU) continue;            // ldr x30, [x21, x30, lsl #3]
        if ((code[v - 3] & 0xff0003ffU) != 0xd100001eU) continue; // sub x30, x0, #imm
        if ((code[v - 4] & 0xffc003ffU) != 0xf9400364U) continue; // ldr x4, [x27, #argdesc]
        if (code[v - 5] != 0xaa0303e1U) continue;            // mov x1, x3
        if (code[v - 6] != 0xaa0103e0U) continue;            // mov x0, x1
        if (code[v - 7] != 0xaa0003e2U) continue;            // mov x2, x0
        if (code[v - 8] != 0xd34c7c21U) continue;            // ubfx x1, x1, #12, #20
        if (code[v - 9] != 0xf85ff061U) continue;            // ldur x1, [x3, #-0x1]
        if ((code[v - 10] & 0xffe00fffU) != 0xf84003a3U) continue; // ldur x3, [x29, #key_off]
        const int32_t key_off = sign_extend((code[v - 10] >> 12) & 0x1ffU, 9);
        if (!branch_target_word(code, v - 11, 0x25U)) continue;    // bl _StringBase._interpolate

        // Verify evict branch starts with `ldur x2, [x29, #key_off]; mov x1, #1; bl ...`
        if ((code[v + 1] & 0xffe00fffU) != 0xf84003a2U) continue;
        if (sign_extend((code[v + 1] >> 12) & 0x1ffU, 9) != key_off) continue;
        if (code[v + 2] != 0xd2800021U) continue;
        if (!branch_target_word(code, v + 3, 0x25U)) continue;

        const int32_t skip_words = sign_extend((w_tbnz >> 5) & 0x3fffU, 14);
        if (skip_words < 16 || skip_words > 80) continue;

        // Confirm `mov x1, x22; mov x2, #4; bl alloc` shortly before `_interpolate`.
        bool has_interp_alloc = false;
        for (size_t k = v - 22; k + 2 < v - 11; ++k) {
            if (code[k] == 0xaa1603e1U && code[k + 1] == 0xd2800082U &&
                branch_target_word(code, k + 2, 0x25U)) {
                has_interp_alloc = true;
                break;
            }
        }
        if (!has_interp_alloc) continue;

        const auto v1_entry = find_dart_prologue(code, v, 128);
        if (!v1_entry || *v1_entry + 4 >= code.size()) continue;
        if ((code[*v1_entry + 3] & 0xffe00fffU) != 0xf80003a1U) continue; // stur x1, [x29, #pkg_off]
        const int32_t pkg_off = sign_extend((code[*v1_entry + 3] >> 12) & 0x1ffU, 9);
        if (pkg_off >= 0 || pkg_off < -256) continue;

        best_v1_entry = *v1_entry;
        best_v1_gate = v;
        best_v1_pkg_off = pkg_off;
        best_v1_skip_delta = (skip_words - 1) * 4;
        ++v1_matches;
    }
    if (v1_matches != 1) return;

    // 2. Locate `IconPackageRefresher.refreshPackageIcons` via its unique `bl _clearPackageIconCacheV1`.
    size_t ref_matches = 0;
    size_t best_ref_entry = 0;
    for (size_t i = 0; i + 64 < code.size(); ++i) {
        const auto tgt = branch_target_word(code, i, 0x25U);
        if (!tgt || *tgt != best_v1_entry) continue;
        const auto ref_entry = find_dart_prologue(code, i, 200);
        if (!ref_entry || *ref_entry + 6 >= code.size()) continue;
        // Verify async prologue stores x22 and x1 (`stur x22, [x29, #-8]; stur x1, [x29, #pkg_off]`).
        if (code[*ref_entry + 3] != 0xf81f83b6U) continue;
        if ((code[*ref_entry + 4] & 0xffe00fffU) != 0xf80003a1U) continue;

        // Verify loop after `bl v1` clears drawableHandle (`stur xzr, [x0, #off]; stur w22, [x0, #off]; mov x1, x0; bl`).
        bool has_clear_handle = false;
        const size_t scan_end = (i + 160 < code.size() - 4) ? (i + 160) : (code.size() - 4);
        for (size_t k = i + 8; k < scan_end; ++k) {
            if (code[k] == 0xa9bf79fdU && code[k + 1] == 0xaa0f03fdU) break;
            if ((code[k] & 0xffe00fffU) == 0xf800001fU &&
                (code[k + 1] & 0xffe00fffU) == 0xb8000016U &&
                code[k + 2] == 0xaa0003e1U &&
                branch_target_word(code, k + 3, 0x25U)) {
                has_clear_handle = true;
                break;
            }
        }
        if (!has_clear_handle) continue;

        best_ref_entry = *ref_entry;
        ++ref_matches;
    }
    if (ref_matches != 1) return;

    // 3. Locate `IconPackageRefresher.refreshPackageIcons.collect` match check (`itemPkg == targetPkg`).
    size_t col_matches = 0;
    size_t best_col_gate = 0;
    int32_t best_col_match_delta = 0;
    int32_t best_col_skip_delta = 0;

    for (size_t c = 16; c + 12 < code.size(); ++c) {
        if (code[c] != 0xf85ff004U) continue;                 // ldur x4, [x0, #-0x1]
        if (code[c + 1] != 0xd34c7c84U) continue;             // ubfx x4, x4, #12, #20
        if (code[c + 2] != 0xa90001e3U) continue;             // stp  x3, x0, [x15]
        if (code[c + 3] != 0xaa0403e0U) continue;             // mov  x0, x4
        if (code[c + 4] != 0xaa0003feU) continue;             // mov  x30, x0
        if (code[c + 5] != 0xf87e7abeU) continue;             // ldr  x30, [x21, x30, lsl #3]
        if (code[c + 6] != 0xd63f03c0U) continue;             // blr  x30
        const uint32_t w_tbnz = code[c + 7];
        if ((w_tbnz & 0xfff8001fU) != 0x37200000U) continue;  // tbnz w0, #4, skip

        // Preceding instructions: fallback `componentName?.packageName ?? item.packageName`
        // + load `targetPkg` from closure context into x3.
        if (code[c - 1] != 0x8b1c8063U) continue;             // add x3, x3, x28, lsl #32
        if ((code[c - 2] & 0xffe00fffU) != 0xb8400043U) continue; // ldur w3, [x2, #tgt_off]
        if ((code[c - 3] & 0xffe00fffU) != 0xf84003a2U) continue; // ldur x2, [x29, #ctx_off]
        if ((code[c - 4] & 0xffe00fffU) != 0xf84003a1U) continue; // ldur x1, [x29, #item_off]
        if (code[c - 5] != 0x14000002U) continue;             // b +2
        if (code[c - 6] != 0x8b1c8000U) continue;             // add x0, x0, x28, lsl #32
        if ((code[c - 7] & 0xffe00fffU) != 0xb8400020U) continue; // ldur w0, [x1, #pkg_off]
        if (code[c - 8] != code[c - 4]) continue;             // ldur x1, [x29, #item_off]
        if (code[c - 9] != 0x540000a1U) continue;             // b.ne +5
        if (code[c - 10] != 0x6b16001fU) continue;            // cmp w0, w22

        const int32_t item_off = sign_extend((code[c - 4] >> 12) & 0x1ffU, 9);
        if ((code[c + 8] & 0xffe00fffU) != 0xf84003a2U) continue; // ldur x2, [x29, #item_off]
        if (sign_extend((code[c + 8] >> 12) & 0x1ffU, 9) != item_off) continue;

        const int32_t skip_words = sign_extend((w_tbnz >> 5) & 0x3fffU, 14);
        if (skip_words < 20 || skip_words > 128) continue;

        best_col_gate = c;
        best_col_match_delta = 7 * 4;                   // c+8 relative to x17 (c+1)
        best_col_skip_delta = (6 + skip_words) * 4;     // (c+7+skip_words) relative to x17 (c+1)
        ++col_matches;
    }
    if (col_matches != 1) return;

    out.refresh_fn_addr = base + best_ref_entry * sizeof(uint32_t);
    out.collect_gate_addr = base + best_col_gate * sizeof(uint32_t);
    out.collect_orig_insn = code[best_col_gate];
    out.collect_match_delta = best_col_match_delta;
    out.collect_skip_delta = best_col_skip_delta;
    out.v1_gate_addr = base + best_v1_gate * sizeof(uint32_t);
    out.v1_orig_insn = code[best_v1_gate];
    out.v1_pkg_off = best_v1_pkg_off;
    out.v1_skip_delta = best_v1_skip_delta;
}

// Structurally resolves all static Dark Mode icon hooks in com.miui.home's libapp.so.
// Zero hardcoded RVAs, struct offsets, or Dart object-pool indices.
inline std::optional<GateSites> resolve_sites(std::span<const uint32_t> code, uintptr_t base) {
    if (code.size() < 256) return {};
    GateSites sites{};
    if (!find_prefix_site(code, base, sites)) return {};
    if (!find_apply_site(code, base, sites)) return {};
    find_refresh_sites(code, base, sites);
    return sites;
}

} // namespace night_icon
