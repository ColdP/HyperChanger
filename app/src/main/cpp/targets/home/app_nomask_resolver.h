// SPDX-License-Identifier: AGPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <optional>
#include <span>
#include <string_view>
#include <vector>

namespace app_nomask {

// 128 KiB per double-buffer slot accommodates 3,000+ adapted app entries.
inline constexpr size_t kTableCapacity = size_t{1} << 17;
inline constexpr uint32_t kModeDisabled = 0;
inline constexpr uint32_t kModeSkip = 1;    // skip applyStyle for listed apps
inline constexpr uint32_t kModeForce = 2;   // force applyStyle for listed apps in ThemeIconSource
inline constexpr uint32_t kModeSkipAll = 3; // skip applyStyle for all app icons in com.miui.home

struct GateSites {
    // ThemeIconSource.stylize: `b.eq apply_branch` after LegacyStyledIconQuirk check.
    uintptr_t theme_gate_addr = 0;
    uint32_t theme_orig_insn = 0;
    int32_t theme_ctx_off = 0;
    int32_t theme_pkg_off = 0;
    int32_t theme_act_off = 0;
    int32_t theme_apply_delta = 0;

    // Shared Dart `_returnAsync` stub discovered from ThemeIconSource.stylize passthrough exit.
    uintptr_t return_async_addr = 0;

    // IconComposer.applyStyle: `tbnz w1, #4, themed_branch` before renderWithPathMask/renderThemed.
    uintptr_t comp_gate_addr = 0;
    uint32_t comp_orig_insn = 0;
    int32_t comp_img_off = 0;
    int32_t comp_pkg_off = 0;
    int32_t comp_act_off = 0;
    int32_t comp_themed_delta = 0;
};

struct EncodedTable {
    uint32_t mode = kModeDisabled;
    size_t count = 0;
    bool truncated = false;
    size_t skipped = 0;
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

// Structurally locates both per-app icon styling gates inside com.miui.home's libapp.so:
//   1. `ThemeIconSource.stylize`:
//        add x16, x22, #0x20
//        cmp w0, w16
//        b.eq apply_branch             <-- theme_gate_addr
//      with matching passthrough (`ldur x0, [x29, #img_off]; b _returnAsync`) and
//      quirk-hit (`... bl IconComposer.applyStyle; b _returnAsyncNotFuture`) branches.
//   2. `IconComposer.applyStyle` (reached directly via the discovered `bl` target):
//        tbnz w1, #4, themed_branch    <-- comp_gate_addr
//      followed by `renderWithPathMask` and a `renderThemed` branch with three identical
//      `ThemeIconLoader.getRawIconData` calls.
// Zero hardcoded RVAs, stack offsets, Dart struct offsets, or object-pool indices.
inline void scan_sites(std::span<const uint32_t> code, uintptr_t base, std::vector<GateSites> &out) {
    if (code.size() < 96) return;
    for (size_t t = 16; t + 48 < code.size(); ++t) {
        if (code[t - 2] != 0x910082d0U) continue; // add x16, x22, #0x20
        if (code[t - 1] != 0x6b10001fU) continue; // cmp w0, w16
        const uint32_t w_beq = code[t];
        if ((w_beq & 0xff00001fU) != 0x54000000U) continue; // b.eq +imm19

        const int32_t rel_words = sign_extend((w_beq >> 5) & 0x7ffffU, 19);
        if (rel_words < 14 || rel_words > 32) continue;
        const size_t tgt = t + static_cast<size_t>(rel_words);
        if (tgt + 28 >= code.size()) continue;

        // End of passthrough branch: `ldur x0, [x29, #img_off]; b _returnAsync`.
        if ((code[tgt - 2] & 0xffe00fffU) != 0xf84003a0U) continue;
        const auto ret_async = branch_target_word(code, tgt - 1, 0x05U);
        if (!ret_async) continue;

        // Both branches begin by allocating a 4-element interpolation array via the same helper.
        if (code[t + 2] != 0xaa1603e1U || code[t + 3] != 0xd2800082U) continue;
        const auto alloc1 = branch_target_word(code, t + 4, 0x25U);
        if (!alloc1) continue;
        if (code[tgt + 1] != 0xaa1603e1U || code[tgt + 2] != 0xd2800082U) continue;
        const auto alloc2 = branch_target_word(code, tgt + 3, 0x25U);
        if (alloc2 != alloc1) continue;

        // Extract `ctx_off` and `pkg_off` from passthrough branch:
        //   ldur x3, [x29, #ctx_off]; ldur w1, [x3, #pkg_off]; add x1, x1, x28, lsl #32
        int32_t ctx_off = 0;
        int32_t pkg_off = 0;
        bool found_pkg = false;
        for (size_t k = t + 5; k + 2 < tgt - 2; ++k) {
            if ((code[k] & 0xffe00fffU) == 0xf84003a3U &&
                (code[k + 1] & 0xffe00fffU) == 0xb8400061U &&
                code[k + 2] == 0x8b1c8021U) {
                ctx_off = sign_extend((code[k] >> 12) & 0x1ffU, 9);
                pkg_off = sign_extend((code[k + 1] >> 12) & 0x1ffU, 9);
                if (ctx_off < 0 && ctx_off >= -256 && pkg_off >= 7 && pkg_off <= 256) {
                    found_pkg = true;
                    break;
                }
            }
        }
        if (!found_pkg) continue;

        // Extract `act_off` and `IconComposer.applyStyle` entry from quirk-hit branch:
        //   ldur x0, [x29, #ctx_off]; ldur w1, [x0, #act_off]; add x1, x1, x28, lsl #32
        //   ... bl IconComposer.applyStyle; b _returnAsyncNotFuture
        int32_t act_off = 0;
        std::optional<size_t> apply_style_entry;
        std::optional<size_t> ret_async_not_future;
        for (size_t k = tgt + 12; k + 4 < tgt + 24; ++k) {
            if ((code[k] & 0xffe00fffU) == 0xf84003a0U &&
                sign_extend((code[k] >> 12) & 0x1ffU, 9) == ctx_off &&
                (code[k + 1] & 0xffe00fffU) == 0xb8400001U &&
                code[k + 2] == 0x8b1c8021U) {
                const int32_t cand_act = sign_extend((code[k + 1] >> 12) & 0x1ffU, 9);
                if (cand_act < 7 || cand_act > 256) continue;
                const size_t call_end = (tgt + 32 < code.size() - 1) ? (tgt + 32) : (code.size() - 1);
                for (size_t m = k + 3; m < call_end; ++m) {
                    const auto bl_tgt = branch_target_word(code, m, 0x25U);
                    const auto ret_nf = branch_target_word(code, m + 1, 0x05U);
                    if (bl_tgt && ret_nf) {
                        act_off = cand_act;
                        apply_style_entry = bl_tgt;
                        ret_async_not_future = ret_nf;
                        break;
                    }
                }
                if (apply_style_entry) break;
            }
        }
        if (!apply_style_entry) continue;

        const size_t as_entry = *apply_style_entry;
        if (as_entry + 80 >= code.size()) continue;
        // Verify Dart async prologue (`stp x29, x30, [x15, #-0x10]!; mov x29, x15` +
        // `_SuspendState` slot init `stur x22, [x29, #-8]`) so `_returnAsync` tail-branch is ABI-safe.
        if (code[as_entry] != 0xa9bf79fdU || code[as_entry + 1] != 0xaa0f03fdU) continue;
        bool has_async_suspend_slot = false;
        for (size_t k = as_entry + 2; k < as_entry + 12; ++k) {
            if (code[k] == 0xf81f83b6U) { // stur x22, [x29, #-8]
                has_async_suspend_slot = true;
                break;
            }
        }
        if (!has_async_suspend_slot) continue;

        // Discover `img_off` (`stur x1, [x29, #img_off]`) near prologue.
        int32_t as_img_off = 0;
        for (size_t k = as_entry + 2; k < as_entry + 10; ++k) {
            if ((code[k] & 0xffe00fffU) == 0xf80003a1U) {
                as_img_off = sign_extend((code[k] >> 12) & 0x1ffU, 9);
                break;
            }
        }
        if (as_img_off >= 0 || as_img_off < -256) continue;

        // Discover named-arg stack slots `pkg_off` (1st named arg: `mov x3, x22; mov x2, #0; stur x3, [x29, #off]`)
        // and `act_off` (2nd named arg: `mov x5, x22; stur x5, [x29, #off]`).
        int32_t as_pkg_off = 0;
        int32_t as_act_off = 0;
        for (size_t k = as_entry + 10; k + 2 < as_entry + 64; ++k) {
            if (as_pkg_off == 0 &&
                code[k] == 0xaa1603e3U &&
                code[k + 1] == 0xd2800002U &&
                (code[k + 2] & 0xffe00fffU) == 0xf80003a3U) {
                as_pkg_off = sign_extend((code[k + 2] >> 12) & 0x1ffU, 9);
            } else if (as_pkg_off != 0 && as_act_off == 0 &&
                       code[k] == 0xaa1603e5U &&
                       (code[k + 1] & 0xffe00fffU) == 0xf80003a5U) {
                as_act_off = sign_extend((code[k + 1] >> 12) & 0x1ffU, 9);
                break;
            }
        }
        if (as_pkg_off >= 0 || as_pkg_off < -256 || as_act_off >= 0 || as_act_off < -256) continue;

        // Locate the `isFullMask` dispatch `tbnz w1, #4, themed_branch` inside IconComposer.applyStyle.
        const size_t scan_end = (as_entry + 320 < code.size() - 24) ? (as_entry + 320) : (code.size() - 24);
        std::optional<size_t> comp_gate;
        int32_t comp_rel_words = 0;
        size_t comp_matches = 0;
        for (size_t g = as_entry + 64; g < scan_end; ++g) {
            if (code[g] == 0xa9bf79fdU && code[g + 1] == 0xaa0f03fdU) break;
            if (code[g - 1] != 0x8b1c8021U) continue; // add x1, x1, x28, lsl #32
            const uint32_t w_tbnz = code[g];
            if ((w_tbnz & 0xfff8001fU) != 0x37200001U) continue; // tbnz w1, #4, +imm14
            const int32_t g_rel = sign_extend((w_tbnz >> 5) & 0x3fffU, 14);
            if (g_rel < 4 || g_rel > 12) continue;
            if ((code[g + 1] & 0xffe00fffU) != 0xf84003a1U) continue;
            if (sign_extend((code[g + 1] >> 12) & 0x1ffU, 9) != as_img_off) continue;
            if (!branch_target_word(code, g + 4, 0x25U)) continue;
            const auto g_ret = branch_target_word(code, g + 5, 0x05U);
            if (!g_ret || (*g_ret != *ret_async && *g_ret != *ret_async_not_future)) continue;

            // Verify 3 consecutive calls to ThemeIconLoader.getRawIconData in themed_branch.
            const size_t themed = g + static_cast<size_t>(g_rel);
            std::optional<size_t> bls[3];
            size_t bl_count = 0;
            for (size_t k = themed; k < themed + 18 && k < code.size() && bl_count < 3; ++k) {
                if (const auto b = branch_target_word(code, k, 0x25U)) {
                    bls[bl_count++] = b;
                }
            }
            if (bl_count == 3 && bls[0] == bls[1] && bls[1] == bls[2]) {
                comp_gate = g;
                comp_rel_words = g_rel;
                ++comp_matches;
            }
        }
        if (comp_matches != 1 || !comp_gate) continue;

        out.push_back(GateSites{
            .theme_gate_addr = base + t * sizeof(uint32_t),
            .theme_orig_insn = w_beq,
            .theme_ctx_off = ctx_off,
            .theme_pkg_off = pkg_off,
            .theme_act_off = act_off,
            .theme_apply_delta = (rel_words - 1) * 4,
            .return_async_addr = base + (*ret_async) * sizeof(uint32_t),
            .comp_gate_addr = base + (*comp_gate) * sizeof(uint32_t),
            .comp_orig_insn = code[*comp_gate],
            .comp_img_off = as_img_off,
            .comp_pkg_off = as_pkg_off,
            .comp_act_off = as_act_off,
            .comp_themed_delta = (comp_rel_words - 1) * 4,
        });
    }
}

// Encodes `#mode=skip|force|skip_all` + `<packageName>\t<activityName|*>\n` lines into a flat
// 2-byte-aligned binary table consumed lock-free by `theme_stylize_gate` and `composer_nomask_gate`:
//   [u16 pkg_len (1..255)][u16 act_len (0=wildcard, 1..512)][pkg ASCII][act ASCII][0..1 pad byte]
//   terminated by [u16 0].
inline EncodedTable encode_table(std::string_view text, uint8_t *dst, size_t cap) {
    EncodedTable result{};
    if (dst == nullptr || cap < 2) return result;
    size_t pos = 0;

    const auto put_u16 = [&](uint16_t v) {
        dst[pos++] = static_cast<uint8_t>(v & 0xffU);
        dst[pos++] = static_cast<uint8_t>((v >> 8) & 0xffU);
    };

    const auto is_ascii = [](std::string_view s) {
        for (char c : s) {
            if (static_cast<unsigned char>(c) >= 0x80U) return false;
        }
        return true;
    };

    size_t line_start = 0;
    while (line_start < text.size()) {
        size_t line_end = text.find('\n', line_start);
        if (line_end == std::string_view::npos) line_end = text.size();
        std::string_view line = text.substr(line_start, line_end - line_start);
        line_start = line_end + 1;
        while (!line.empty() && line.back() == '\r') line.remove_suffix(1);
        if (line.empty()) continue;

        if (line.front() == '#') {
            if (line == "#mode=skip") {
                result.mode = kModeSkip;
            } else if (line == "#mode=force") {
                result.mode = kModeForce;
            } else if (line == "#mode=all" || line == "#mode=skip_all") {
                result.mode = kModeSkipAll;
            }
            continue;
        }

        const size_t tab = line.find('\t');
        const std::string_view pkg = (tab == std::string_view::npos) ? line : line.substr(0, tab);
        std::string_view act = (tab == std::string_view::npos) ? std::string_view{} : line.substr(tab + 1);
        if (act == "*") act = {};

        if (pkg.empty() || pkg.size() > 255 || act.size() > 512) continue;
        if (!is_ascii(pkg) || !is_ascii(act)) continue;

        const size_t raw_bytes = 4U + pkg.size() + act.size();
        const size_t entry_bytes = (raw_bytes + 1U) & ~size_t{1U};
        if (pos + entry_bytes + 2U > cap) {
            result.truncated = true;
            ++result.skipped;
            continue;
        }

        put_u16(static_cast<uint16_t>(pkg.size()));
        put_u16(static_cast<uint16_t>(act.size()));
        for (char c : pkg) dst[pos++] = static_cast<uint8_t>(c);
        for (char c : act) dst[pos++] = static_cast<uint8_t>(c);
        if (raw_bytes & 1U) dst[pos++] = 0;
        ++result.count;
    }

    dst[pos++] = 0;
    dst[pos++] = 0;
    if (result.count == 0 && result.mode != kModeSkipAll) result.mode = kModeDisabled;
    return result;
}

} // namespace app_nomask
