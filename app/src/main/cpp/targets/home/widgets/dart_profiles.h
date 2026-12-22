// SPDX-License-Identifier: AGPL-3.0-or-later
#pragma once
#include "../home_appearance_resolver.h"

namespace home_compatibility {
// Resolve the widget predicate through the picker. Match all return sites,
// the complete predicate body, the inclusion branch and its destination.
// The two TopWindowCropController callers must agree on the split predicate.
struct LauncherExtras {
    Result picker, limit, crop;
    std::array<uintptr_t, 3> returns{};
    size_t return_count = 2;
    uint32_t picker_branch = 0x37200a00;
    uint32_t picker_inclusion = 0x14000050;

    template<class Read>
    void scan(std::span<const uint32_t> words, uintptr_t base, const Read &read) {
        for (size_t i = 0; i < words.size(); ++i) {
            const auto w = words[i];
            const uintptr_t pc = base + 4*i;
            // 8.01.03.1383 funnels both provider lists through _insertAppWidgetItem.
            // Its inclusion branch skips a wrapper that calls the predicate.
            if (w == 0x37200480 && i >= 12 && words.size()-i >= 48 &&
                (words[i+1] >> 26) == 0x25 &&
                fingerprint(words.subspan(i-12, 25), false) == 0xc0b2cb14424a77c1ULL &&
                fingerprint(words.subspan(i+36, 12), false) == 0x0ad863a4a2306573ULL) {
                const auto wrapper = home_native_dock::call_target(pc+4, words[i+1]);
                const auto body = read(wrapper, 61);
                if (body.size() != 61 || (body[3] >> 26) != 0x25 ||
                    fingerprint(body, false) != 0xf4bc37d4b73c4bcfULL) continue;
                const auto target = home_native_dock::call_target(wrapper+12, body[3]);
                const auto code = read(target, 136);
                if (code.size() != 136 || fingerprint(code, false) != 0xa6147090a6393219ULL ||
                    code[15] != 0xaa1d03ef || code[122] != 0xaa1d03ef || code[133] != 0xaa1d03ef) continue;
                returns = {target+15*4, target+122*4, target+133*4};
                return_count = 3;
                picker_branch = w;
                picker_inclusion = 0x14000024;
                picker.add(pc);
            }
            if (w == 0x37200a00 && i >= 12 && words.size()-i >= 92 &&
                (words[i+1] >> 26) == 0x25) {
                const auto context = fingerprint(words.subspan(i-12, 25), false);
                if (context != 0xe657100d67e413beULL && context != 0x95c0d59da335e00dULL &&
                    context != 0x7fd28d67d00d8875ULL) continue;
                if (fingerprint(words.subspan(i+80, 12), false) != 0x9ed8e1e711006573ULL) continue;
                const auto target = home_native_dock::call_target(pc+4, words[i+1]);
                struct Predicate { size_t size; uint64_t hash; };
                constexpr Predicate forms[]{
                    {524, 0x167487385cfa2528ULL}, {524, 0xd149607c8e672528ULL},
                    {552, 0x0f2846dc7653c83eULL}, {484, 0x28625bd32bb5009cULL},
                };
                for (const auto &form : forms) {
                    const auto code = read(target, form.size/4);
                    if (code.size() != form.size/4 || fingerprint(code, false) != form.hash ||
                        code[code.size()-14] != 0xaa1d03ef || code[code.size()-3] != 0xaa1d03ef) continue;
                    returns = {target+form.size-56, target+form.size-12};
                    picker.add(pc);
                    break;
                }
            }
            if ((w != 0x372002a0 && w != 0x37200100) || i < 9 || words.size()-i < 8 ||
                (words[i-1] >> 26) != 0x25) continue;
            const auto context = fingerprint(words.subspan(i-9, 17), false);
            const bool count = context == 0xb5fddc8dc4adb2caULL;
            if (!count && context != 0xcf2499a758f57c47ULL && context != 0xd16214a047cd7c47ULL &&
                context != 0xcb1c3751df677c47ULL) continue;
            const auto target = home_native_dock::call_target(pc-4, words[i-1]);
            const auto code = read(target, 27);
            if (code.size() != 27 || fingerprint(code, false) != 0xfeb4419ec9d02ceeULL) continue;
            (count ? limit : crop).add(target);
        }
    }
    Result multiple_split() const {
        if (limit.status == MatchStatus::ambiguous || crop.status == MatchStatus::ambiguous)
            return {0, MatchStatus::ambiguous};
        if (limit.status != MatchStatus::unique || crop.status != MatchStatus::unique) return {};
        return limit.offset == crop.offset ? limit : Result{0, MatchStatus::ambiguous};
    }
};
} // namespace home_compatibility
