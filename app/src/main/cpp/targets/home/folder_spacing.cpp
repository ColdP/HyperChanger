// SPDX-License-Identifier: AGPL-3.0-or-later
#include "folder_spacing.h"
#include "home_appearance_resolver.h"
#include "home_effects.h"
#include "home_full_glass.h"
#include "home_native_dock.h"
#include "shortcut_nomask_resolver.h"
#include "widgets/dart_profiles.h"
#include "widgets/widget_capabilities.h"
#include "nativehook/memory_io.h"
#include "nativehook/native_image.h"

#include <android/log.h>
#include "module_safety.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <bit>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <map>
#include <mutex>
#include <optional>
#include <pthread.h>
#include <string>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>
#include <vector>

void ensure_companion_libs_initialized();

extern "C" {
alignas(4) std::atomic<int32_t> folder_spacing_value{folder_spacing::kDisabledValue};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> home_icon_value{0};
void home_icon_scale();
void home_icon_scale_338();
void home_icon_scale_8_01_03_1383();
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> home_radius_value{0};
void home_thumbnail();
void home_anim();
void home_stacked();
void home_gesture();
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> home_recents_value{0};
void home_recent_state();
void home_recent_drag();
void shortcut_scene();
void shortcut_static();
void shortcut_static_338();
void shortcut_static_8_01_03_1383();
void shortcut_color();
[[gnu::visibility("hidden")]] std::atomic<uintptr_t> home_menu_callers[6]{};
[[gnu::visibility("hidden")]] std::atomic<uintptr_t> home_thumbnail_callers[2]{};
[[gnu::visibility("hidden")]] std::atomic<uintptr_t> home_blur_callers[3]{};
static_assert(sizeof(std::atomic<uintptr_t>) == 8);
[[gnu::visibility("hidden")]] std::atomic<uint32_t> shortcut_color_mode{0};
[[gnu::visibility("hidden")]] std::atomic<uint32_t> shortcut_color_hit{0};
[[gnu::visibility("hidden")]] std::atomic<int32_t> shortcut_blur{0}, shortcut_dim{100}, shortcut_glass{0};
void folder_spacing_return();
void folder_spacing_return_338();
void folder_fullscreen_blur_style();
void folder_fullscreen_blur_initial();
void folder_fullscreen_blur_owner();
void folder_fullscreen_blur_window();
void folder_edge_blur_wrap();
void folder_edge_blur_endpoints();
void folder_edge_blur_divider();
void folder_edge_blur_divider_338();
void folder_edge_blur_divider_8_01_03_1383();
void folder_edge_blur_wrap_338();
void folder_edge_blur_wrap_8_01_03_1383();
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> folder_viewport_flags{0};
[[gnu::visibility("hidden")]] std::atomic<uintptr_t> folder_edge_continuations[2]{};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> folder_fullscreen_blur{0};
[[gnu::visibility("hidden")]] alignas(4) uint32_t folder_owns_window_blur = 0; // Dart UI isolate.
void multi_split_support_return();
void widget_support_return();
void shortcut_nomask_gate();
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_nomask_model_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_nomask_pkg_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_nomask_id_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_nomask_stock_delta{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> shortcut_nomask_active_slot{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> shortcut_nomask_hit{0};
[[gnu::visibility("hidden")]] alignas(8) uint8_t shortcut_nomask_buf[2][shortcut_nomask::kTableCapacity]{};
}
static_assert(sizeof(folder_spacing_value) == sizeof(int32_t));
static_assert(std::atomic<int32_t>::is_always_lock_free);
static_assert(shortcut_nomask::kTableCapacity == (size_t{1} << 14));

namespace {
constexpr char kTag[] = "HyperChangerFolder";
constexpr size_t kMaxSlots = 32;
std::atomic_bool started{false};
struct Slot {
    uintptr_t address;
    nhk::CodeSource source;
    uint32_t branch;
};
std::vector<Slot> slots;
struct EffectSlot {
    uintptr_t address;
    nhk::CodeSource source;
    uint32_t original;
    uint32_t branch;
    uint64_t *data;
    size_t parameter;
    bool dock;
    unsigned native_parameter = 0; // 1 class, 2 glass radius, 3 advanced radius, 4 padding
    std::array<uint64_t, 2> class_headers{};
};
std::vector<EffectSlot> effect_slots;
std::vector<EffectSlot> full_glass_slots;
struct NativeGate {
    uintptr_t address;
    nhk::CodeSource source;
    uint32_t original;
    uint32_t replacement;
    uint32_t reported_failures = 0;
    const char *label = "Native Dock";
    bool multi_split = false;
    uint32_t widget_mask = 0;
};
std::vector<NativeGate> native_gates;
std::vector<NativeGate> widget_gates;
std::vector<NativeGate> folder_edge_blur_gates;
std::vector<NativeGate> folder_fullscreen_blur_gates, window_blur_gates;
std::vector<NativeGate> icon_gates, radius_gates, recents_gates;
std::vector<NativeGate> menu_scene_gates, menu_surface_gates;
std::vector<NativeGate> menu_color_gates;
std::vector<NativeGate> shortcut_nomask_gates;
std::vector<nhk::CodeSource> shortcut_nomask_missed_sources;

struct ShortcutNoMaskFileState {
    bool exists = false;
    uint64_t inode = 0;
    int64_t mtime_sec = 0;
    int64_t mtime_nsec = 0;
    int64_t size = 0;
    size_t count = 0;
    uint32_t last_slot = 0;
};
ShortcutNoMaskFileState shortcut_nomask_file_state{};

bool sync_shortcut_nomask_config() {
    static const std::string path = "/data/user/" + std::to_string(getuid() / 100000)
        + "/com.miui.home/files/hyperchanger-shortcut-nomask";
    struct stat st{};
    if (stat(path.c_str(), &st) != 0 || !S_ISREG(st.st_mode) || st.st_size <= 0) {
        if (shortcut_nomask_file_state.exists || shortcut_nomask_file_state.count != 0) {
            shortcut_nomask_active_slot.store(0, std::memory_order_release);
            const uint32_t preserved_slot = shortcut_nomask_file_state.last_slot;
            shortcut_nomask_file_state = {};
            shortcut_nomask_file_state.last_slot = preserved_slot;
            __android_log_print(ANDROID_LOG_INFO, kTag, "Shortcut no-mask list cleared");
        }
        return false;
    }
    const uint64_t inode = static_cast<uint64_t>(st.st_ino);
    const int64_t sec = static_cast<int64_t>(st.st_mtim.tv_sec);
    const int64_t nsec = static_cast<int64_t>(st.st_mtim.tv_nsec);
    const int64_t sz = static_cast<int64_t>(st.st_size);
    if (shortcut_nomask_file_state.exists &&
        shortcut_nomask_file_state.inode == inode &&
        shortcut_nomask_file_state.mtime_sec == sec &&
        shortcut_nomask_file_state.mtime_nsec == nsec &&
        shortcut_nomask_file_state.size == sz) {
        return shortcut_nomask_file_state.count > 0;
    }

    std::string content;
    if (sz <= 65536) {
        std::ifstream file(path, std::ios::binary);
        if (file) {
            content.resize(static_cast<size_t>(sz));
            file.read(content.data(), static_cast<std::streamsize>(content.size()));
            content.resize(static_cast<size_t>(file.gcount()));
        }
    } else {
        __android_log_print(ANDROID_LOG_WARN, kTag,
            "Shortcut no-mask list exceeds 64 KiB (%lld bytes), ignoring",
            static_cast<long long>(sz));
    }
    const uint32_t next_idx = (shortcut_nomask_file_state.last_slot & 1U) ^ 1U;
    const size_t count = shortcut_nomask::encode_table(
        content, shortcut_nomask_buf[next_idx], shortcut_nomask::kTableCapacity);
    shortcut_nomask_active_slot.store(count > 0 ? (2U | next_idx) : 0U, std::memory_order_release);
    shortcut_nomask_file_state = {true, inode, sec, nsec, sz, count, next_idx};
    __android_log_print(ANDROID_LOG_INFO, kTag, "Shortcut no-mask list loaded: %zu entries", count);
    return count > 0;
}
bool appearance_active() {
    if (shortcut_color_mode.load()) return true;
    if (shortcut_blur.load() || shortcut_dim.load() != 100 || shortcut_glass.load()) return true;
    return home_icon_value.load(std::memory_order_relaxed)
        || home_radius_value.load(std::memory_order_relaxed)
        || home_recents_value.load(std::memory_order_relaxed);
}
// The observer owns the mappings and patch state. Never hold this mutex
// across scans, widget backend calls or writes to the launcher.
std::mutex wake_mutex;
std::condition_variable wake_observer;
bool load_pending = false;
std::condition_variable first_pass;
bool first_load_seen = false;
bool first_pass_done = false;
std::map<std::string, std::optional<std::pair<uint64_t, uint64_t>>> zip_cache;

std::optional<std::span<const std::byte>> read_blob(std::array<std::byte, 768> &buffer, std::streamsize &size) {
    // Launcher UID can read its own atomically published file. Resolve the active
    // Android user from UID; never depend on root access inside the launcher.
    const std::string path = "/data/user/" + std::to_string(getuid() / 100000)
        + "/com.miui.home/files/hyperpatch.bin";
    std::ifstream file(path, std::ios::binary);
    if (!file) return {};
    file.read(reinterpret_cast<char *>(buffer.data()), buffer.size());
    size = file.gcount();
    if (size <= 0 || size == static_cast<std::streamsize>(buffer.size())) return {};
    return std::span(buffer).first(static_cast<size_t>(size));
}

struct ConfigSnapshot {
    folder_spacing::Settings spacing;
    folder_spacing::MaterialSettings material;
    folder_spacing::MultiSplitSettings multi_split;
    uint32_t widgets = 0;
    int32_t folder_fullscreen_blur = 0;
    uint32_t folder_viewport = 0;
    folder_spacing::Appearance appearance{};
    folder_spacing::ShortcutMenu menu{};
};

ConfigSnapshot read_config() {
    std::array<std::byte, 768> buffer{};
    std::streamsize size = 0;
    const auto blob = read_blob(buffer, size);
    if (!blob) return {};
    const auto tail = folder_spacing::read_launcher_config_tail(*blob);
    const auto core = blob->first(tail.core_size);
    auto material = folder_spacing::read_material_settings(core);
    material.menu_glass = tail.menu.glass;
    return {folder_spacing::read_settings(core), material,
        folder_spacing::read_multi_split_settings(core), tail.widgets,
        tail.folder_fullscreen_blur, tail.folder_viewport, tail.appearance, tail.menu};
}

// Restoring RX after a write can leave a page split out of its old range.
// Keep the same snapshot only for contiguous bytes of the same file and bias.
std::vector<nhk::ExecutableMapping> coalesce_pages(std::vector<nhk::ExecutableMapping> mappings) {
    size_t count = 0;
    for (const auto &mapping : mappings) {
        if (count && mappings[count - 1].end == mapping.begin) {
            const auto key = nhk::generation_key(mapping);
            if (key && key == nhk::generation_key(mappings[count - 1])) {
                mappings[count - 1].end = mapping.end;
                continue;
            }
        }
        mappings[count++] = mapping;
    }
    mappings.resize(count);
    return mappings;
}

std::vector<nhk::ExecutableMapping> inventory() {
    std::ifstream maps("/proc/self/maps");
    const auto entries = nhk::parse_file_mappings(maps);
    std::vector<nhk::ImageContainer> containers;
    for (const auto &entry : entries) {
        const std::string path(nhk::strip_deleted(entry.path));
        if (path.ends_with("/libapp.so")) {
            containers.push_back({path, 0, UINT64_MAX});
        } else if (path.ends_with(".apk")) {
            auto cached = zip_cache.find(path);
            if (cached == zip_cache.end())
                cached = zip_cache.emplace(path, nhk::zip_stored_entry(path, "libapp.so")).first;
            if (cached->second) {
                const auto [start, size] = *cached->second;
                containers.push_back({path, nhk::page_down(start), nhk::page_up(start + size)});
            }
        }
    }
    std::sort(containers.begin(), containers.end(), [](const auto &a, const auto &b) {
        return a.path < b.path;
    });
    containers.erase(std::unique(containers.begin(), containers.end(), [](const auto &a, const auto &b) {
        return a.path == b.path && a.view_begin == b.view_begin && a.view_end == b.view_end;
    }), containers.end());
    return coalesce_pages(nhk::owned_image_mappings(entries, containers));
}

std::optional<nhk::CodeSource> source_at(const std::vector<nhk::ExecutableMapping> &maps,
                                      uintptr_t address) {
    for (const auto &mapping : maps)
        if (auto source = mapping.source_at(address, sizeof(uint32_t))) return source;
    return {};
}

// Megabyte-spaced hints miss even multi-page holes between AOT mappings.
// Include anonymous ranges and let the kernel reject races with other allocators.
std::vector<uintptr_t> nearby_pages(uintptr_t target, size_t page_size, size_t bytes) {
    std::ifstream maps("/proc/self/maps");
    std::vector<home_effects::AddressRange> ranges;
    std::string line;
    while (std::getline(maps, line)) {
        unsigned long long begin = 0, end = 0;
        if (std::sscanf(line.c_str(), "%llx-%llx", &begin, &end) == 2 && end > begin)
            ranges.push_back({static_cast<uintptr_t>(begin), static_cast<uintptr_t>(end)});
    }
    return home_effects::island_candidates(std::move(ranges), target, page_size, bytes);
}

void *map_island(uintptr_t hint, size_t bytes) {
    // MAP_FIXED_NOREPLACE. Older kernels may ignore the flag and move the map.
    void *page = mmap(reinterpret_cast<void *>(hint), bytes, PROT_READ | PROT_WRITE,
                      MAP_PRIVATE | MAP_ANONYMOUS | 0x100000, -1, 0);
    if (page == MAP_FAILED || reinterpret_cast<uintptr_t>(page) == hint) return page;
    munmap(page, bytes);
    return MAP_FAILED;
}

// One atomic B instruction replaces MOV X0,X22. A permanent, nearby island uses
// an absolute jump to our complete epilogue. No four-word torn patch, relocated
// Dart instructions, saved original trampoline, or retained heap pointers.
std::optional<uint32_t> allocate_branch(uintptr_t target, uintptr_t destination, uintptr_t continuation = 0) {
    const size_t page_size = nhk::host_page_size();
    constexpr intptr_t kReach = 128 * 1024 * 1024;
    for (uintptr_t hint : nearby_pages(target, page_size, page_size)) {
        void *page = map_island(hint, page_size);
        if (page == MAP_FAILED) continue;
        const uintptr_t address = reinterpret_cast<uintptr_t>(page);
        const intptr_t relative = static_cast<intptr_t>(address) - static_cast<intptr_t>(target);
        if (relative < -kReach || relative >= kReach || relative % 4 != 0) {
            munmap(page, page_size);
            continue;
        }
        const std::array<uint32_t, 8> island{
            continuation ? 0x58000091U : 0x58000090U, // ldr x17 or x16, [pc,#16]
            continuation ? 0x580000b0U : 0xd61f0200U,
            0xd61f0200, 0xd503201f, // br x16; nop
            static_cast<uint32_t>(continuation ? continuation : destination),
            static_cast<uint32_t>((continuation ? continuation : destination) >> 32),
            static_cast<uint32_t>(destination), static_cast<uint32_t>(destination >> 32)};
        std::memcpy(page, island.data(), sizeof(island));
        __builtin___clear_cache(static_cast<char *>(page), static_cast<char *>(page) + sizeof(island));
        if (mprotect(page, page_size, PROT_READ | PROT_EXEC) != 0) {
            munmap(page, page_size);
            continue;
        }
        // The page remains mapped for process life, including stale image aliases.
        return 0x14000000 | (static_cast<uint32_t>(relative / 4) & 0x03ffffff);
    }
    return {};
}

std::optional<uint32_t> allocate_branch(uintptr_t target) {
    return allocate_branch(target, reinterpret_cast<uintptr_t>(folder_spacing_return));
}

bool write_branch(const Slot &slot, bool enabled = true) {
    uint32_t current = 0;
    if (!nhk::safe_read(slot.address, std::as_writable_bytes(std::span(&current, 1)))) return false;
    const uint32_t desired = enabled ? slot.branch : folder_spacing::kReturnStart;
    const uint32_t expected = enabled ? folder_spacing::kReturnStart : slot.branch;
    if (current == desired) return true;
    if (current != expected) return false;
    const uintptr_t page = nhk::page_down(slot.address);
    const size_t page_size = nhk::host_page_size();
    void *base = reinterpret_cast<void *>(page);
    if (mprotect(base, page_size, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) return false;
    __atomic_store_n(reinterpret_cast<uint32_t *>(slot.address), desired, __ATOMIC_RELEASE);
    __builtin___clear_cache(reinterpret_cast<char *>(slot.address), reinterpret_cast<char *>(slot.address + 4));
    const bool protected_again = mprotect(base, page_size, PROT_READ | PROT_EXEC) == 0;
    if (!protected_again)
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Cannot restore code page permissions");
    return protected_again;
}

void resolve(const std::vector<nhk::ExecutableMapping> &mappings) {
    for (const auto &generation : nhk::runtime_generations(mappings)) {
        const size_t known = std::ranges::count_if(slots, [&](const Slot &slot) {
            return source_at(generation, slot.address) == slot.source;
        });
        if (known == 2) continue;
        struct Candidate {
            uintptr_t address;
            size_t words;
            std::array<size_t, 2> returns;
            bool shifted = false;
        };
        std::vector<Candidate> matches;
        size_t total = 0;
        for (const auto &mapping : generation) total += mapping.end - mapping.begin;
        if (total > nhk::kMaxExecutableCodeBytes) continue;
        for (const auto &mapping : generation) {
            const size_t bytes = mapping.end - mapping.begin;
            std::vector<uint32_t> code(bytes / sizeof(uint32_t));
            if (!nhk::safe_read(mapping.begin, std::as_writable_bytes(std::span(code)))) {
                matches.clear();
                break;
            }
            for (const auto &slot : slots) {
                if (mapping.source_at(slot.address, 4) != slot.source) continue;
                const size_t at = (slot.address - mapping.begin) / 4;
                if (code[at] == slot.branch) code[at] = folder_spacing::kReturnStart;
            }
            folder_spacing::scan_spacing(code, [&](size_t i, const auto &layout) {
                matches.push_back({mapping.begin + i * sizeof(uint32_t), layout.words,
                                   layout.returns, layout.shifted});
                return matches.size() < 2;
            });
            if (matches.size() > 1) break;
        }
        // One calItemSpacing per generation. Ambiguity never patches any candidate.
        if (matches.size() != 1 || slots.size() + 2 > kMaxSlots) continue;
        const auto &match = matches[0];
        const auto fresh = inventory();
        std::vector<uint32_t> live(match.words);
        if (!nhk::safe_read(match.address, std::as_writable_bytes(std::span(live)))) continue;
        for (const auto &slot : slots) {
            if (slot.address < match.address || slot.address >= match.address + live.size() * 4
                || source_at(fresh, slot.address) != slot.source) continue;
            const size_t at = (slot.address - match.address) / 4;
            if (live[at] == slot.branch) live[at] = folder_spacing::kReturnStart;
        }
        const auto verified = folder_spacing::identify_spacing(live);
        if (!verified || verified->words != match.words || verified->returns != match.returns ||
            verified->shifted != match.shifted) continue;
        for (const size_t index : match.returns) {
            const uintptr_t address = match.address + index * 4;
            const auto source = source_at(generation, address);
            if (!source || source_at(fresh, address) != source) continue;
            if (std::ranges::any_of(slots, [&](const Slot &slot) {
                return slot.address == address && slot.source == *source;
            })) continue;
            const auto branch = match.shifted
                ? allocate_branch(address, reinterpret_cast<uintptr_t>(folder_spacing_return_338))
                : allocate_branch(address);
            if (!branch) {
                __android_log_print(ANDROID_LOG_WARN, kTag, "No nearby branch island available");
                continue;
            }
            Slot slot{address, *source, *branch};
            // Revalidate mapping ownership immediately before writing the instruction.
            if (source_at(inventory(), address) != source) continue;
            slots.push_back(slot); // retain branch for healing even if protection fails
            if (write_branch(slot))
                __android_log_print(ANDROID_LOG_INFO, kTag, "Absolute row spacing installed at %p", reinterpret_cast<void *>(address));
        }
    }
}

std::optional<EffectSlot> make_effect(uintptr_t target, const nhk::CodeSource &source,
        uint32_t original, size_t parameter, uint32_t reg, bool ior, bool dock, unsigned native = 0) {
    const size_t page_size = nhk::host_page_size();
    constexpr intptr_t kReach = 128 * 1024 * 1024;
    for (uintptr_t hint : nearby_pages(target, page_size, page_size * 2)) {
        void *page = map_island(hint, page_size * 2);
        if (page == MAP_FAILED) continue;
        const uintptr_t address = reinterpret_cast<uintptr_t>(page);
        const intptr_t relative = static_cast<intptr_t>(address) - static_cast<intptr_t>(target);
        if (relative <= -kReach + 128 || relative >= kReach - 128 || relative % 4 != 0) {
            munmap(page, page_size * 2);
            continue;
        }
        const auto code = native == 5 ? home_full_glass::island_program(address, address + page_size, original, reg, target + 4)
            : native == 1 ? home_native_dock::class_program(address, address + page_size, original, target)
            : home_effects::island_program(address, address + page_size,
                original, reg, ior, dock, target + 4, native != 0 || (!dock && parameter == 5));
        std::memcpy(page, code.data(), code.size() * 4);
        __builtin___clear_cache(static_cast<char *>(page), static_cast<char *>(page) + code.size() * 4);
        if (mprotect(page, page_size, PROT_READ | PROT_EXEC) != 0) {
            munmap(page, page_size * 2);
            continue;
        }
        // Never free an installed island: another Dart thread may still be
        // executing a pre-disable branch. Its data and continuation survive.
        return EffectSlot{target, source, original,
            0x14000000 | (static_cast<uint32_t>(relative / 4) & 0x03ffffff),
            reinterpret_cast<uint64_t *>(address + page_size), parameter, dock, native, {}};
    }
    __android_log_print(ANDROID_LOG_WARN, kTag, "No effect island: target=%p errno=%d",
        reinterpret_cast<void *>(target), errno);
    return {};
}

bool write_effect(const EffectSlot &slot, bool enabled) {
    uint32_t current = 0;
    if (!nhk::safe_read(slot.address, std::as_writable_bytes(std::span(&current, 1)))) return false;
    const uint32_t desired = enabled ? slot.branch : slot.original;
    if (current == desired) return true;
    if (current != (enabled ? slot.original : slot.branch)) return false;
    const uintptr_t page = nhk::page_down(slot.address);
    const size_t size = nhk::host_page_size();
    if (mprotect(reinterpret_cast<void *>(page), size, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) return false;
    __atomic_store_n(reinterpret_cast<uint32_t *>(slot.address), desired, __ATOMIC_RELEASE);
    __builtin___clear_cache(reinterpret_cast<char *>(slot.address), reinterpret_cast<char *>(slot.address + 4));
    return mprotect(reinterpret_cast<void *>(page), size, PROT_READ | PROT_EXEC) == 0;
}

bool write_native_gate(NativeGate &gate, bool enabled) {
    const auto fail = [&](uint32_t reason, const char *operation, uint32_t live, int error) {
        if (!(gate.reported_failures & reason)) {
            gate.reported_failures |= reason;
            __android_log_print(ANDROID_LOG_WARN, kTag,
                "%s gate %s failed at %p live=%08x original=%08x replacement=%08x errno=%d",
                gate.label, operation, reinterpret_cast<void *>(gate.address), live, gate.original, gate.replacement, error);
        }
        return false;
    };
    uint32_t current = 0;
    if (!nhk::safe_read(gate.address, std::as_writable_bytes(std::span(&current, 1))))
        return fail(1, "read", current, errno);
    const uint32_t desired = enabled ? gate.replacement : gate.original;
    const uint32_t expected = enabled ? gate.original : gate.replacement;
    if (current == desired) return true;
    if (current != expected) return fail(2, "instruction check", current, 0);
    const uintptr_t page = nhk::page_down(gate.address);
    const size_t size = nhk::host_page_size();
    if (mprotect(reinterpret_cast<void *>(page), size, PROT_READ | PROT_WRITE | PROT_EXEC) != 0)
        return fail(4, "write permission", current, errno);
    __atomic_store_n(reinterpret_cast<uint32_t *>(gate.address), desired, __ATOMIC_RELEASE);
    __builtin___clear_cache(reinterpret_cast<char *>(gate.address), reinterpret_cast<char *>(gate.address + 4));
    if (mprotect(reinterpret_cast<void *>(page), size, PROT_READ | PROT_EXEC) != 0)
        return fail(8, "restore permission", desired, errno);
    __android_log_print(ANDROID_LOG_INFO, kTag, "%s gate %s at %p %08x -> %08x",
        gate.label, enabled ? "enabled" : "restored", reinterpret_cast<void *>(gate.address), current, desired);
    return true;
}

// One observer-owned snapshot for all scene and appearance targets.
// Never publish callers from separate generations together.
struct AppearanceMap {
    home_compatibility::Sites sites;
    home_compatibility::LauncherExtras extras;
    home_compatibility::Result scene;
    std::array<uint32_t, home_compatibility::Count> words{};
};
const AppearanceMap *appearance_map(const std::vector<nhk::ExecutableMapping> &mappings) {
    static std::vector<nhk::ExecutableMapping> scanned;
    static AppearanceMap cached;
    if (mappings.empty() || nhk::runtime_generations(mappings).size() != 1) return nullptr;
    if (scanned == mappings) return &cached;
    AppearanceMap found;
    std::vector<std::vector<uint32_t>> buffers;
    size_t remaining = 64U * 1024 * 1024;
    for (const auto &map : mappings) {
        const size_t bytes = map.end - map.begin;
        if (bytes > remaining) return nullptr;
        remaining -= bytes;
        auto &code = buffers.emplace_back(bytes / 4);
        if (!nhk::safe_read(map.begin, std::as_writable_bytes(std::span(code)))) return nullptr;
        for (const auto *gates : {&menu_scene_gates, &menu_surface_gates, &menu_color_gates,
                &shortcut_nomask_gates,
                &icon_gates, &radius_gates, &recents_gates, &folder_edge_blur_gates,
                &folder_fullscreen_blur_gates, &window_blur_gates, &native_gates, &widget_gates}) {
            for (const auto &gate : *gates) {
                if (map.source_at(gate.address, 4) != gate.source) continue;
                auto &word = code[(gate.address - map.begin) / 4];
                if (word == gate.replacement) word = gate.original;
            }
        }
        found.sites.scan(code, map.begin, false);
        home_compatibility::scan_shortcut_scene(code, [&](size_t i) {
            found.scene.add(map.begin + (i + home_compatibility::kShortcutSceneGate) * 4);
            return found.scene.status != home_compatibility::MatchStatus::ambiguous;
        });
    }
    for (size_t i = 0; i < mappings.size(); ++i) {
        const auto &map = mappings[i];
        found.sites.scan(buffers[i], map.begin, true);
        found.extras.scan(buffers[i], map.begin, [&](uintptr_t pc, size_t n) -> std::span<const uint32_t> {
            for (size_t j = 0; j < mappings.size(); ++j) {
                if (mappings[j].source_at(pc, n*4))
                    return std::span(buffers[j]).subspan((pc - mappings[j].begin)/4, n);
            }
            return {};
        });
        for (size_t j = 0; j < found.words.size(); ++j) {
            const auto address = found.sites.results[j].offset;
            if (map.source_at(address, 4)) found.words[j] = buffers[i][(address - map.begin) / 4];
        }
    }
    if (inventory() != mappings) return nullptr;
    scanned = mappings;
    cached = found;
    return &cached;
}

void update_home_appearance(const std::vector<nhk::ExecutableMapping> &mappings,
        int32_t blur, uint32_t viewport, folder_spacing::Appearance appearance,
        const folder_spacing::ShortcutMenu &menu) {
    using namespace home_compatibility;
    const bool dynamic = blur || appearance.radius || appearance.blur || menu.color_mode >= 2 ||
                         menu.blur || menu.dim != 100 || viewport || appearance.icon_tenths || menu.glass.enabled;
    const auto *resolved = dynamic ? appearance_map(mappings) : nullptr;
    const auto install = [&](auto &gates, const Result &target, uint32_t expected,
                             void (*entry)(), const char *label) {
        if (target.status != MatchStatus::unique || !expected) return false;
        const uintptr_t pc = target.offset;
        const auto source = source_at(mappings, pc);
        if (!source) return false;
        for (auto &gate : gates) {
            if (gate.address == pc && gate.source == *source)
                return gate.original == expected && write_native_gate(gate, true);
        }
        uint32_t live = 0;
        if (gates.size() >= kMaxSlots || !nhk::safe_read(pc, std::as_writable_bytes(std::span(&live, 1)))
            || live != expected) return false;
        const auto branch = allocate_branch(pc, reinterpret_cast<uintptr_t>(entry), pc + 4);
        if (!branch || source_at(inventory(), pc) != source) return false;
        return write_native_gate(gates.emplace_back(NativeGate{pc, *source, expected, *branch, 0, label}), true);
    };
    const auto apply = [&](auto &gates, Site id, void (*entry)(), const char *label) {
        return resolved && install(gates, resolved->sites[id], resolved->words[id], entry, label);
    };
    const bool scene = resolved && (menu.blur || menu.dim != 100) &&
        install(menu_scene_gates, resolved->scene, kShortcutScene[kShortcutSceneGate], shortcut_scene, "shortcut_scene");
    shortcut_blur.store(scene ? menu.blur : 0, std::memory_order_release);
    shortcut_dim.store(scene ? menu.dim : 100, std::memory_order_release);
    const Sites empty{};
    const auto &sites = resolved ? resolved->sites : empty;
    const bool color = menu.color_mode >= 2 && sites.color() == MatchStatus::unique;
    if (color) for (size_t i = 0; i < 6; ++i)
        home_menu_callers[i].store(sites.results[Item0+i].offset + 8, std::memory_order_release);
    shortcut_color_mode.store(color && apply(menu_color_gates, Dark, shortcut_color, "shortcut_color")
        ? menu.color_mode : 0, std::memory_order_release);
    const bool radius = appearance.radius && sites.radius() == MatchStatus::unique;
    if (radius) for (size_t i = 0; i < 2; ++i)
        home_thumbnail_callers[i].store(sites.results[ThumbCall0+i].offset, std::memory_order_release);
    home_radius_value.store(radius &&
        apply(radius_gates, Thumbnail, home_thumbnail, "home_thumbnail") &&
        apply(radius_gates, Anim, home_anim, "home_anim") &&
        apply(radius_gates, Stacked, home_stacked, "home_stacked") &&
        apply(radius_gates, Gesture, home_gesture, "home_gesture") ? appearance.radius : 0,
        std::memory_order_release);
    const bool folder = blur && sites.folder() == MatchStatus::unique;
    const bool recent = appearance.blur && sites.recents() == MatchStatus::unique;
    if (folder || recent) for (size_t i = 0; i < 3; ++i) {
        const auto &caller = sites.results[Owner0+i];
        home_blur_callers[i].store(caller.status == MatchStatus::unique ? caller.offset : 0,
                                    std::memory_order_release);
    }
    const bool window = (folder || recent) &&
        apply(window_blur_gates, Owner, folder_fullscreen_blur_owner, "Folder window blur owner") &&
        apply(window_blur_gates, Window, folder_fullscreen_blur_window, "Folder window blur radius");
    folder_fullscreen_blur.store(folder && window &&
        apply(folder_fullscreen_blur_gates, Style, folder_fullscreen_blur_style, "Folder style") &&
        apply(folder_fullscreen_blur_gates, Initial, folder_fullscreen_blur_initial, "Folder initial")
        ? blur : 0, std::memory_order_release);
    home_recents_value.store(recent && window &&
        apply(recents_gates, State, home_recent_state, "home_recent_state") &&
        apply(recents_gates, Drag, home_recent_drag, "home_recent_drag")
        ? appearance.blur : 0, std::memory_order_release);

    // These leaves construct tagged objects. They must have both a verified
    // object layout and a unique matching instruction context.
    if (!resolved || !appearance.icon_tenths) home_icon_value.store(0, std::memory_order_release);
    if (!resolved || !menu.glass.enabled) shortcut_glass.store(0, std::memory_order_release);
    folder_viewport_flags.store(resolved ? viewport : 0, std::memory_order_release);
    if (!resolved || (!viewport && !appearance.icon_tenths && !menu.glass.enabled)) return;
    const auto generation = nhk::generation_key(mappings.front());
    const auto base = generation ? generation->load_bias : 0;
    std::array<uint8_t, 16> build{};
    const auto abi = base && nhk::safe_read(base + 0x1d8, std::as_writable_bytes(std::span(build)))
        ? object_layout(build) : ObjectLayout::unknown;
    const bool release8_01_03_1383 = abi == ObjectLayout::r8_01_03_1383;
    const bool newer = abi == ObjectLayout::shifted;
    const bool supported = abi != ObjectLayout::unknown;
    home_icon_value.store(supported && appearance.icon_tenths &&
        apply(icon_gates, Icon, release8_01_03_1383 ? home_icon_scale_8_01_03_1383 :
            newer ? home_icon_scale_338 : home_icon_scale, "home_icon_scale")
        ? appearance.icon_tenths : 0, std::memory_order_release);
    shortcut_glass.store(supported && menu.glass.enabled &&
        apply(menu_surface_gates, Surface, release8_01_03_1383 ? shortcut_static_8_01_03_1383 :
            newer ? shortcut_static_338 : shortcut_static, "shortcut_static"),
        std::memory_order_release);
    if (viewport) {
        const bool enabled = sites.edges(abi) == MatchStatus::unique &&
            apply(folder_edge_blur_gates, Endpoints, folder_edge_blur_endpoints, "Folder gradient endpoints") &&
            apply(folder_edge_blur_gates, Divider, release8_01_03_1383 ? folder_edge_blur_divider_8_01_03_1383 :
                newer ? folder_edge_blur_divider_338 : folder_edge_blur_divider, "Folder grid divider") &&
            apply(folder_edge_blur_gates, Wrap, release8_01_03_1383 ? folder_edge_blur_wrap_8_01_03_1383 :
                newer ? folder_edge_blur_wrap_338 : folder_edge_blur_wrap, "Folder gradient viewport");
        folder_edge_continuations[0].store(enabled ? sites[Divider].offset + 4 : 0, std::memory_order_release);
        folder_edge_continuations[1].store(enabled ? sites[Wrap].offset + 4 : 0, std::memory_order_release);
    }
}

// Widget metadata also depends on a live picker and a ready platform bridge.
void update_widgets(const std::vector<nhk::ExecutableMapping> &mappings, uint32_t flags, unsigned tick) {
    bool picker_ready = false;
    // Do not transiently disable metadata on every observer pass. The previous
    // picker patch remains valid only while its mapping and live word still match.
    for (const auto &gate : widget_gates) {
        uint32_t live = 0;
        if (gate.widget_mask == 6 && (flags & 6) && source_at(mappings, gate.address) == gate.source
            && nhk::safe_read(gate.address, std::as_writable_bytes(std::span(&live, 1)))
            && live == gate.replacement) picker_ready = true;
    }
    const bool bridge_ready = update_widget_capabilities(flags, picker_ready);
    picker_ready = false;
    for (auto &gate : widget_gates) {
        if (source_at(mappings, gate.address) != gate.source) continue;
        const bool requested = (flags & gate.widget_mask) && (gate.widget_mask == 1 || bridge_ready);
        const bool applied = write_native_gate(gate, requested);
        if (gate.widget_mask == 6 && requested && applied) picker_ready = true;
    }
    update_widget_capabilities(flags, picker_ready);
    if (!flags || (tick >= 40 && tick % 10 != 0)) return;
    for (const auto &generation : nhk::runtime_generations(mappings)) {
        const auto installed = std::ranges::count_if(widget_gates, [&](const NativeGate &g) {
            return source_at(generation, g.address) == g.source;
        });
        const auto *resolved = appearance_map(generation);
        if (!resolved || resolved->extras.picker.status != home_compatibility::MatchStatus::unique) continue;
        const auto &extras = resolved->extras;
        if (static_cast<size_t>(installed) == extras.return_count + 1) continue;
        const auto add = [&](uintptr_t address, uint32_t original, uint32_t replacement, uint32_t mask) {
            const auto source = source_at(generation, address);
            if (!source || source_at(inventory(), address) != source
                || std::ranges::any_of(widget_gates, [&](const NativeGate &g) { return g.address == address && g.source == *source; })) return;
            widget_gates.push_back({address, *source, original, replacement, 0, "Widgets", false, mask});
            const bool requested = (flags & mask) && (mask == 1 || bridge_ready);
            if (requested && write_native_gate(widget_gates.back(), true) && mask == 6)
                update_widget_capabilities(flags, true);
        };
        for (const auto address : std::span(extras.returns).first(extras.return_count)) {
            if (std::ranges::any_of(widget_gates, [&](const NativeGate &g) { return g.address == address && source_at(generation,address) == g.source; })) continue;
            if (auto branch = allocate_branch(address, reinterpret_cast<uintptr_t>(widget_support_return)))
                add(address, 0xaa1d03ef, *branch, 1);
        }
        // TBNZ false -> Android inclusion. NOP falls through into the MIUI
        // exclusion path and hides providers. Preserve the false successor.
        add(extras.picker.offset, extras.picker_branch, extras.picker_inclusion, 6);
    }
}

void resolve_multi_split(const std::vector<nhk::ExecutableMapping> &mappings) {
    for (const auto &generation : nhk::runtime_generations(mappings)) {
        if (std::ranges::any_of(native_gates, [&](const NativeGate &gate) {
            return gate.multi_split && source_at(generation, gate.address) == gate.source;
        })) continue;
        const auto *resolved = appearance_map(generation);
        if (!resolved) continue;
        const auto match = resolved->extras.multiple_split();
        if (match.status != home_compatibility::MatchStatus::unique) continue;
        const auto target = match.offset;
        const auto source = source_at(generation, target);
        std::array<uint32_t, 27> live{};
        if (!source || !nhk::safe_read(target, std::as_writable_bytes(std::span(live))) ||
            home_compatibility::fingerprint(live, false) != 0xfeb4419ec9d02ceeULL) continue;
        const auto branch = allocate_branch(target, reinterpret_cast<uintptr_t>(multi_split_support_return));
        if (!branch || source_at(inventory(), target) != source) continue;
        native_gates.push_back({target, *source, live[0], *branch, 0, "Multiple split", true});
    }
}

void publish_effect(const EffectSlot &slot, const folder_spacing::MaterialSettings &settings) {
    const bool enabled = slot.native_parameter ? settings.native_dock_enabled : slot.dock ? settings.dock_enabled : settings.enabled;
    if (!enabled) __atomic_store_n(slot.data, uint64_t{0}, __ATOMIC_RELEASE);
    // Brightness uses a direct stock ratio. Four other strength controls use
    // the opposite direction, with 100% retaining the stock value. The shader's
    // alpha is transparency, so opacity needs an absolute complement in [0,1].
    const double value = slot.native_parameter == 4 ? settings.native_dock_padding
        : slot.native_parameter ? settings.native_dock_radius
        : slot.dock ? settings.dock_offset
        : slot.parameter == 5 ? 1.0 - settings.percent[5] / 100.0
        : slot.parameter == 4 ? settings.percent[slot.parameter] / 100.0
        : 2.0 - settings.percent[slot.parameter] / 100.0;
    const uint64_t bits = slot.native_parameter == 1 ? slot.class_headers[settings.native_dock_style - 1] : std::bit_cast<uint64_t>(value);
    __atomic_store_n(slot.data + 1, bits, __ATOMIC_RELEASE);
    if (enabled) __atomic_store_n(slot.data, uint64_t{1}, __ATOMIC_RELEASE);
}

void publish_full_glass(const EffectSlot &slot, const folder_spacing::MaterialSettings &settings) {
    const size_t p = slot.parameter;
    const std::array<folder_spacing::FullGlassRecord, 3> records{settings.desktop_glass, settings.dock_glass, settings.menu_glass};
    for (size_t r = 0; r < records.size(); ++r) {
        uint64_t *data = slot.data + (r == 2 ? 15 : r * 5);
        __atomic_store_n(data, uint64_t{0}, __ATOMIC_RELEASE);
        const int delta = p == 0 ? records[r].values[p] - 100 : p == 11 ? -records[r].values[p] : records[r].values[p];
        const double factor = 1.0 + delta / 100.0;
        const double fallback = p == 0 ? 0.0 : delta / 100.0;
        __atomic_store_n(data+1, std::bit_cast<uint64_t>(factor), __ATOMIC_RELEASE);
        __atomic_store_n(data+2, std::bit_cast<uint64_t>(fallback), __ATOMIC_RELEASE);
        __atomic_store_n(data+3, std::bit_cast<uint64_t>(home_full_glass::kMinimum[p]), __ATOMIC_RELEASE);
        __atomic_store_n(data+4, std::bit_cast<uint64_t>(home_full_glass::kMaximum[p]), __ATOMIC_RELEASE);
        if ((r == 2 || settings.full_glass_present) && records[r].enabled && delta != 0)
            __atomic_store_n(data, uint64_t{1}, __ATOMIC_RELEASE);
    }
}

void install_full_glass(const home_full_glass::Locations &resolved,
        const std::vector<nhk::ExecutableMapping> &generation,
        const folder_spacing::MaterialSettings &settings) {
    using namespace home_full_glass;
    if (!resolved.profile || resolved.status != home_compatibility::MatchStatus::unique) return;
    const auto &profile = *resolved.profile;
    const auto base = resolved.constructor;
    for (const auto &field : kFields) {
        const uintptr_t address = base + (field.index + profile.store_shift) * 4;
        const auto source=source_at(generation,address);
        if (!source || full_glass_slots.size() >= 60 || std::ranges::any_of(full_glass_slots,[&](const EffectSlot &s) {
                return s.address==address && s.source==*source;
            })) continue;
        uint32_t live=0;
        if (source_at(inventory(),address)!=source || !nhk::safe_read(address,std::as_writable_bytes(std::span(&live,1)))
            || live!=(*profile.constructor_shape)[field.index]) continue;
        auto slot=make_effect(address,*source,live,field.parameter,field.reg,false,false,5);
        if (!slot) continue;
        __atomic_store_n(slot->data+10,uint64_t{resolved.dark_return},__ATOMIC_RELEASE);
        __atomic_store_n(slot->data+11,uint64_t{resolved.light_return},__ATOMIC_RELEASE);
        __atomic_store_n(slot->data+12,uint64_t{resolved.factory_call+4},__ATOMIC_RELEASE);
        __atomic_store_n(slot->data+13,uint64_t{profile.widget_class},__ATOMIC_RELEASE);
        __atomic_store_n(slot->data+14,uint64_t{0x48434d00},__ATOMIC_RELEASE);
        publish_full_glass(*slot,settings);
        full_glass_slots.push_back(*slot);
        if (source_at(inventory(),address)==source) write_effect(*slot,true);
    }
}

void update_effects(const std::vector<nhk::ExecutableMapping> &mappings,
        const folder_spacing::MaterialSettings &settings,
        const folder_spacing::MultiSplitSettings &multi_split, unsigned tick) {
    if (multi_split.enabled) resolve_multi_split(mappings);
    for (auto &gate : native_gates)
        if (source_at(mappings, gate.address) == gate.source)
            write_native_gate(gate, gate.multi_split ? multi_split.enabled : settings.native_dock_enabled);
    for (const auto &slot : effect_slots) {
        publish_effect(slot, settings); // disable gate before restoring code
        if (source_at(mappings, slot.address) == slot.source)
            write_effect(slot, slot.native_parameter ? settings.native_dock_enabled : slot.dock ? settings.dock_enabled : settings.enabled);
    }
    const bool full_enabled = settings.menu_glass.enabled ||
        (settings.full_glass_present && (settings.desktop_glass.enabled || settings.dock_glass.enabled));
    for (const auto &slot : full_glass_slots) {
        publish_full_glass(slot,settings);
        if (source_at(mappings,slot.address)==slot.source) write_effect(slot,full_enabled);
    }
    if ((!settings.enabled && !settings.dock_enabled && !settings.native_dock_enabled && !multi_split.enabled && !full_enabled)
        || (tick >= 40 && tick % 10 != 0)) return;
    // Cache only structural misses from a complete, stable snapshot. Live
    // reads and installation failures remain retryable. A remap invalidates it.
    static std::vector<nhk::ExecutableMapping> last_inventory;
    struct Misses { bool glass{}, full{}, dock{}, native{}; };
    static std::vector<Misses> rejected;
    const auto generations = nhk::runtime_generations(mappings);
    if (last_inventory != mappings) {
        last_inventory = mappings;
        rejected.assign(generations.size(), {});
    }
    for (size_t index = 0; index < generations.size(); ++index) {
        const auto &generation = generations[index];
        auto &miss = rejected[index];
        size_t total = 0;
        for (const auto &mapping : generation) total += mapping.end - mapping.begin;
        if (total > nhk::kMaxExecutableCodeBytes) continue;
        const auto known = [&](bool dock) {
            return std::ranges::count_if(effect_slots, [&](const EffectSlot &slot) {
                return slot.native_parameter == 0 && slot.dock == dock && source_at(generation, slot.address) == slot.source;
            });
        };
        const bool need_glass = !miss.glass && settings.enabled && known(false) != home_effects::kGlassFields.size();
        const bool need_full = !miss.full && full_enabled && std::ranges::count_if(full_glass_slots,[&](const EffectSlot &s) {
            return source_at(generation,s.address)==s.source;
        }) != home_full_glass::kFields.size();
        const bool need_dock = !miss.dock && settings.dock_enabled && known(true) != 1;
        const bool need_native = !miss.native && settings.native_dock_enabled && std::ranges::count_if(effect_slots, [&](const EffectSlot &s) {
            return s.native_parameter != 0 && source_at(generation,s.address) == s.source;
        }) != 4;
        if (!need_glass && !need_dock && !need_native && !need_full) continue;
        std::vector<uintptr_t> glass;
        struct DockOffset { uintptr_t address; std::span<const uint32_t> shape; size_t index; };
        std::vector<DockOffset> dock;
        home_compatibility::DockSites dock_sites;
        home_compatibility::Sites background;
        struct SnapshotRange { uintptr_t address; std::span<const uint32_t> words; };
        std::vector<std::vector<uint32_t>> snapshots;
        std::vector<SnapshotRange> ranges;
        bool complete = true;
        for (const auto &mapping : generation) {
            std::vector<uint32_t> code((mapping.end - mapping.begin) / 4);
            if (!nhk::safe_read(mapping.begin, std::as_writable_bytes(std::span(code)))) {
                complete = false;
                break;
            }
            for (const auto &slot : full_glass_slots) {
                if (mapping.source_at(slot.address, 4) != slot.source) continue;
                auto &word = code[(slot.address - mapping.begin) / 4];
                if (word == slot.branch) word = slot.original;
            }
            for (const auto &slot : effect_slots) {
                if (mapping.source_at(slot.address, 4) != slot.source) continue;
                const size_t at = (slot.address - mapping.begin) / 4;
                if (code[at] == slot.branch) code[at] = slot.original;
            }
            for (const auto &gate : native_gates) {
                if (mapping.source_at(gate.address, 4) != gate.source) continue;
                const size_t at = (gate.address - mapping.begin) / 4;
                if (code[at] == gate.replacement) code[at] = gate.original;
            }
            if (need_native) {
                dock_sites.collect(code, mapping.begin);
                background.scan(code, mapping.begin, false, true);
            }
            for (size_t i = 0; i < code.size(); ++i) {
                const auto candidate = std::span(code).subspan(i);
                if (code[i] != 0xa9bf79fd) continue;
                if ((need_glass || need_full) && home_effects::matches_glass(candidate)) glass.push_back(mapping.begin + i * 4);
                if (need_dock) {
                    if (home_effects::matches_dock(candidate)) dock.push_back({mapping.begin + i * 4, home_effects::kDockShape, home_effects::kDockReturnIndex});
                    else if (home_effects::matches_dock_9239(candidate)) dock.push_back({mapping.begin + i * 4, home_effects::kRelease9239DockShape, home_effects::kRelease9239DockReturnIndex});
                    else if (home_effects::matches_dock_shape(candidate, home_effects::kRelease338DockShape))
                        dock.push_back({mapping.begin + i * 4, home_effects::kRelease338DockShape, home_effects::kRelease9239DockReturnIndex});
                }
            }
            if (need_full) {
                snapshots.push_back(std::move(code));
                ranges.push_back({mapping.begin, snapshots.back()});
            }
        }
        if (!complete || inventory() != mappings) continue;
        if (need_glass && glass.size() != 1) miss.glass = true;
        if (need_full && glass.size() != 1) miss.full = true;
        if (need_dock && dock.size() != 1) miss.dock = true;
        const auto install = [&](uintptr_t base, auto shape, size_t index,
                size_t parameter, uint32_t reg, bool ior, bool is_dock) {
            const uintptr_t address = base + index * 4;
            const auto source = source_at(generation, address);
            if (!source || effect_slots.size() >= 64) return;
            if (std::ranges::any_of(effect_slots, [&](const EffectSlot &s) {
                return s.address == address && s.source == *source;
            })) return;
            const auto fresh = inventory();
            if (source_at(fresh, address) != source) return;
            std::vector<uint32_t> live(shape.size());
            if (!nhk::safe_read(base, std::as_writable_bytes(std::span(live)))) return;
            for (const auto &s : effect_slots) {
                if (s.address >= base && s.address < base + live.size() * 4 && source_at(fresh, s.address) == s.source) {
                    const size_t at = (s.address - base) / 4;
                    if (live[at] == s.branch) live[at] = s.original;
                }
            }
            if (!(is_dock ? home_effects::matches_dock_shape(live, shape)
                          : home_effects::matches_glass(live))) return;
            auto slot = make_effect(address, *source, live[index], parameter, reg, ior, is_dock);
            if (!slot) return;
            publish_effect(*slot, settings);
            if (source_at(inventory(), address) != source) return;
            effect_slots.push_back(*slot);
            if (write_effect(*slot, true)) __android_log_print(ANDROID_LOG_INFO, kTag,
                "%s parameter %zu installed at %p", is_dock ? "Dock icon offset" : "Soft glass", parameter, reinterpret_cast<void *>(address));
        };
        if (need_full && glass.size() == 1) {
            const auto read = [&](uintptr_t pc, size_t n) -> std::span<const uint32_t> {
                for (const auto &r : ranges) {
                    if (pc < r.address || (pc - r.address) % 4) continue;
                    const auto i = (pc - r.address) / 4;
                    if (i <= r.words.size() && n <= r.words.size() - i) return r.words.subspan(i, n);
                }
                return {};
            };
            const auto locations = home_full_glass::locate(ranges, read);
            if (locations.status != home_compatibility::MatchStatus::unique) miss.full = true;
            else install_full_glass(locations, generation, settings);
        }
        if (need_glass && glass.size() == 1) for (const auto &field : home_effects::kGlassFields)
            install(glass[0], std::span(home_effects::kGlassShape), field.index, field.parameter, field.reg, field.refractive_index, false);
        if (dock.size() == 1) {
            install(dock[0].address, dock[0].shape, dock[0].index, 0, 0, false, true);
        }
        if (!need_native) continue;
        using home_compatibility::MatchStatus;
        using ReleaseVariant = home_compatibility::DockFamily;
        const auto &bg = background[home_compatibility::Background];
        if (dock_sites.status(bg) != MatchStatus::unique) {
            miss.native = true;
            continue;
        }
        const auto add_gate = [&](uintptr_t address, uint32_t original, uint32_t replacement,
                const char *label, std::span<const uint32_t> shape = {}) {
            const auto source = source_at(generation, address);
            if (!source || std::ranges::any_of(native_gates, [&](const NativeGate &s) {
                return s.address == address && s.source == *source;
            })) return;
            uint32_t live = 0;
            if (source_at(inventory(), address) != source
                || !nhk::safe_read(address, std::as_writable_bytes(std::span(&live, 1)))) return;
            // Count repeated discovery failures once for each instruction in a
            // mapped image. The worker retries, but must not flood logcat.
            static std::map<std::pair<uintptr_t, uint32_t>, bool> reported;
            const auto mismatch = [&] {
                if (reported.emplace(std::pair{address, live}, true).second)
                    __android_log_print(ANDROID_LOG_WARN, kTag,
                        "Native Dock %s rejected at %p live=%08x expected=%08x replacement=%08x",
                        label, reinterpret_cast<void *>(address), live, original, replacement);
            };
            if (live != original) { mismatch(); return; }
            if (!shape.empty()) {
                std::array<uint32_t, 6> context{};
                if (shape.size() != context.size() || !source_at(generation, address - 4)
                    || !source_at(generation, address + 16)
                    || !nhk::safe_read(address - 4, std::as_writable_bytes(std::span(context)))) return;
                for (size_t i = 0; i < context.size(); ++i) {
                    const uint32_t mask = (shape[i] & 0xfc000000) == 0x94000000 ? 0xfc000000 : 0xffffffff;
                    if ((context[i] & mask) != (shape[i] & mask)) { mismatch(); return; }
                }
            }
            native_gates.push_back({address, *source, original, replacement});
            write_native_gate(native_gates.back(), true);
            __android_log_print(ANDROID_LOG_INFO, kTag,
                "Native Dock %s validated at %p live=%08x replacement=%08x",
                label, reinterpret_cast<void *>(address), live, replacement);
        };
        const auto capability = dock_sites.capability.offset;
        const auto &gate_shape = dock_sites.release8_01_03_1383 ? home_native_dock::kRelease8_01_03_1383GateShape
            : dock_sites.shifted ? home_native_dock::kRelease338GateShape : home_native_dock::kGateShape;
        add_gate(capability + 8, gate_shape[2], 0xd503201f, "capability");
        add_gate(dock_sites.support.offset + 8, home_native_dock::kNewerSupportShape[2],
            0x14000001, "support");
        add_gate(bg.offset, 0x37200101, 0x14000008, "background");
        add_gate(dock_sites.layout.offset, 0x37200220, home_native_dock::kNoLabelFallthrough,
            "no-label-layout", home_native_dock::kNoLabelLayoutShape);
        add_gate(dock_sites.offset.offset, 0x37200160, home_native_dock::kNoLabelFallthrough,
            "no-label-offset", dock_sites.shifted_offset ? home_native_dock::kRelease338NoLabelOffsetShape
                : home_native_dock::kNoLabelOffsetShape);
        add_gate(dock_sites.position.offset, 0x372000a0, home_native_dock::kNoLabelFallthrough,
            "no-label-position", home_native_dock::kNoLabelPositionShape);
        const auto selected = dock_sites.family();
        if (selected.status != MatchStatus::unique) {
            miss.native = true;
            continue;
        }
        const auto variant = static_cast<ReleaseVariant>(selected.offset);
        const auto &family = dock_sites.families[selected.offset];
        const bool release8583 = variant != ReleaseVariant::legacy;
        const auto &strategy_shape = dock_sites.release8_01_03_1383 ? home_native_dock::kRelease8_01_03_1383StrategyShape
            : variant == ReleaseVariant::r338 ? home_native_dock::kRelease338StrategyShape
            : variant == ReleaseVariant::r9239 ? home_native_dock::kRelease9239StrategyShape
            : variant == ReleaseVariant::r8593 ? home_native_dock::kRelease8593StrategyShape
            : variant == ReleaseVariant::r8583 ? home_native_dock::kRelease8583StrategyShape
            : home_native_dock::kStrategyShape;
        const auto &glass_shape = dock_sites.release8_01_03_1383 ? home_native_dock::kRelease8_01_03_1383GlassRadiusShape
            : variant == ReleaseVariant::r338 ? home_native_dock::kRelease338GlassRadiusShape
            : variant == ReleaseVariant::r9239 ? home_native_dock::kRelease9239GlassRadiusShape
            : variant == ReleaseVariant::r8593 ? home_native_dock::kRelease8593GlassRadiusShape
            : variant == ReleaseVariant::r8583 ? home_native_dock::kRelease8583GlassRadiusShape
            : home_native_dock::kGlassRadiusShape;
        const auto &advanced_shape = dock_sites.release8_01_03_1383 ? home_native_dock::kRelease8_01_03_1383AdvancedRadiusShape
            : variant == ReleaseVariant::r338 ? home_native_dock::kRelease338AdvancedRadiusShape
            : variant == ReleaseVariant::r9239 ? home_native_dock::kRelease9239AdvancedRadiusShape
            : variant == ReleaseVariant::r8593 ? home_native_dock::kRelease8593AdvancedRadiusShape
            : variant == ReleaseVariant::r8583 ? home_native_dock::kRelease8583AdvancedRadiusShape
            : home_native_dock::kAdvancedRadiusShape;
        const auto &padding_shape = variant == ReleaseVariant::r338 ? home_native_dock::kRelease338PaddingShape
            : variant == ReleaseVariant::r9239 ? home_native_dock::kRelease9239PaddingShape
            : release8583 ? home_native_dock::kRelease8583PaddingShape : home_native_dock::kPaddingShape;
        {
            std::array<uint32_t,109> strategy{};
            std::array<uint32_t,14> gate{};
            if(!nhk::safe_read(family.strategy.offset,std::as_writable_bytes(std::span(strategy)))
                || !nhk::safe_read(capability,std::as_writable_bytes(std::span(gate)))) continue;
            for (const auto &patched : native_gates) {
                if (patched.address == capability + 8 && source_at(generation, patched.address) == patched.source
                    && gate[2] == 0xd503201f) gate[2] = patched.original;
            }
            if (!home_native_dock::matches(std::span(strategy), strategy_shape)
                || !home_native_dock::matches(std::span(gate), gate_shape)) continue;
            // Discover both official class headers from the strategy's allocation
            // calls; class IDs are neither guessed nor pinned to a runtime address.
            const uintptr_t glass_stub=home_native_dock::call_target(family.strategy.offset+44*4,strategy[44]);
            const uintptr_t advanced_stub=home_native_dock::call_target(family.strategy.offset+59*4,strategy[59]);
            const uintptr_t wrapper=home_native_dock::call_target(capability+6*4,gate[6]);
            std::array<uint32_t,6> thunk{};
            std::array<uint32_t,3> a{},b{},old{};
            if(!nhk::safe_read(wrapper,std::as_writable_bytes(std::span(thunk))) || thunk[0]!=0xa9bf79fd
                || thunk[1]!=0xaa0f03fd || (thunk[2]&0xfc000000)!=0x94000000
                || thunk[3]!=0xaa1d03ef || thunk[4]!=0xa8c179fd || thunk[5]!=0xd65f03c0) continue;
            const uintptr_t stub=home_native_dock::call_target(wrapper+8,thunk[2]);
            if(!source_at(generation,glass_stub) || !source_at(generation,advanced_stub) || !source_at(generation,stub)
                || !nhk::safe_read(glass_stub,std::as_writable_bytes(std::span(a)))
                || !nhk::safe_read(advanced_stub,std::as_writable_bytes(std::span(b)))
                || !nhk::safe_read(stub,std::as_writable_bytes(std::span(old)))) continue;
            for(const auto &s:effect_slots) if(s.address==stub && s.native_parameter==1 && source_at(generation,stub)==s.source) old[0]=s.original;
            const auto ah=home_native_dock::class_header(a),bh=home_native_dock::class_header(b),oh=home_native_dock::class_header(old);
            if(!ah || !bh || !oh || *ah==*bh) continue;
            // 3.4's reference resolves the two official 48/32-byte classes.
            // Validate that ABI and the shared allocator in this image before
            // changing the phone stub; never import its class IDs as constants.
            if (release8583 && (((*ah >> 8) & 15) != 3 || ((*bh >> 8) & 15) != 2
                || (*ah >> 12) != (*bh >> 12) + 1
                || home_native_dock::call_target(glass_stub + 8, a[2]) != home_native_dock::call_target(advanced_stub + 8, b[2])
                || home_native_dock::call_target(glass_stub + 8, a[2]) != home_native_dock::call_target(stub + 8, old[2]))) continue;
            const auto add_native=[&](uintptr_t addr,uint32_t original,unsigned role) {
                const auto source=source_at(generation,addr);
                if(!source || source_at(inventory(),addr)!=source || effect_slots.size()>=64
                    || std::ranges::any_of(effect_slots,[&](const EffectSlot &s){return s.address==addr && s.source==*source;})) return;
                auto slot=make_effect(addr,*source,original,0,0,false,false,role);
                if(!slot) return;
                slot->class_headers={*ah,*bh}; publish_effect(*slot,settings);
                if(source_at(inventory(),addr)!=source) return;
                effect_slots.push_back(*slot);
                if (write_effect(*slot,true)) __android_log_print(ANDROID_LOG_INFO, kTag,
                    "Native Dock role=%u installed at %p", role, reinterpret_cast<void *>(addr));
            };
            add_native(stub,old[0],1);
            add_native(family.glass.offset+22*4,glass_shape[22],2);
            add_native(family.advanced.offset+28*4,advanced_shape[28],3);
            if (dock_sites.release8_01_03_1383)
                add_native(family.padding.offset + 8*4, home_native_dock::kRelease8_01_03_1383PaddingShape[8], 4);
            else
                add_native(family.padding.offset + 9*4, padding_shape[9], 4);
        }
    }
}

void update_shortcut_nomask(const std::vector<nhk::ExecutableMapping> &mappings, bool active) {
    for (auto &gate : shortcut_nomask_gates) {
        if (source_at(mappings, gate.address) == gate.source) {
            write_native_gate(gate, active);
        }
    }
    if (!active) return;

    for (const auto &generation : nhk::runtime_generations(mappings)) {
        if (generation.empty()) continue;
        const bool already_installed = std::ranges::any_of(shortcut_nomask_gates, [&](const NativeGate &g) {
            return source_at(generation, g.address) == g.source;
        });
        if (already_installed) continue;

        const auto gen_tag = generation[0].source_at(generation[0].begin, sizeof(uint32_t));
        if (gen_tag && std::ranges::find(shortcut_nomask_missed_sources, *gen_tag) != shortcut_nomask_missed_sources.end()) {
            continue;
        }

        size_t total = 0;
        for (const auto &mapping : generation) total += mapping.end - mapping.begin;
        if (total > nhk::kMaxExecutableCodeBytes) continue;

        bool read_ok = true;
        std::vector<shortcut_nomask::GateSite> matches;
        for (const auto &mapping : generation) {
            const size_t bytes = mapping.end - mapping.begin;
            std::vector<uint32_t> code(bytes / sizeof(uint32_t));
            if (!nhk::safe_read(mapping.begin, std::as_writable_bytes(std::span(code)))) {
                read_ok = false;
                matches.clear();
                break;
            }
            shortcut_nomask::scan_sites(code, mapping.begin, matches);
            if (matches.size() > 1) break;
        }
        if (matches.size() != 1) {
            if (read_ok && gen_tag && shortcut_nomask_missed_sources.size() < 16) {
                shortcut_nomask_missed_sources.push_back(*gen_tag);
                __android_log_print(ANDROID_LOG_WARN, kTag,
                    "Shortcut no-mask gate: expected 1 site, found %zu", matches.size());
            }
            continue;
        }
        if (shortcut_nomask_gates.size() >= kMaxSlots) continue;

        const auto &site = matches[0];
        const auto source = source_at(generation, site.gate_addr);
        if (!source || source_at(inventory(), site.gate_addr) != source) continue;

        uint32_t live = 0;
        if (!nhk::safe_read(site.gate_addr, std::as_writable_bytes(std::span(&live, 1)))
            || live != site.orig_insn) {
            continue;
        }
        const auto branch = allocate_branch(
            site.gate_addr,
            reinterpret_cast<uintptr_t>(shortcut_nomask_gate),
            site.gate_addr + 4);
        if (!branch || source_at(inventory(), site.gate_addr) != source) continue;

        shortcut_nomask_model_off.store(site.model_off, std::memory_order_release);
        shortcut_nomask_pkg_off.store(site.pkg_off, std::memory_order_release);
        shortcut_nomask_id_off.store(site.id_off, std::memory_order_release);
        shortcut_nomask_stock_delta.store(site.stock_delta, std::memory_order_release);
        auto &gate = shortcut_nomask_gates.emplace_back(
            NativeGate{site.gate_addr, *source, site.orig_insn, *branch, 0, "shortcut_nomask"});
        if (write_native_gate(gate, true)) {
            __android_log_print(ANDROID_LOG_INFO, kTag,
                "Shortcut no-mask gate installed at %p model_off=%d pkg_off=%d id_off=%d stock_delta=%d",
                reinterpret_cast<void *>(site.gate_addr), site.model_off, site.pkg_off, site.id_off, site.stock_delta);
        }
    }
}

void *worker(void *) {
    pthread_setname_np(pthread_self(), "hc-folder");
    int previous = -1000;
    bool previous_glass = false;
    bool previous_dock = false;
    bool previous_native_dock = false;
    bool previous_shortcut_nomask_active = false;
    unsigned tick = 0;
    uint32_t previous_menu_request = 0, previous_menu_applied = 0, previous_menu_hit = 0;
    while (true) {
        ensure_companion_libs_initialized();
        const auto snapshot = read_config();
        const auto &settings = snapshot.spacing;
        const auto &material = snapshot.material;
        if (material.enabled != previous_glass || material.dock_enabled != previous_dock
            || material.native_dock_enabled != previous_native_dock) {
            tick = 0;
            __android_log_print(ANDROID_LOG_INFO, kTag,
                "Soft glass enabled=%d; Dock icon offset enabled=%d; Native Dock enabled=%d style=%u",
                material.enabled, material.dock_enabled, material.native_dock_enabled, material.native_dock_style);
            previous_glass = material.enabled;
            previous_dock = material.dock_enabled;
            previous_native_dock = material.native_dock_enabled;
        }
        const int value = settings.enabled ? settings.value : folder_spacing::kDisabledValue;
        folder_spacing_value.store(value, std::memory_order_release);
        if (value != previous) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "Row spacing enabled=%d value=%d dp", settings.enabled, settings.value);
            previous = value;
            tick = 0;
        }
        bool pass_ready = false;
        const bool shortcut_nomask_active = sync_shortcut_nomask_config();
        bool has_shortcut_nomask_gates = !shortcut_nomask_gates.empty();
        bool shortcut_nomask_has_missed = !shortcut_nomask_missed_sources.empty();
        const bool shortcut_nomask_changed = shortcut_nomask_active != previous_shortcut_nomask_active;
        const bool shortcut_nomask_pending =
            shortcut_nomask_active && !has_shortcut_nomask_gates && !shortcut_nomask_has_missed;
        const bool shortcut_nomask_needs_inventory =
            shortcut_nomask_changed
            || shortcut_nomask_pending
            || (shortcut_nomask_active && has_shortcut_nomask_gates && tick % 20 == 0);
        if (settings.enabled || !slots.empty() || material.enabled || material.dock_enabled
            || material.native_dock_enabled || snapshot.multi_split.enabled
            || snapshot.widgets || !widget_gates.empty()
            || snapshot.appearance.enabled() || snapshot.menu.enabled() || appearance_active()
            || snapshot.folder_fullscreen_blur != 0 || folder_fullscreen_blur.load(std::memory_order_relaxed) != 0
            || snapshot.folder_viewport != 0 || folder_viewport_flags.load(std::memory_order_relaxed) != 0
            || !effect_slots.empty() || !native_gates.empty()
            || shortcut_nomask_needs_inventory) {
            const auto mappings = inventory();
            pass_ready = !mappings.empty();
            for (const auto &slot : slots) {
                // Restore discarded COW code only when the original instruction and
                // backing file identity still match. Unknown code is never overwritten.
                if (source_at(mappings, slot.address) == slot.source) write_branch(slot, settings.enabled);
            }
            // The controller may calculate its gap during initial layout. A
            // five-second first retry misses that initialization completely.
            if (settings.enabled && (slots.empty() || tick % 10 == 0)) resolve(mappings);
            if (settings.enabled && slots.empty() && tick % 120 == 0)
                __android_log_print(ANDROID_LOG_WARN, kTag,
                    "Folder resolver pending: mappings=%zu value=%d", mappings.size(), settings.value);
            update_widgets(mappings, snapshot.widgets, tick);
            update_home_appearance(mappings, snapshot.folder_fullscreen_blur, snapshot.folder_viewport, snapshot.appearance, snapshot.menu);
            update_effects(mappings, material, snapshot.multi_split, tick);
            update_shortcut_nomask(mappings, shortcut_nomask_active);
            has_shortcut_nomask_gates = !shortcut_nomask_gates.empty();
            shortcut_nomask_has_missed = !shortcut_nomask_missed_sources.empty();
        } else {
            // An idle pass before libapp was loaded says nothing about the
            // configuration that will be present at load time.
            const std::lock_guard lock(wake_mutex);
            pass_ready = first_load_seen && !load_pending;
        }
        previous_shortcut_nomask_active = shortcut_nomask_active;
        const auto requested = snapshot.menu.color_mode;
        const auto applied = shortcut_color_mode.load(std::memory_order_acquire);
        if (requested != previous_menu_request || applied != previous_menu_applied) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "Shortcut menu color requested=%u applied=%u",
                requested, applied);
            previous_menu_request = requested;
            previous_menu_applied = applied;
            previous_menu_hit = 0;
        }
        const auto hit = shortcut_color_hit.exchange(0, std::memory_order_acquire);
        if (hit && hit != previous_menu_hit && hit == applied) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "Shortcut menu item used color mode=%u", hit);
            previous_menu_hit = hit;
        }
        if (shortcut_nomask_hit.exchange(0, std::memory_order_acquire) != 0) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "Shortcut no-mask gate bypassed applyStyle");
        }
        ++tick;
        const bool waiting_for_app = effect_slots.empty() && native_gates.empty()
            && folder_fullscreen_blur_gates.empty() && folder_edge_blur_gates.empty()
            && !has_shortcut_nomask_gates && !shortcut_nomask_has_missed;
        const useconds_t delay = (waiting_for_app && tick < 200) ? 2000
            : ((settings.enabled && slots.empty()) || (snapshot.multi_split.enabled && native_gates.empty())
                || tick < 40 ? 50000 : 500000);
        // A load during a scan must also trigger an immediate, unthrottled
        // pass. Multiple notifications before that pass need only one scan.
        std::unique_lock lock(wake_mutex);
        if (pass_ready && !first_pass_done) {
            first_pass_done = true;
            first_pass.notify_all();
        }
        if (wake_observer.wait_for(lock, std::chrono::microseconds(delay), [] { return load_pending; })) {
            load_pending = false;
            tick = 0;
        }
    }
    return nullptr;
}
} // namespace

void refresh_home_effects_on_load() {
    std::unique_lock lock(wake_mutex);
    load_pending = true;
    wake_observer.notify_one();
    // Some layout values are read only during Flutter initialization. Give
    // the observer one bounded opportunity before the first frame. Repeated
    // loader callbacks never wait, even if the worker needs the loader lock.
    if (gettid() == getpid() && !first_load_seen) {
        first_load_seen = true;
        first_pass.wait_for(lock, std::chrono::milliseconds(450), [] { return first_pass_done; });
    }
}

void start_folder_spacing() {
    if (started.exchange(true)) return;
    pthread_t thread{};
    if (pthread_create(&thread, nullptr, worker, nullptr) != 0) {
        started.store(false);
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Cannot start folder observer");
    } else {
        pthread_detach(thread);
        __android_log_print(ANDROID_LOG_INFO, kTag, "Folder spacing observer registered");
    }
}
