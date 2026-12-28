// SPDX-License-Identifier: AGPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <optional>
#include <span>
#include <string_view>
#include <vector>

namespace shortcut_nomask {

inline constexpr size_t kTableCapacity = 16384;
inline constexpr uint32_t kModeDisabled = 0;
inline constexpr uint32_t kModeSkip = 1;    // skip applyStyle for listed shortcuts
inline constexpr uint32_t kModeForce = 2;   // force applyStyle for listed shortcuts
inline constexpr uint32_t kModeSkipAll = 3; // skip applyStyle for all shortcuts

struct GateSite {
    uintptr_t gate_addr = 0;
    uint32_t orig_insn = 0;
    int32_t model_off = 0;
    int32_t pkg_off = 0;
    int32_t id_off = 0;
    int32_t stock_delta = 0;
    int32_t force_delta = 0;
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

// Decodes either `ldur w<rd>, [x0, #imm9]` or `movz x17, #imm16; ldr w<rd>, [x0, x17]`
// followed immediately by Dart pointer decompression `add x<rd>, x<rd>, x28, lsl #32`.
inline bool decode_compressed_x0_field(
    std::span<const uint32_t> code,
    size_t idx,
    uint32_t rd,
    int32_t &out_off,
    size_t &out_next_idx) {
    const uint32_t add_decomp = 0x8b1c8000U | (rd << 5) | rd;
    // Pattern A: `ldur w<rd>, [x0, #imm9]; add x<rd>, x<rd>, x28, lsl #32`.
    if (idx + 1 < code.size() &&
        (code[idx] & 0xffe00fffU) == (0xb8400000U | rd) &&
        code[idx + 1] == add_decomp) {
        const int32_t off = sign_extend((code[idx] >> 12) & 0x1ffU, 9);
        if (off >= 7 && off <= 4096) {
            out_off = off;
            out_next_idx = idx + 2;
            return true;
        }
    }
    // Pattern B: `movz x17, #imm16; ldr w<rd>, [x0, x17]; add x<rd>, x<rd>, x28, lsl #32`.
    if (idx + 2 < code.size() &&
        (code[idx] & 0xffe0001fU) == 0xd2800011U &&
        code[idx + 1] == (0xb8716800U | rd) &&
        code[idx + 2] == add_decomp) {
        const int32_t off = static_cast<int32_t>((code[idx] >> 5) & 0xffffU);
        if (off >= 7 && off <= 4096) {
            out_off = off;
            out_next_idx = idx + 3;
            return true;
        }
    }
    return false;
}

inline bool find_shortcut_field_offsets_in_range(
    std::span<const uint32_t> code,
    size_t func_entry,
    size_t scan_begin,
    size_t scan_end,
    int32_t &out_pkg_off,
    int32_t &out_id_off) {
    for (size_t i = scan_begin; i < scan_end; ++i) {
        const uint32_t w = code[i];
        if ((w >> 26) != 0x25U) continue; // bl
        const int32_t imm26 = sign_extend(w & 0x03ffffffU, 26);
        const int64_t target = static_cast<int64_t>(i) + imm26;
        if (target != static_cast<int64_t>(func_entry)) continue;

        // Inside `UriIconMixin.setUriDrawableWithShortcutId`:
        //   ldur w3, [x0, #id_off]          (model.shortcutId)
        //   add  x3, x3, x28, lsl #32
        //   ldur w1, [x3, #7]               (Smi length check)
        //   cbz  w1, ...
        //   ...
        //   ldur w2, [x0, #pkg_off]         (model.packageName)
        //   add  x2, x2, x28, lsl #32
        //   ...
        //   bl   ShortcutMenuModel.getShortcutIconDrawable
        //   ...
        //   bl   UriIconMixin.setUriIconImage
        const size_t back_start = i > 72 ? i - 72 : 0;
        for (size_t j = back_start; j + 4 < i; ++j) {
            int32_t cand_id = 0;
            size_t after_id = 0;
            if (!decode_compressed_x0_field(code, j, 3, cand_id, after_id)) continue;
            if (after_id + 1 >= i) continue;
            if (code[after_id] != 0xb8407061U) continue; // ldur w1, [x3, #7]
            if ((code[after_id + 1] & 0xff00001fU) != 0x34000001U) continue; // cbz w1, ...

            const size_t pkg_end = (after_id + 12 < i) ? (after_id + 12) : i;
            for (size_t m = after_id + 2; m < pkg_end; ++m) {
                int32_t cand_pkg = 0;
                size_t after_pkg = 0;
                if (decode_compressed_x0_field(code, m, 2, cand_pkg, after_pkg)) {
                    out_id_off = cand_id;
                    out_pkg_off = cand_pkg;
                    return true;
                }
            }
        }
    }
    return false;
}

// Locates the unique `skipApplyStyle` branch inside `UriIconMixin.setUriIconImage`:
//   t:       tbnz w2, #4, stock_branch   (if skipApplyStyle == false -> check model.iconType)
//   t + 1:   ldur x4, [x29, #model_off]
//   t + 2:   add  x2, x22, #0x20         (Dart true -> skip IconComposer.applyStyle)
//   t + 3:   b    call_decode
//   stock:   ldur x4, [x29, #model_off]
//   stock+1: ldur x2, [x4, #icon_type_off]
//   stock+2: cmp  x2, #0xa
//   stock+3: add  x16, x22, #0x20
//   stock+4: add  x17, x22, #0x30
//   stock+5: csel x5, x16, x17, eq
//   stock+8: bl   UriIconMixin._decodeUriDrawableToImage
// Then discovers `ShortcutInfoModel.packageName` and `ShortcutInfoModel.shortcutId`
// offsets structurally from its direct caller `UriIconMixin.setUriDrawableWithShortcutId`.
// Zero hardcoded RVAs, struct offsets, or Dart object-pool indices.
inline void scan_sites(std::span<const uint32_t> code, uintptr_t base, std::vector<GateSite> &out) {
    if (code.size() < 48) return;
    for (size_t t = 16; t + 16 < code.size(); ++t) {
        const uint32_t w_tbnz = code[t];
        if ((w_tbnz & 0xfff8001fU) != 0x37200002U) continue; // tbnz w2, #4, +imm14

        const int32_t rel_words = sign_extend((w_tbnz >> 5) & 0x3fffU, 14);
        if (rel_words < 3 || rel_words > 10) continue;

        if ((code[t + 1] & 0xffe00fffU) != 0xf84003a4U) continue; // ldur x4, [x29, #model_off]
        if (code[t + 2] != 0x910082c2U) continue;                 // add  x2, x22, #0x20
        const uint32_t w_b = code[t + 3];
        if ((w_b >> 26) != 0x05U) continue;                       // b    +imm26
        const int32_t b_rel = sign_extend(w_b & 0x03ffffffU, 26);
        if (b_rel < 2 || b_rel > 20) continue;
        const size_t call_decode = (t + 3) + static_cast<size_t>(b_rel);
        if (call_decode + 1 >= code.size()) continue;
        if ((code[call_decode + 1] >> 26) != 0x25U) continue;     // bl _decodeUriDrawableToImage

        const size_t tgt = t + static_cast<size_t>(rel_words);
        if (tgt + 9 >= code.size()) continue;
        if (code[tgt] != code[t + 1]) continue;                    // ldur x4, [x29, #model_off]
        if ((code[tgt + 1] & 0xffe00fffU) != 0xf8400082U) continue; // ldur x2, [x4, #icon_type_off]
        if (code[tgt + 2] != 0xf100285fU) continue;                // cmp  x2, #0xa
        if (code[tgt + 3] != 0x910082d0U) continue;                // add  x16, x22, #0x20
        if (code[tgt + 4] != 0x9100c2d1U) continue;                // add  x17, x22, #0x30
        if (code[tgt + 5] != 0x9a910205U) continue;                // csel x5, x16, x17, eq
        if ((code[tgt + 8] >> 26) != 0x25U) continue;              // bl   _decodeUriDrawableToImage
        if (call_decode + 1 != tgt + 8) continue;

        const int32_t model_off = sign_extend((code[t + 1] >> 12) & 0x1ffU, 9);
        if (model_off >= 0 || model_off < -256) continue;

        // Locate function prologue `stp x29, x30, [x15, #-0x10]!; mov x29, x15`.
        std::optional<size_t> func_entry;
        const size_t max_back = t < 256 ? t : 256;
        for (size_t back = 4; back <= max_back; ++back) {
            if (code[t - back] == 0xa9bf79fdU && code[t - back + 1] == 0xaa0f03fdU) {
                func_entry = t - back;
                break;
            }
        }
        if (!func_entry) continue;

        // Discover `pkg_off` & `id_off` from `setUriDrawableWithShortcutId`.
        // Try local ±4096-word window first, then full code span as fallback.
        int32_t pkg_off = 0;
        int32_t id_off = 0;
        const size_t entry = *func_entry;
        const size_t win_begin = entry > 4096 ? entry - 4096 : 0;
        const size_t win_end = (entry + 4096 < code.size()) ? (entry + 4096) : code.size();
        bool found_fields = find_shortcut_field_offsets_in_range(
            code, entry, win_begin, win_end, pkg_off, id_off);
        if (!found_fields) {
            found_fields = find_shortcut_field_offsets_in_range(
                code, entry, 0, code.size(), pkg_off, id_off);
        }
        if (!found_fields) continue;

        out.push_back(GateSite{
            .gate_addr = base + t * sizeof(uint32_t),
            .orig_insn = w_tbnz,
            .model_off = model_off,
            .pkg_off = pkg_off,
            .id_off = id_off,
            .stock_delta = (rel_words - 1) * 4,
            .force_delta = static_cast<int32_t>((call_decode - (t + 1)) * 4),
        });
    }
}

inline void utf8_to_utf16le(std::string_view input, std::vector<uint16_t> &out) {
    out.clear();
    size_t i = 0;
    while (i < input.size()) {
        const uint8_t c0 = static_cast<uint8_t>(input[i]);
        uint32_t cp = 0;
        if (c0 < 0x80U) {
            cp = c0;
            i += 1;
        } else if ((c0 & 0xe0U) == 0xc0U && i + 1 < input.size()) {
            const uint8_t c1 = static_cast<uint8_t>(input[i + 1]);
            cp = ((c0 & 0x1fU) << 6) | (c1 & 0x3fU);
            i += 2;
        } else if ((c0 & 0xf0U) == 0xe0U && i + 2 < input.size()) {
            const uint8_t c1 = static_cast<uint8_t>(input[i + 1]);
            const uint8_t c2 = static_cast<uint8_t>(input[i + 2]);
            cp = ((c0 & 0x0fU) << 12) | ((c1 & 0x3fU) << 6) | (c2 & 0x3fU);
            i += 3;
        } else if ((c0 & 0xf8U) == 0xf0U && i + 3 < input.size()) {
            const uint8_t c1 = static_cast<uint8_t>(input[i + 1]);
            const uint8_t c2 = static_cast<uint8_t>(input[i + 2]);
            const uint8_t c3 = static_cast<uint8_t>(input[i + 3]);
            cp = ((c0 & 0x07U) << 18) | ((c1 & 0x3fU) << 12) | ((c2 & 0x3fU) << 6) | (c3 & 0x3fU);
            i += 4;
        } else {
            cp = 0xfffdU;
            i += 1;
        }
        if (cp > 0x10ffffU) cp = 0xfffdU;
        if (cp <= 0xffffU) {
            out.push_back(static_cast<uint16_t>(cp));
        } else {
            cp -= 0x10000U;
            out.push_back(static_cast<uint16_t>(0xd800U | (cp >> 10)));
            out.push_back(static_cast<uint16_t>(0xdc00U | (cp & 0x3ffU)));
        }
    }
}

// Encodes `#mode=skip|force|all` (default `#mode=skip` when omitted for backward
// compatibility) plus `<packageName>\t<shortcutId>\n` lines into a flat 2-byte-aligned
// binary table consumed by `shortcut_nomask_gate` without locks or allocations:
//   [u16 pkg_len][u16 id_u16_len][pkg ASCII bytes, padded to even][id UTF-16LE u16s]...
//   terminated by [u16 0].
inline EncodedTable encode_table(std::string_view text, uint8_t *dst, size_t cap) {
    EncodedTable result{};
    if (dst == nullptr || cap < 2) return result;
    size_t pos = 0;
    std::vector<uint16_t> id_units;
    bool explicit_mode = false;
    uint32_t parsed_mode = kModeSkip;

    const auto put_u16 = [&](uint16_t v) {
        dst[pos++] = static_cast<uint8_t>(v & 0xffU);
        dst[pos++] = static_cast<uint8_t>((v >> 8) & 0xffU);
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
            if (line == "#mode=all" || line == "#mode=skip_all") {
                parsed_mode = kModeSkipAll;
                explicit_mode = true;
            } else if (line == "#mode=force") {
                parsed_mode = kModeForce;
                explicit_mode = true;
            } else if (line == "#mode=skip") {
                parsed_mode = kModeSkip;
                explicit_mode = true;
            }
            continue;
        }

        const size_t tab = line.find('\t');
        if (tab == std::string_view::npos) continue;
        const std::string_view pkg = line.substr(0, tab);
        const std::string_view id = line.substr(tab + 1);
        if (pkg.empty() || pkg.size() > 255 || id.empty()) continue;

        utf8_to_utf16le(id, id_units);
        if (id_units.empty() || id_units.size() > 512) continue;

        const size_t padded_pkg = (pkg.size() + 1U) & ~size_t{1U};
        const size_t entry_bytes = 4U + padded_pkg + id_units.size() * 2U;
        if (pos + entry_bytes + 2U > cap) {
            result.truncated = true;
            ++result.skipped;
            continue;
        }

        put_u16(static_cast<uint16_t>(pkg.size()));
        put_u16(static_cast<uint16_t>(id_units.size()));
        for (char c : pkg) dst[pos++] = static_cast<uint8_t>(c);
        if (pkg.size() & 1U) dst[pos++] = 0;
        for (uint16_t u : id_units) put_u16(u);
        ++result.count;
    }

    dst[pos++] = 0;
    dst[pos++] = 0;
    if (parsed_mode == kModeSkipAll) {
        result.mode = kModeSkipAll;
    } else if (result.count > 0 && (explicit_mode || parsed_mode == kModeSkip)) {
        result.mode = parsed_mode;
    } else {
        result.mode = kModeDisabled;
    }
    return result;
}

} // namespace shortcut_nomask
