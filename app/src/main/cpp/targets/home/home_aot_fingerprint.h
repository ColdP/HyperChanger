// SPDX-License-Identifier: AGPL-3.0-or-later
#pragma once
#include <cstdint>
#include <span>

namespace home_compatibility {
inline uint32_t normalized(uint32_t w) {
    if ((w >> 26) == 0x25) return 0x94000000;
    const auto base = w & 0xffc003e0;
    const auto op = w & 0xffc00000;
    const auto rn = (w >> 5) & 31;
    if (base == 0x91400360 || base == 0xf9400360 || base == 0xfd400360 ||
        ((op == 0xf9400000 || op == 0xfd400000) && (rn <= 4 || rn == 16 || rn == 17)))
        return w & 0xffc003ff;
    return w;
}
inline uint64_t fingerprint(std::span<const uint32_t> words, bool exact) {
    uint64_t h = 14695981039346656037ULL;
    for (auto word : words) h = (h ^ (exact ? word : normalized(word))) * 1099511628211ULL;
    return h;
}
} // namespace home_compatibility
