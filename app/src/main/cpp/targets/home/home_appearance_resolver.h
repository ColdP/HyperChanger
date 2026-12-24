// SPDX-License-Identifier: AGPL-3.0-or-later
#pragma once
#include "home_aot_fingerprint.h"
#include "home_compatibility.h"
#include "home_native_dock.h"

namespace home_compatibility {
// A site is the displaced instruction itself, or the word next to a
// direct call. Calls and selected load offsets may move. Context hashes
// cover the surrounding register, frame, branch and field operations.
enum Site : size_t {
    Columns, Clear, Dark, Item0, Item1, Item2, Item3, Item4, Item5,
    Owner, Window, Owner0, Owner1, Owner2, Style, Initial, State, Drag,
    Thumbnail, Anim, Stacked, Gesture, ThumbCall0, ThumbCall1, Background,
    Icon, Surface, Endpoints, Divider, Wrap, Count
};
enum class ObjectLayout { unknown, original, shifted, r8_01_03_1383 };
inline ObjectLayout object_layout(const std::array<uint8_t, 16> &id) {
    constexpr std::array<uint8_t, 16> original{
        0x4f,0x1b,0xda,0xed,0x01,0x1b,0xbe,0x71,0x56,0xbd,0xe6,0x44,0x9a,0x5e,0xfb,0x49};
    constexpr std::array<uint8_t, 16> shifted{
        0x4f,0x1b,0xda,0xed,0x6e,0x39,0xb0,0x0f,0xfb,0x2d,0xd5,0xed,0xd6,0x58,0x36,0x91};
    // 8.01.03.1383, arm64-v8a libapp.so. Object headers and pool slots are image-specific.
    constexpr std::array<uint8_t, 16> release8_01_03_1383{
        0x4f,0x1b,0xda,0xed,0xb6,0xfb,0xea,0x53,0x15,0xd9,0x05,0x12,0x56,0x96,0xfa,0xc3};
    if (id == release8_01_03_1383) return ObjectLayout::r8_01_03_1383;
    return id == original ? ObjectLayout::original :
        id == shifted ? ObjectLayout::shifted : ObjectLayout::unknown;
}
struct Sites {
    std::array<Result, Count> results{};
    Result &operator[](Site s) { return results[s]; }
    const Result &operator[](Site s) const { return results[s]; }
    // Compare complete contexts only after checking the anchor. A getter
    // shared by multiple components is accepted only with its direct callers.
    void scan(std::span<const uint32_t> code, uintptr_t base, bool callers, bool background_only = false) {
        for (size_t i = 0; i < code.size(); ++i) {
            if (background_only && code[i] != 0x37200101) continue;
            const auto record = [&](Site s, size_t before, size_t after,
                                     std::initializer_list<uint64_t> hashes) {
                if (i < before || after >= code.size() - i) return;
                const auto h = fingerprint(code.subspan(i - before, before + after + 1), s >= Icon);
                if (std::ranges::find(hashes, h) == hashes.end()) return;
                const uintptr_t pc = base + i * 4;
                if ((s >= Item0 && s <= Item5) || (s >= Owner0 && s <= Owner2)
                    || s == ThumbCall0 || s == ThumbCall1) {
                    const bool menu = s >= Item0 && s <= Item5;
                    const auto dest = menu ? Dark : s <= Owner2 ? Owner : Gesture;
                    const auto &target = results[dest];
                    const auto call = menu ? i + 1 : i - 1;
                    if (target.status != MatchStatus::unique || (code[call] >> 26) != 0x25 ||
                        home_native_dock::call_target(base + 4 * call, code[call])
                            != target.offset - (menu ? 56 : 12)) return;
                }
                results[s].add(pc);
            };
            if (!callers) {
                switch (code[i]) {
                    case 0xf81f83a1:
                        record(Columns, 3, 27, {0x4aabeccb6f1ef3beULL, 0x67e880cc51b573beULL});
                        break;
                    case 0xb800f040:
                        record(Clear, 9, 23, {0xd934db9485142d26ULL});
                        break;
                    case 0xaa1d03ef:
                        record(Dark, 14, 2, {0x50375d5ab967bdbdULL});
                        record(Style, 20, 2, {0x4ce216d0f5d191a7ULL, 0x6de0a91dccde51a7ULL, 0xb8d921a781d711a7ULL});
                        record(Icon, 20, 3, {0x823f804d6b3df337ULL, 0xb8199f24bc21d4d0ULL,
                            0xdfec774ba48d43e2ULL /* 8.01.03.1383 */});
                        record(Surface, 20, 3, {0xa7f80ecc70752fccULL, 0xbdc23e0bfbc602bfULL,
                            0x48ebf42f8e03f16bULL /* 8.01.03.1383 */});
                        break;
                    case 0xfc1d83a0:
                        record(Owner, 3, 18, {0x682489b5dfb68a70ULL, 0xf976765c2bef7d7bULL});
                        record(Gesture, 3, 20, {0x345e4aba8623b1ceULL, 0x58c06177242571ceULL,
                            0xe52d3e182f38f4a4ULL /* 8.01.03.1383 */});
                        break;
                    case 0xaa0003e1:
                        record(Window, 14, 8, {0xa68d8f090d1fd9c3ULL});
                        break;
                    case 0xfc007000:
                        record(Initial, 10, 11, {0x4176a43c05d68d9ULL, 0x5324a7c0fd550552ULL});
                        record(State, 7, 21, {0x872123005ce2eb89ULL});
                        break;
                    case 0x4ea01c02:
                        record(Drag, 16, 14, {0xcd54821ea5185dbaULL});
                        break;
                    case 0xfc1583a0:
                        record(Thumbnail, 13, 16, {0xbd7d899d9ea12112ULL, 0xff3bff365b04bd32ULL,
                            0xf58b390f22db8df2ULL /* 8.01.03.1383 */});
                        break;
                    case 0xfc1e83a0:
                        record(Anim, 12, 13, {0x6fb4cfd95a7d8a26ULL,
                            0x431364583851b05fULL /* 8.01.03.1383 */});
                        break;
                    case 0xfc1d03a0:
                        record(Stacked, 10, 11, {0xa1b384083aeb334ULL, 0x17e9bb3fb470755cULL});
                        break;
                    case 0x37200101:
                        record(Background, 14, 11, {0x2d900dda3a584f1bULL, 0x702719852c258f1bULL, 0x7ec402bc9da5cf1bULL,
                            0x9b17a4f9adfc277fULL /* 8.01.03.1383 */});
                        break;
                    case 0xf85f83a1:
                        record(Endpoints, 20, 12, {0x359805e8b4a16c0fULL, 0x93ede1cbc9d5c07bULL,
                            0x8fe15a89b8535aeaULL /* 8.01.03.1383 */});
                        break;
                    case 0xb800b040:
                        record(Divider, 20, 12, {0x5022ee0fef2f87fdULL, 0xd9b2279fd8cfb88eULL});
                        // 8.01.03.1383: the store is only 0x44 bytes into its page.
                        // Match from the page start through _buildGridEdge's RET
                        // even when the observer sees this page as a separate mapping.
                        record(Divider, 17, 13, {0x849f25c9a3a9f035ULL});
                        break;
                    case 0xb800b060:
                        record(Wrap, 20, 12, {0xb577417055c1f15ULL, 0x16215d3b85ff6024ULL,
                            0xef51c896432d7c1eULL /* 8.01.03.1383 */});
                        break;
                }
            } else {
                switch (code[i]) {
                    case 0xaa0203e1:
                        record(Item0, 5, 9, {0x7eae182d2932f9eULL});
                        break;
                    case 0xf85f03a1:
                        record(Item1, 13, 9, {0x98ef26fcd620d696ULL});
                        record(Item2, 13, 9, {0x1c84cb1f1b21642ULL, 0x1e3633355089f502ULL, 0x223bb33552ae2ae2ULL,
                            0xbdd04cb1b7f2e242ULL /* 8.01.03.1383 */});
                        record(Item3, 13, 9, {0x70a2331a69e91ff4ULL,
                            0x6ce0f5ccd9f3dff4ULL /* 8.01.03.1383 */});
                        record(Item4, 13, 9, {0x1885ac58452a7ff4ULL,
                            0x63a23318e23d9ff4ULL /* 8.01.03.1383 */});
                        record(Item5, 13, 9, {0xb85ac3b8d7efff4ULL, 0xd6a23319e7121ff4ULL});
                        break;
                    case 0xaa1603e0:
                        record(Owner0, 11, 3, {0xcda00e8cdbbc0776ULL});
                        record(Owner1, 11, 3, {0x8bf7e8af8fc85d96ULL});
                        record(Owner2, 11, 3, {0xb2d2d5bd5f5b76b5ULL});
                        break;
                    case 0xaa0003e5:
                        record(ThumbCall0, 10, 8, {0x4f98b1bee6c29a3aULL,
                            0xa29b480113a48268ULL /* 8.01.03.1383 */});
                        record(ThumbCall1, 10, 8, {0x747f4aaa8217343aULL,
                            0xf5d1322c2d72a6e8ULL /* 8.01.03.1383 */});
                        break;
                }
            }
        }
    }
    MatchStatus status(std::initializer_list<Site> sites) const {
        auto status = MatchStatus::unique;
        for (auto s : sites) {
            if (results[s].status == MatchStatus::ambiguous) return MatchStatus::ambiguous;
            if (results[s].status == MatchStatus::missing) status = MatchStatus::missing;
        }
        return status;
    }
    MatchStatus edges(ObjectLayout abi) const {
        if (abi == ObjectLayout::unknown) return MatchStatus::missing;
        return status({Endpoints, Divider, Wrap});
    }
    MatchStatus color() const { return status({Dark, Item0, Item1, Item2, Item3, Item4, Item5}); }
    MatchStatus radius() const { return status({Thumbnail, Anim, Stacked, Gesture, ThumbCall0, ThumbCall1}); }
    MatchStatus folder() const { return status({Owner, Window, Owner0, Style, Initial}); }
    MatchStatus recents() const { return status({Owner, Window, Owner1, Owner2, State, Drag}); }
};

// All of these branches must describe the same Dock. Record the material
// family from its constructor and parameter writers, independently of RVAs.
enum class DockFamily { legacy, r8583, r8593, r9239, r338, r8_01_03_1383, count };
struct DockSites {
    Result support, capability, layout, offset, position;
    struct Material { Result strategy, glass, advanced, padding; };
    std::array<Material, static_cast<size_t>(DockFamily::count)> families{};
    bool release8_01_03_1383 = false;
    bool shifted = false;
    bool shifted_offset = false;
    void collect(std::span<const uint32_t> code, uintptr_t base) {
        using namespace home_native_dock;
        for (size_t i = 0; i < code.size(); ++i) {
            const auto at = code.subspan(i);
            const auto pc = base + 4 * i;
            if (code[i] == kGateShape[0] && (matches(at, kGateShape) ||
                matches(at, kRelease338GateShape) || matches(at, kRelease8_01_03_1383GateShape))) {
                release8_01_03_1383 = matches(at, kRelease8_01_03_1383GateShape);
                shifted = !release8_01_03_1383 && at[2] == kRelease338GateShape[2];
                capability.add(pc);
            }
            if (code[i] == kNewSupportShape[0] || code[i] == kNewerSupportShape[0] ||
                code[i] == kRelease8583SupportShape[0]) {
                if (matches(at, kNewSupportShape) || matches(at, kNewerSupportShape) ||
                    matches(at, kRelease8583SupportShape)) {
                    support.add(pc);
                }
            }
            if ((code[i] >> 26) == 0x25 && at.size() >= 6) {
                if (matches(at, kNoLabelLayoutShape)) layout.add(pc + 4);
                if (matches(at, kNoLabelOffsetShape) || matches(at, kRelease338NoLabelOffsetShape)) {
                    shifted_offset = matches(at, kRelease338NoLabelOffsetShape);
                    offset.add(pc + 4);
                }
                if (matches(at, kNoLabelPositionShape)) position.add(pc + 4);
            }
            if (code[i] != 0xa9bf79fd) continue;
            const auto family = [&](DockFamily kind, const auto &strategy, const auto &glass,
                                    const auto &advanced, const auto &padding) {
                auto &f = families[static_cast<size_t>(kind)];
                if (matches(at, strategy)) f.strategy.add(pc);
                if (matches(at, glass)) f.glass.add(pc);
                if (matches(at, advanced)) f.advanced.add(pc);
                if (matches(at, padding)) f.padding.add(pc);
            };
            family(DockFamily::legacy, kStrategyShape, kGlassRadiusShape, kAdvancedRadiusShape, kPaddingShape);
            family(DockFamily::r8583, kRelease8583StrategyShape, kRelease8583GlassRadiusShape,
                   kRelease8583AdvancedRadiusShape, kRelease8583PaddingShape);
            family(DockFamily::r8593, kRelease8593StrategyShape, kRelease8593GlassRadiusShape,
                   kRelease8593AdvancedRadiusShape, kRelease8583PaddingShape);
            family(DockFamily::r9239, kRelease9239StrategyShape, kRelease9239GlassRadiusShape,
                   kRelease9239AdvancedRadiusShape, kRelease9239PaddingShape);
            family(DockFamily::r338, kRelease338StrategyShape, kRelease338GlassRadiusShape,
                   kRelease338AdvancedRadiusShape, kRelease338PaddingShape);
            family(DockFamily::r8_01_03_1383, kRelease8_01_03_1383StrategyShape,
                   kRelease8_01_03_1383GlassRadiusShape, kRelease8_01_03_1383AdvancedRadiusShape,
                   kRelease8_01_03_1383PaddingShape);
        }
    }
    Result family() const {
        Result selected;
        for (size_t i = 0; i < families.size(); ++i) {
            const auto &f = families[i];
            if ((i == static_cast<size_t>(DockFamily::r8_01_03_1383)) != release8_01_03_1383) continue;
            if ((i == static_cast<size_t>(DockFamily::r338)) != shifted) continue;
            if (f.strategy.status == MatchStatus::missing || f.glass.status == MatchStatus::missing ||
                f.advanced.status == MatchStatus::missing || f.padding.status == MatchStatus::missing) continue;
            if (f.strategy.status != MatchStatus::unique || f.glass.status != MatchStatus::unique ||
                f.advanced.status != MatchStatus::unique || f.padding.status != MatchStatus::unique)
                return {0, MatchStatus::ambiguous};
            selected.add(i);
        }
        return selected;
    }
    MatchStatus status(const Result &background) const {
        auto result = MatchStatus::unique;
        for (auto s : {support.status, capability.status, layout.status, offset.status,
                       position.status, background.status}) {
            if (s == MatchStatus::ambiguous) return s;
            if (s == MatchStatus::missing) result = s;
        }
        if (result == MatchStatus::unique && shifted != shifted_offset) return MatchStatus::missing;
        return result;
    }
};
} // namespace home_compatibility
