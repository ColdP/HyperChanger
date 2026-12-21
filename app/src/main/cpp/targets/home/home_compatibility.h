// SPDX-License-Identifier: AGPL-3.0-or-later
#pragma once

#include "folder_spacing.h"

namespace home_compatibility {
enum class MatchStatus { missing, unique, ambiguous };

// BlurLayerParams.getShortcutShowParams. Keep the exact frame, register
// assignments, values and stores. Only the allocator BL and pool slots move.
inline constexpr std::array<uint32_t, 20> kShortcutScene{
    0xa9bf79fd, 0xaa0f03fd, 0x94000000, 0x91400371, 0xfd400220, 0xfc007000,
    0x1e6e1000, 0xfc00f000, 0x91400371, 0xfd400220, 0xfc017000, 0x91400371,
    0xfd400220, 0xfc01f000, 0x91400371, 0xfd400220, 0xfc027000, 0xaa1d03ef,
    0xa8c179fd, 0xd65f03c0,
};
inline constexpr size_t kShortcutSceneGate = 17;

inline bool matches_shortcut_scene(std::span<const uint32_t> code) {
    if (code.size() < kShortcutScene.size()) return false;
    for (size_t i = 0; i < kShortcutScene.size(); ++i) {
        const auto mask = i == 2 ? 0xfc000000u :
            kShortcutScene[i] == 0x91400371 || kShortcutScene[i] == 0xfd400220 ? 0xffc003ffu :
            UINT32_MAX;
        if ((code[i] & mask) != kShortcutScene[i]) return false;
    }
    return true;
}

struct Result {
    uintptr_t offset = 0;
    MatchStatus status = MatchStatus::missing;
    void add(uintptr_t address) {
        if (status == MatchStatus::missing) {
            offset = address;
            status = MatchStatus::unique;
        } else {
            status = MatchStatus::ambiguous;
        }
    }
};

template<typename Match>
void scan_shortcut_scene(std::span<const uint32_t> code, Match match) {
    for (size_t i = 0; i + kShortcutScene.size() <= code.size(); ++i) {
        if (code[i] == kShortcutScene[0] && matches_shortcut_scene(code.subspan(i)) && !match(i))
            return;
    }
}
} // namespace home_compatibility
