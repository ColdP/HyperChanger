// SPDX-License-Identifier: AGPL-3.0-or-later
#pragma once

#include <cstdint>
#include <cstddef>

namespace hc::gallery {

inline constexpr uint32_t kGalleryConfigMagic = 0x48474348u;  // "HGCH"
inline constexpr uint32_t kGalleryConfigVersion = 1u;

// Bitflags for GalleryConfig::flags
inline constexpr uint64_t kFlagEnabled                  = 1ull << 0;
inline constexpr uint64_t kFlagTopBarFloatingPills      = 1ull << 1;
inline constexpr uint64_t kFlagTopBarCenterTitle        = 1ull << 2;
inline constexpr uint64_t kFlagTopBarMoreReplacesMotion = 1ull << 3;
inline constexpr uint64_t kFlagTopBarPillBorder         = 1ull << 4;
inline constexpr uint64_t kFlagBottomBarSplitLayout     = 1ull << 5;
inline constexpr uint64_t kFlagBottomBarReorderItems    = 1ull << 6;
inline constexpr uint64_t kFlagBottomBarHideLabels      = 1ull << 7;
inline constexpr uint64_t kFlagBottomBarCustomIcons     = 1ull << 8;
inline constexpr uint64_t kFlagBottomBarRedFavorite     = 1ull << 9;
inline constexpr uint64_t kFlagBottomBarShowInfoButton  = 1ull << 10;
inline constexpr uint64_t kFlagInfoSheetEnabled         = 1ull << 11;
inline constexpr uint64_t kFlagInfoSheetShowAdjust      = 1ull << 12;
inline constexpr uint64_t kFlagInfoSheetShowBadges      = 1ull << 13;
inline constexpr uint64_t kFlagInfoSheetShowExif        = 1ull << 14;
inline constexpr uint64_t kFlagInfoSheetShowLocation    = 1ull << 15;
inline constexpr uint64_t kFlagInfoSheetShowFilePath    = 1ull << 16;
inline constexpr uint64_t kFlagInfoSheetShowSyncBadge   = 1ull << 17;
inline constexpr uint64_t kFlagInfoSheetCompactMode     = 1ull << 18;
inline constexpr uint64_t kFlagBottomBarUseFlatPills    = 1ull << 19;

// Dynamic / Motion Photo top-left badge click behavior
inline constexpr uint32_t kBadgeClickPlayMotion = 0u;
inline constexpr uint32_t kBadgeClickOriginal   = 1u;
inline constexpr uint32_t kBadgeClickDisabled   = 2u;

// Fixed binary ABI matching Kotlin GalleryNativeTransport.encodeConfig (little-endian, 96 bytes).
struct alignas(8) GalleryConfig {
    uint32_t magic;
    uint32_t version;
    uint64_t flags;
    uint32_t badge_click_mode;
    uint32_t reserved_u32;
    double top_bar_pill_radius;          // dp, default 20.0
    double top_bar_pill_opacity;         // 0.15..1.0, default 0.78
    double bottom_bar_icon_size;         // dp, default 24.0
    double bottom_bar_label_size;        // dp, default 11.0
    double bottom_bar_pill_gap;          // dp, default 12.0
    double bottom_bar_horiz_padding;     // dp, default 16.0
    double info_sheet_corner_radius;     // dp, default 24.0
    double info_sheet_opacity;           // 0.60..1.0, default 0.94
    uint64_t checksum;                   // FNV-1a 64-bit over preceding bytes
};

static_assert(sizeof(GalleryConfig) == 96, "GalleryConfig binary ABI must remain 96 bytes");
static_assert(offsetof(GalleryConfig, flags) == 8);
static_assert(offsetof(GalleryConfig, badge_click_mode) == 16);
static_assert(offsetof(GalleryConfig, top_bar_pill_radius) == 24);
static_assert(offsetof(GalleryConfig, top_bar_pill_opacity) == 32);
static_assert(offsetof(GalleryConfig, bottom_bar_icon_size) == 40);
static_assert(offsetof(GalleryConfig, bottom_bar_label_size) == 48);
static_assert(offsetof(GalleryConfig, bottom_bar_pill_gap) == 56);
static_assert(offsetof(GalleryConfig, bottom_bar_horiz_padding) == 64);
static_assert(offsetof(GalleryConfig, info_sheet_corner_radius) == 72);
static_assert(offsetof(GalleryConfig, info_sheet_opacity) == 80);
static_assert(offsetof(GalleryConfig, checksum) == 88);

inline uint64_t compute_config_checksum(const GalleryConfig& cfg) {
    const auto* bytes = reinterpret_cast<const uint8_t*>(&cfg);
    constexpr size_t kLen = offsetof(GalleryConfig, checksum);
    uint64_t h = 0xcbf29ce484222325ull;
    for (size_t i = 0; i < kLen; ++i) {
        h ^= static_cast<uint64_t>(bytes[i]);
        h *= 0x100000001b3ull;
    }
    return h;
}

inline GalleryConfig default_disabled_config() {
    GalleryConfig cfg{};
    cfg.magic = kGalleryConfigMagic;
    cfg.version = kGalleryConfigVersion;
    cfg.flags = 0ull;
    cfg.badge_click_mode = kBadgeClickPlayMotion;
    cfg.reserved_u32 = 0u;
    cfg.top_bar_pill_radius = 20.0;
    cfg.top_bar_pill_opacity = 0.78;
    cfg.bottom_bar_icon_size = 24.0;
    cfg.bottom_bar_label_size = 11.0;
    cfg.bottom_bar_pill_gap = 12.0;
    cfg.bottom_bar_horiz_padding = 16.0;
    cfg.info_sheet_corner_radius = 24.0;
    cfg.info_sheet_opacity = 0.94;
    cfg.checksum = compute_config_checksum(cfg);
    return cfg;
}

inline bool validate_gallery_config(const GalleryConfig& cfg) {
    if (cfg.magic != kGalleryConfigMagic || cfg.version != kGalleryConfigVersion) {
        return false;
    }
    return cfg.checksum == compute_config_checksum(cfg);
}

}  // namespace hc::gallery
