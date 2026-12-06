// SPDX-License-Identifier: AGPL-3.0-or-later
#pragma once

#include <cstdint>

namespace hc::gallery {

inline constexpr uint32_t kInfoLineMaxChars = 160u;

struct alignas(8) Utf16Line {
    uint32_t length;       // number of UTF-16 code units (0 = empty / omit)
    uint32_t reserved;
    uint16_t chars[kInfoLineMaxChars];
};

// Fixed-offset snapshot consumed directly by gallery_hooks_arm64.S.
struct alignas(8) GalleryPhotoInfoSnapshot {
    uint32_t visible;             // +0x000: 1 when modern photo info card is shown
    uint32_t has_badges;          // +0x004: 1 when badge_text is non-empty
    int64_t photo_id;             // +0x008: photo id from argument_json
    Utf16Line date_line;          // +0x010
    Utf16Line filename_line;      // +0x158
    Utf16Line adjust_label;       // +0x2a0
    Utf16Line device_line;        // +0x3e8
    Utf16Line badge_line;         // +0x530
    Utf16Line lens_line;          // +0x678
    Utf16Line resolution_line;    // +0x7c0
    Utf16Line exif_line;          // +0x908
    Utf16Line location_line;      // +0xa50
    Utf16Line path_line;          // +0xb98
};

static_assert(sizeof(Utf16Line) == 328, "Utf16Line layout mismatch");
static_assert(offsetof(GalleryPhotoInfoSnapshot, visible) == 0x000);
static_assert(offsetof(GalleryPhotoInfoSnapshot, has_badges) == 0x004);
static_assert(offsetof(GalleryPhotoInfoSnapshot, photo_id) == 0x008);
static_assert(offsetof(GalleryPhotoInfoSnapshot, date_line) == 0x010);
static_assert(offsetof(GalleryPhotoInfoSnapshot, filename_line) == 0x158);
static_assert(offsetof(GalleryPhotoInfoSnapshot, adjust_label) == 0x2a0);
static_assert(offsetof(GalleryPhotoInfoSnapshot, device_line) == 0x3e8);
static_assert(offsetof(GalleryPhotoInfoSnapshot, badge_line) == 0x530);
static_assert(offsetof(GalleryPhotoInfoSnapshot, lens_line) == 0x678);
static_assert(offsetof(GalleryPhotoInfoSnapshot, resolution_line) == 0x7c0);
static_assert(offsetof(GalleryPhotoInfoSnapshot, exif_line) == 0x908);
static_assert(offsetof(GalleryPhotoInfoSnapshot, location_line) == 0xa50);
static_assert(offsetof(GalleryPhotoInfoSnapshot, path_line) == 0xb98);

}  // namespace hc::gallery

extern "C" {
extern hc::gallery::GalleryPhotoInfoSnapshot g_gallery_photo_info;

// Called from ARM64 hook at 0x14b057c with tagged Dart String pointer (argument_json).
// Returns 1 if the hook handled the request (toggled in-place card), 0 to fall through to
// stock PhotoDetailActivity.
uint64_t gallery_on_detail_jump_dart_str(uint64_t tagged_dart_str);

// Called from ARM64 hook when photo changes in BottomMenuBar.build; hides sheet if photo_id changed.
void gallery_photo_info_sync_photo_id(int64_t current_photo_id);
}
