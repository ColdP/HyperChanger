// SPDX-License-Identifier: AGPL-3.0-or-later
// Native ARM64 hook installer & config observer for com.miui.gallery 5.4.3.12-1116-cn.
#include "targets/gallery/gallery_config.h"
#include "targets/gallery/gallery_photo_info.h"
#include "module_safety.h"

#include <android/log.h>
#include <elf.h>
#include <fcntl.h>
#include <link.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <string_view>
#include <thread>
#include <vector>

extern "C" {
hc::gallery::GalleryConfig g_gallery_config = hc::gallery::default_disabled_config();
uintptr_t g_gallery_libapp_base = 0;

// ARM64 hook leaves implemented in gallery_hooks_arm64.S
void gallery_hook_icon_delete();
void gallery_hook_icon_edit();
void gallery_hook_icon_favorite();
void gallery_hook_icon_more();
void gallery_hook_icon_share();
void gallery_hook_icon_details();
void gallery_hook_icon_favorite_fill();
void gallery_hook_color_favorite_fill();
void gallery_hook_icon_size();
void gallery_hook_topbar_skip_motion();
void gallery_hook_topbar_force_more();
void gallery_hook_topbar_empty_bar();
void gallery_hook_topbar_title_column();
void gallery_hook_topbar_back_pill();
void gallery_hook_topbar_rotate_pill();
void gallery_hook_topbar_more_pill();
void gallery_hook_capsule_can_click();
void gallery_hook_capsule_motion_arrow();
void gallery_hook_capsule_on_tap_motion();
void gallery_hook_menu_publish();
void gallery_hook_bottom_bar_build();
void gallery_hook_bottom_bar_item_tap();
void gallery_hook_detail_jump();

// Pure read-only C++ helper invoked from gallery_hook_menu_publish (ARM64) to plan the
// reordered barMenu compressed-pointer array without allocating Dart objects.
// Returns count of items written to out_items (0 = keep original barMenu unchanged).
uint64_t gallery_plan_reordered_bar_menu(
    uint64_t bar_list_tagged,
    uint64_t more_list_tagged,
    uint64_t heap_base_shifted,
    uint32_t send_type_comp,
    uint32_t fav_type_comp,
    uint32_t details_type_comp,
    uint32_t edit_type_comp,
    uint32_t edit_video_type_comp,
    uint32_t delete_type_comp,
    uint32_t more_type_comp,
    uint32_t* out_items,
    uint32_t max_out);
}

namespace hc::gallery {
namespace {

constexpr const char* kLogTag = "HyperChangerGallery";
constexpr uint8_t kExpectedBuildId[16] = {
    0x4f, 0x1b, 0xda, 0xed, 0x4e, 0x0c, 0x7f, 0x15,
    0xe1, 0x0c, 0xe6, 0xb6, 0xe3, 0x7b, 0x6e, 0xc9,
};

struct PatchSite {
    const char* name;
    uintptr_t rva;
    void (*target)();
    uint8_t expected[20];
    uint32_t original_insn = 0;
    bool patched = false;
};

// All 23 verified single-instruction B patch sites in libapp.so (5.4.3.12-1116-cn).
PatchSite kPatchSites[] = {
    {"ICON_DELETE",           0x1250b24, gallery_hook_icon_delete,
     {0xfd, 0x79, 0xbf, 0xa9, 0xfd, 0x03, 0x0f, 0xaa, 0x40, 0x43, 0x0b, 0x94, 0xe1, 0x02, 0x80, 0xd2, 0xe1, 0x01, 0xa0, 0xf2}},
    {"ICON_EDIT",             0x1250b48, gallery_hook_icon_edit,
     {0xfd, 0x79, 0xbf, 0xa9, 0xfd, 0x03, 0x0f, 0xaa, 0x37, 0x43, 0x0b, 0x94, 0x41, 0x03, 0x80, 0xd2, 0xe1, 0x01, 0xa0, 0xf2}},
    {"ICON_FAVORITE",         0x1250b90, gallery_hook_icon_favorite,
     {0xfd, 0x79, 0xbf, 0xa9, 0xfd, 0x03, 0x0f, 0xaa, 0x25, 0x43, 0x0b, 0x94, 0xc1, 0x03, 0x80, 0xd2, 0xe1, 0x01, 0xa0, 0xf2}},
    {"ICON_MORE",             0x1250bb4, gallery_hook_icon_more,
     {0xfd, 0x79, 0xbf, 0xa9, 0xfd, 0x03, 0x0f, 0xaa, 0x1c, 0x43, 0x0b, 0x94, 0xa1, 0x04, 0x80, 0xd2, 0xe1, 0x01, 0xa0, 0xf2}},
    {"ICON_SHARE",            0x1250c5c, gallery_hook_icon_share,
     {0xfd, 0x79, 0xbf, 0xa9, 0xfd, 0x03, 0x0f, 0xaa, 0xf2, 0x42, 0x0b, 0x94, 0x61, 0x03, 0x80, 0xd2, 0xe1, 0x01, 0xa0, 0xf2}},
    {"ICON_DETAILS",          0x12504b8, gallery_hook_icon_details,
     {0xfd, 0x79, 0xbf, 0xa9, 0xfd, 0x03, 0x0f, 0xaa, 0xef, 0x21, 0x00, 0xd1, 0xe0, 0x03, 0x01, 0xaa, 0xe1, 0x03, 0x02, 0xaa}},
    {"ICON_FAVORITE_FILL",    0x0d7a414, gallery_hook_icon_favorite_fill,
     {0xfd, 0x79, 0xbf, 0xa9, 0xfd, 0x03, 0x0f, 0xaa, 0x04, 0x9d, 0x1e, 0x94, 0x61, 0x07, 0x80, 0xd2, 0xe1, 0x01, 0xa0, 0xf2}},
    {"COLOR_FAVORITE_FILL",   0x0d7a3f0, gallery_hook_color_favorite_fill,
     {0x22, 0x70, 0x40, 0xb8, 0x42, 0x80, 0x1c, 0x8b, 0x82, 0x00, 0x20, 0x37, 0x60, 0xf3, 0x41, 0x91, 0x00, 0x68, 0x41, 0xf9}},
    {"ICON_SIZE_SITE",        0x0d79f58, gallery_hook_icon_size,
     {0x01, 0xb0, 0x00, 0xb8, 0x00, 0x90, 0x67, 0x1e, 0x00, 0xf0, 0x00, 0xfc, 0xef, 0x03, 0x1d, 0xaa, 0xfd, 0x79, 0xc1, 0xa8}},
    {"TOPBAR_SKIP_MOTION",    0x0dacdc4, gallery_hook_topbar_skip_motion,
     {0xe0, 0x05, 0x20, 0x36, 0xa3, 0x83, 0x5e, 0xf8, 0xf1, 0x22, 0x80, 0xd2, 0x61, 0x68, 0x71, 0xb8, 0x21, 0x80, 0x1c, 0x8b}},
    {"TOPBAR_FORCE_MORE",     0x0dad044, gallery_hook_topbar_force_more,
     {0x60, 0x0b, 0x20, 0x37, 0xa1, 0x03, 0x5f, 0xf8, 0x0c, 0x2b, 0xe8, 0x97, 0x01, 0x70, 0x40, 0xb8, 0x21, 0x80, 0x1c, 0x8b}},
    {"TOPBAR_EMPTY_BAR",      0x0dad0c8, gallery_hook_topbar_empty_bar,
     {0xa1, 0x83, 0x5f, 0xf8, 0xb3, 0x33, 0xff, 0x97, 0xa1, 0x83, 0x5f, 0xf8, 0xa0, 0x03, 0x1f, 0xf8, 0x1c, 0x33, 0xff, 0x97}},
    {"TOPBAR_TITLE_COLUMN",   0x0dac9c4, gallery_hook_topbar_title_column,
     {0x72, 0x6a, 0x18, 0x94, 0xe1, 0x03, 0x00, 0xaa, 0x60, 0x4b, 0x70, 0xf9, 0xa1, 0x03, 0x1e, 0xf8, 0x20, 0xf0, 0x00, 0xb8}},
    {"TOPBAR_BACK_PILL",      0x0dafde4, gallery_hook_topbar_back_pill,
     {0xef, 0x03, 0x1d, 0xaa, 0xfd, 0x79, 0xc1, 0xa8, 0xc0, 0x03, 0x5f, 0xd6, 0xfd, 0x79, 0xbf, 0xa9, 0xfd, 0x03, 0x0f, 0xaa}},
    {"TOPBAR_ROTATE_PILL",    0x0dad7c0, gallery_hook_topbar_rotate_pill,
     {0xa0, 0x83, 0x5f, 0xf8, 0xef, 0x03, 0x1d, 0xaa, 0xfd, 0x79, 0xc1, 0xa8, 0xc0, 0x03, 0x5f, 0xd6, 0xfd, 0x79, 0xbf, 0xa9}},
    {"TOPBAR_MORE_PILL",      0x0dad4b4, gallery_hook_topbar_more_pill,
     {0x02, 0x00, 0x00, 0x14, 0xa2, 0x03, 0x5c, 0xf8, 0xe0, 0x03, 0x02, 0xaa, 0xef, 0x03, 0x1d, 0xaa, 0xfd, 0x79, 0xc1, 0xa8}},
    {"CAPSULE_CAN_CLICK",     0x1136978, gallery_hook_capsule_can_click,
     {0xfd, 0x79, 0xbf, 0xa9, 0xfd, 0x03, 0x0f, 0xaa, 0xef, 0x41, 0x00, 0xd1, 0xe0, 0x03, 0x01, 0xaa, 0xa2, 0x83, 0x1f, 0xf8}},
    {"CAPSULE_MOTION_ARROW",  0x1136558, gallery_hook_capsule_motion_arrow,
     {0xa0, 0x02, 0x20, 0x37, 0xa2, 0x03, 0x5f, 0xf8, 0x40, 0x70, 0x41, 0xb8, 0x00, 0x80, 0x1c, 0x8b, 0x1f, 0x00, 0x16, 0x6b}},
    {"CAPSULE_ON_TAP_MOTION", 0x15a3edc, gallery_hook_capsule_on_tap_motion,
     {0xe1, 0x03, 0x02, 0xaa, 0x44, 0xbf, 0xf8, 0x97, 0xe1, 0x03, 0x00, 0xaa, 0xa1, 0x83, 0x1c, 0xf8, 0xe7, 0xf6, 0xf7, 0x97}},
    {"MENU_MANAGER_PUBLISH",  0x13d5e78, gallery_hook_menu_publish,
     {0xa0, 0x03, 0x5f, 0xf8, 0x01, 0x30, 0x42, 0xb8, 0x21, 0x80, 0x1c, 0x8b, 0x70, 0x87, 0x40, 0x91, 0x10, 0x26, 0x42, 0xf9}},
    {"BOTTOM_BAR_BUILD_EHB",  0x0d79244, gallery_hook_bottom_bar_build,
     {0x59, 0xef, 0x1d, 0x94, 0xe3, 0x03, 0x00, 0xaa, 0xa0, 0x83, 0x5c, 0xf8, 0xa3, 0x03, 0x18, 0xf8, 0x60, 0xb0, 0x00, 0xb8}},
    {"BOTTOM_BAR_ITEM_TAP",   0x0d7c3a4, gallery_hook_bottom_bar_item_tap,
     {0xfd, 0x79, 0xbf, 0xa9, 0xfd, 0x03, 0x0f, 0xaa, 0xef, 0x61, 0x00, 0xd1, 0xa1, 0x83, 0x1f, 0xf8, 0xa2, 0x03, 0x1f, 0xf8}},
    {"DETAIL_JUMP_ACTIVITY",  0x14b057c, gallery_hook_detail_jump,
     {0xfd, 0x79, 0xbf, 0xa9, 0xfd, 0x03, 0x0f, 0xaa, 0xef, 0xa1, 0x00, 0xd1, 0xb6, 0x83, 0x1f, 0xf8, 0xa1, 0x03, 0x1f, 0xf8}},
};

std::mutex g_hook_mutex;
std::atomic<bool> g_observer_started{false};
bool g_hooks_installed = false;
void* g_island_page = nullptr;
size_t g_island_size = 0;

struct FoundLibApp {
    uintptr_t base = 0;
    bool build_id_ok = false;
};

int phdr_callback(struct dl_phdr_info* info, size_t, void* data) {
    if (info == nullptr || info->dlpi_name == nullptr) return 0;
    std::string_view name(info->dlpi_name);
    if (!name.ends_with("/libapp.so") && name != "libapp.so") return 0;
    if (name.find("gallery") == std::string_view::npos &&
        name.find("data/app") == std::string_view::npos &&
        name.find("product/priv-app") == std::string_view::npos &&
        name.find("system_ext/priv-app") == std::string_view::npos &&
        name.find("mi_ext") == std::string_view::npos) {
        // Still verify via Build ID below.
    }

    auto* out = static_cast<FoundLibApp*>(data);
    for (ElfW(Half) i = 0; i < info->dlpi_phnum; ++i) {
        const auto& ph = info->dlpi_phdr[i];
        if (ph.p_type != PT_NOTE) continue;
        const auto* note = reinterpret_cast<const uint8_t*>(info->dlpi_addr + ph.p_vaddr);
        size_t off = 0;
        while (off + sizeof(ElfW(Nhdr)) <= ph.p_memsz) {
            ElfW(Nhdr) nh{};
            std::memcpy(&nh, note + off, sizeof(nh));
            const size_t name_off = off + sizeof(nh);
            const size_t desc_off = name_off + ((nh.n_namesz + 3u) & ~size_t(3u));
            const size_t next_off = desc_off + ((nh.n_descsz + 3u) & ~size_t(3u));
            if (next_off > ph.p_memsz) break;
            if (nh.n_type == NT_GNU_BUILD_ID && nh.n_namesz == 4u &&
                nh.n_descsz == sizeof(kExpectedBuildId) &&
                std::memcmp(note + name_off, "GNU\0", 4u) == 0 &&
                std::memcmp(note + desc_off, kExpectedBuildId, sizeof(kExpectedBuildId)) == 0) {
                out->base = static_cast<uintptr_t>(info->dlpi_addr);
                out->build_id_ok = true;
                return 1;
            }
            off = next_off;
        }
    }
    return 0;
}

bool make_page_rw(uintptr_t addr, size_t len) {
    const size_t ps = static_cast<size_t>(sysconf(_SC_PAGESIZE));
    const uintptr_t start = addr & ~(ps - 1u);
    const uintptr_t end = (addr + len + ps - 1u) & ~(ps - 1u);
    return mprotect(reinterpret_cast<void*>(start), end - start, PROT_READ | PROT_WRITE | PROT_EXEC) == 0;
}

void restore_page_rx(uintptr_t addr, size_t len) {
    const size_t ps = static_cast<size_t>(sysconf(_SC_PAGESIZE));
    const uintptr_t start = addr & ~(ps - 1u);
    const uintptr_t end = (addr + len + ps - 1u) & ~(ps - 1u);
    mprotect(reinterpret_cast<void*>(start), end - start, PROT_READ | PROT_EXEC);
}

void* allocate_nearby_island(uintptr_t near_addr, size_t size) {
    const size_t ps = static_cast<size_t>(sysconf(_SC_PAGESIZE));
    const size_t alloc_sz = (size + ps - 1u) & ~(ps - 1u);
    constexpr int64_t kMaxDist = 120ll * 1024 * 1024;  // Well inside ARM64 +-128 MiB B range.
    const uintptr_t base_aligned = near_addr & ~(ps - 1u);

    for (int64_t step = 0x200000; step < kMaxDist; step += 0x200000) {
        for (int dir : {-1, 1}) {
            const int64_t candidate = static_cast<int64_t>(base_aligned) + dir * step;
            if (candidate < 0x10000000ll) continue;
            void* p = mmap(reinterpret_cast<void*>(static_cast<uintptr_t>(candidate)),
                           alloc_sz, PROT_READ | PROT_WRITE,
                           MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
            if (p == MAP_FAILED) continue;
            const int64_t diff = static_cast<int64_t>(reinterpret_cast<uintptr_t>(p)) -
                                 static_cast<int64_t>(near_addr);
            if (diff >= -kMaxDist && diff <= kMaxDist) {
                g_island_size = alloc_sz;
                return p;
            }
            munmap(p, alloc_sz);
        }
    }
    return nullptr;
}

bool encode_arm64_b(uintptr_t from, uintptr_t to, uint32_t& insn_out) {
    const int64_t delta = static_cast<int64_t>(to) - static_cast<int64_t>(from);
    if ((delta & 3) != 0) return false;
    const int64_t imm26 = delta >> 2;
    if (imm26 < -(1ll << 25) || imm26 >= (1ll << 25)) return false;
    insn_out = 0x14000000u | (static_cast<uint32_t>(imm26) & 0x03FFFFFFu);
    return true;
}

bool write_insn_atomic(uintptr_t addr, uint32_t insn) {
    if (!make_page_rw(addr, 4u)) return false;
    __atomic_store_n(reinterpret_cast<uint32_t*>(addr), insn, __ATOMIC_RELEASE);
    __builtin___clear_cache(reinterpret_cast<char*>(addr), reinterpret_cast<char*>(addr + 4u));
    restore_page_rx(addr, 4u);
    return true;
}

void uninstall_all_patches_locked() {
    if (!g_hooks_installed || g_gallery_libapp_base == 0) return;
    for (auto& site : kPatchSites) {
        if (!site.patched) continue;
        write_insn_atomic(g_gallery_libapp_base + site.rva, site.original_insn);
        site.patched = false;
    }
    g_hooks_installed = false;
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "All libapp.so patches cleanly rolled back");
}

bool install_all_patches_locked() {
    if (g_hooks_installed) return true;
    FoundLibApp found{};
    dl_iterate_phdr(phdr_callback, &found);
    if (!found.build_id_ok || found.base == 0) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag,
                            "libapp.so not loaded or Build ID mismatch (expected Gallery 5.4.3.12-1116-cn)");
        return false;
    }

    // 1. Verify ALL 21 instruction signatures before patching a single byte.
    for (auto& site : kPatchSites) {
        const auto* live = reinterpret_cast<const uint8_t*>(found.base + site.rva);
        if (std::memcmp(live, site.expected, sizeof(site.expected)) != 0) {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag,
                                "Signature mismatch at %s (rva=0x%zx); aborting patch install",
                                site.name, static_cast<size_t>(site.rva));
            return false;
        }
        std::memcpy(&site.original_insn, live, sizeof(uint32_t));
    }

    // 2. Allocate nearby trampoline island (16 bytes per site: ldr x16, #8; br x16; .quad target).
    constexpr size_t kSiteCount = sizeof(kPatchSites) / sizeof(kPatchSites[0]);
    if (g_island_page == nullptr) {
        g_island_page = allocate_nearby_island(found.base + 0x1000000u, kSiteCount * 16u);
        if (g_island_page == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Failed to allocate nearby ARM64 code island");
            return false;
        }
    }

    if (mprotect(g_island_page, g_island_size, PROT_READ | PROT_WRITE) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "mprotect RW on island failed");
        return false;
    }

    auto* island_bytes = static_cast<uint8_t*>(g_island_page);
    uint32_t branch_insns[kSiteCount]{};
    for (size_t i = 0; i < kSiteCount; ++i) {
        const uintptr_t stub_addr = reinterpret_cast<uintptr_t>(island_bytes + i * 16u);
        const uint32_t ldr_x16 = 0x58000050u;  // ldr x16, .+8
        const uint32_t br_x16  = 0xd61f0200u;  // br x16
        const uint64_t dst = reinterpret_cast<uint64_t>(kPatchSites[i].target);
        std::memcpy(island_bytes + i * 16u + 0u, &ldr_x16, 4u);
        std::memcpy(island_bytes + i * 16u + 4u, &br_x16, 4u);
        std::memcpy(island_bytes + i * 16u + 8u, &dst, 8u);

        if (!encode_arm64_b(found.base + kPatchSites[i].rva, stub_addr, branch_insns[i])) {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag,
                                "Branch out of range for %s", kPatchSites[i].name);
            return false;
        }
    }

    __builtin___clear_cache(reinterpret_cast<char*>(g_island_page),
                            reinterpret_cast<char*>(island_bytes + kSiteCount * 16u));
    if (mprotect(g_island_page, g_island_size, PROT_READ | PROT_EXEC) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "mprotect RX on island failed");
        return false;
    }

    // 3. Publish base BEFORE arming first branch so trampolines always see valid base.
    g_gallery_libapp_base = found.base;
    __atomic_thread_fence(__ATOMIC_RELEASE);

    for (size_t i = 0; i < kSiteCount; ++i) {
        if (!write_insn_atomic(found.base + kPatchSites[i].rva, branch_insns[i])) {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag,
                                "Failed writing patch for %s; rolling back", kPatchSites[i].name);
            uninstall_all_patches_locked();
            return false;
        }
        kPatchSites[i].patched = true;
    }

    g_hooks_installed = true;
    __android_log_print(ANDROID_LOG_INFO, kLogTag,
                        "Armed %zu Gallery PhotoView/PhotoInfo hooks at libapp base=0x%zx",
                        kSiteCount, static_cast<size_t>(found.base));
    return true;
}

bool read_config_file(const char* path, GalleryConfig& out) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    GalleryConfig tmp{};
    const ssize_t n = read(fd, &tmp, sizeof(tmp));
    close(fd);
    if (n != static_cast<ssize_t>(sizeof(tmp))) return false;
    if (!validate_gallery_config(tmp)) return false;
    out = tmp;
    return true;
}

void reload_config_and_sync_hooks() {
    if (!hc_native_features_allowed()) {
        std::lock_guard<std::mutex> lock(g_hook_mutex);
        g_gallery_config = default_disabled_config();
        g_gallery_photo_info.visible = 0u;
        uninstall_all_patches_locked();
        return;
    }

    const uid_t uid = getuid();
    const unsigned user_id = static_cast<unsigned>(uid / 100000u);
    char user_path[256]{};
    std::snprintf(user_path, sizeof(user_path),
                  "/data/user/%u/com.miui.gallery/files/hypergallery.bin", user_id);

    GalleryConfig loaded = default_disabled_config();
    const bool ok = read_config_file(user_path, loaded) ||
                    read_config_file("/data/adb/hypergallery.bin", loaded);

    std::lock_guard<std::mutex> lock(g_hook_mutex);
    if (ok) {
        g_gallery_config = loaded;
    } else {
        g_gallery_config = default_disabled_config();
    }

    if ((g_gallery_config.flags & kFlagEnabled) != 0) {
        install_all_patches_locked();
    } else {
        g_gallery_photo_info.visible = 0u;
        uninstall_all_patches_locked();
    }
}

void observer_loop() {
    while (true) {
        reload_config_and_sync_hooks();
        std::this_thread::sleep_for(std::chrono::milliseconds(1500));
    }
}

// Helper to read MenuItem.type compressed pointer ([item, #7]) safely.
uint32_t read_menu_item_type_comp(uint32_t item_comp, uint64_t heap_base_shifted) {
    if ((item_comp & 1u) == 0u || item_comp < 0x100u) return 0u;
    const uint64_t item_tagged = heap_base_shifted + static_cast<uint64_t>(item_comp);
    uint32_t type_comp = 0u;
    std::memcpy(&type_comp, reinterpret_cast<const void*>(item_tagged + 7u), sizeof(type_comp));
    return type_comp;
}

void read_growable_list_items(uint64_t list_tagged, uint64_t heap_base_shifted,
                              std::vector<uint32_t>& out) {
    out.clear();
    if ((list_tagged & 1u) == 0u || list_tagged < 0x10000u) return;
    uint32_t len_smi = 0u;
    uint32_t data_comp = 0u;
    std::memcpy(&len_smi, reinterpret_cast<const void*>(list_tagged + 0x0bu), sizeof(len_smi));
    std::memcpy(&data_comp, reinterpret_cast<const void*>(list_tagged + 0x0fu), sizeof(data_comp));
    const uint32_t len = len_smi >> 1;
    if (len == 0u || len > 64u || (data_comp & 1u) == 0u) return;

    const uint64_t arr_tagged = heap_base_shifted + static_cast<uint64_t>(data_comp);
    out.resize(len);
    for (uint32_t i = 0; i < len; ++i) {
        std::memcpy(&out[i], reinterpret_cast<const void*>(arr_tagged + 0x0fu + i * 4u), sizeof(uint32_t));
    }
}

}  // namespace

void start_gallery_hooks() {
    reload_config_and_sync_hooks();
    if (!g_observer_started.exchange(true)) {
        std::thread(observer_loop).detach();
    }
}

void refresh_gallery_hooks_on_load() {
    reload_config_and_sync_hooks();
}

}  // namespace hc::gallery

extern "C" uint64_t gallery_plan_reordered_bar_menu(
    uint64_t bar_list_tagged,
    uint64_t more_list_tagged,
    uint64_t heap_base_shifted,
    uint32_t send_type_comp,
    uint32_t fav_type_comp,
    uint32_t details_type_comp,
    uint32_t edit_type_comp,
    uint32_t edit_video_type_comp,
    uint32_t delete_type_comp,
    uint32_t more_type_comp,
    uint32_t* out_items,
    uint32_t max_out) {
    const uint64_t flags = g_gallery_config.flags;
    if ((flags & hc::gallery::kFlagEnabled) == 0 ||
        (flags & hc::gallery::kFlagBottomBarReorderItems) == 0 ||
        out_items == nullptr || max_out < 5u) {
        return 0u;
    }

    std::vector<uint32_t> bar_items;
    std::vector<uint32_t> more_items;
    hc::gallery::read_growable_list_items(bar_list_tagged, heap_base_shifted, bar_items);
    hc::gallery::read_growable_list_items(more_list_tagged, heap_base_shifted, more_items);
    if (bar_items.empty()) return 0u;

    uint32_t item_send = 0u;
    uint32_t item_fav = 0u;
    uint32_t item_details = 0u;
    uint32_t item_edit = 0u;
    uint32_t item_delete = 0u;
    std::vector<uint32_t> extras;

    auto classify = [&](uint32_t item_comp, bool from_more) {
        const uint32_t t = hc::gallery::read_menu_item_type_comp(item_comp, heap_base_shifted);
        if (t == 0u) return;
        if (t == send_type_comp && item_send == 0u) {
            item_send = item_comp;
        } else if (t == fav_type_comp && item_fav == 0u) {
            item_fav = item_comp;
        } else if (t == details_type_comp && item_details == 0u) {
            item_details = item_comp;
        } else if ((t == edit_type_comp || t == edit_video_type_comp) && item_edit == 0u) {
            item_edit = item_comp;
        } else if (t == delete_type_comp && item_delete == 0u) {
            item_delete = item_comp;
        } else if (t == more_type_comp) {
            // Drop MORE from bottom bar when More moved to top-right.
            if ((flags & hc::gallery::kFlagTopBarMoreReplacesMotion) == 0 && !from_more) {
                extras.push_back(item_comp);
            }
        } else if (!from_more) {
            extras.push_back(item_comp);
        }
    };

    for (uint32_t it : bar_items) classify(it, false);
    for (uint32_t it : more_items) {
        const uint32_t t = hc::gallery::read_menu_item_type_comp(it, heap_base_shifted);
        if (t == details_type_comp && item_details == 0u) {
            item_details = it;
        }
    }

    // Desired layout: [SEND, FAVORITE, (DETAILS if enabled), EDIT/EDIT_VIDEO, extras..., DELETE]
    std::vector<uint32_t> result;
    result.reserve(8u);
    if (item_send != 0u) result.push_back(item_send);
    if (item_fav != 0u) result.push_back(item_fav);
    if ((flags & hc::gallery::kFlagBottomBarShowInfoButton) != 0 && item_details != 0u) {
        result.push_back(item_details);
    }
    if (item_edit != 0u) result.push_back(item_edit);
    for (uint32_t ex : extras) {
        if (result.size() + (item_delete != 0u ? 1u : 0u) < max_out) {
            result.push_back(ex);
        }
    }
    if (item_delete != 0u && result.size() < max_out) result.push_back(item_delete);

    if (result.empty()) return 0u;
    for (size_t i = 0; i < result.size(); ++i) {
        out_items[i] = result[i];
    }
    return static_cast<uint64_t>(result.size());
}
