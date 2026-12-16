// SPDX-License-Identifier: AGPL-3.0-or-later
#include "folder_spacing.h"
#include "home_effects.h"
#include "home_full_glass.h"
#include "home_native_dock.h"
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
#include <cstdio>
#include <cstring>
#include <fstream>
#include <map>
#include <mutex>
#include <optional>
#include <pthread.h>
#include <string>
#include <sys/mman.h>
#include <unistd.h>
#include <vector>

void ensure_companion_libs_initialized();

extern "C" {
alignas(4) std::atomic<int32_t> folder_spacing_value{folder_spacing::kDisabledValue};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> home_icon_value{0};
void home_icon_scale();
void home_icon_scale_338();
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> home_radius_value{0};
void home_thumbnail();
void home_anim();
void home_stacked();
void home_gesture();
void home_gesture_338();
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> home_recents_value{0};
void home_recent_state();
void home_recent_drag();
void shortcut_scene();
void shortcut_static();
void shortcut_static_338();
[[gnu::visibility("hidden")]] std::atomic<int32_t> shortcut_blur{0}, shortcut_dim{100}, shortcut_glass{0};
void folder_spacing_return();
void folder_spacing_return_338();
void folder_fullscreen_blur_style();
void folder_fullscreen_blur_initial();
void folder_fullscreen_blur_owner();
void folder_fullscreen_blur_owner_338();
void folder_fullscreen_blur_window();
void folder_edge_blur_wrap();
void folder_edge_blur_endpoints();
void folder_edge_blur_divider();
void folder_edge_blur_divider_338();
void folder_edge_blur_wrap_338();
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> folder_viewport_flags{0};
[[gnu::visibility("hidden")]] std::atomic<uintptr_t> folder_edge_blur_image_base{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> folder_fullscreen_blur{0};
[[gnu::visibility("hidden")]] alignas(4) uint32_t folder_owns_window_blur = 0; // Dart UI isolate.
void multi_split_support_return();
void widget_support_return();
}
static_assert(sizeof(folder_spacing_value) == sizeof(int32_t));
static_assert(std::atomic<int32_t>::is_always_lock_free);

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
bool appearance_active() {
    if (shortcut_blur.load() || shortcut_dim.load() != 100 || shortcut_glass.load()) return true;
    return home_icon_value.load(std::memory_order_relaxed)
        || home_radius_value.load(std::memory_order_relaxed)
        || home_recents_value.load(std::memory_order_relaxed);
}
std::vector<std::vector<nhk::ExecutableMapping>> widget_rejected_generations;
std::mutex observer_mutex;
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
    return nhk::owned_image_mappings(entries, containers);
}

std::optional<nhk::CodeSource> source_at(const std::vector<nhk::ExecutableMapping> &maps,
                                      uintptr_t address) {
    for (const auto &mapping : maps)
        if (auto source = mapping.source_at(address, sizeof(uint32_t))) return source;
    return {};
}

// One atomic B instruction replaces MOV X0,X22. A permanent, nearby island uses
// an absolute jump to our complete epilogue. No four-word torn patch, relocated
// Dart instructions, saved original trampoline, or retained heap pointers.
std::optional<uint32_t> allocate_branch(uintptr_t target, uintptr_t destination, uintptr_t continuation = 0) {
    const size_t page_size = nhk::host_page_size();
    constexpr intptr_t kReach = 128 * 1024 * 1024;
    for (intptr_t distance = 1024 * 1024; distance < kReach; distance += 1024 * 1024) {
        for (const intptr_t direction : {-1, 1}) {
            const intptr_t hint = static_cast<intptr_t>(nhk::page_down(target)) + direction * distance;
            if (hint <= 0) continue;
            void *page = mmap(reinterpret_cast<void *>(hint), page_size,
                              PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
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
            if (!nhk::safe_read(mapping.begin, std::as_writable_bytes(std::span(code)))) continue;
            for (const auto &slot : slots) {
                if (mapping.source_at(slot.address, 4) != slot.source) continue;
                const size_t at = (slot.address - mapping.begin) / 4;
                if (code[at] == slot.branch) code[at] = folder_spacing::kReturnStart;
            }
            for (size_t i = 0; i + folder_spacing::kFunctionWords <= code.size(); ++i) {
                if (code[i] != 0xa9bf79fd) continue;
                const auto span = std::span(code).subspan(i);
                if (folder_spacing::matches(span)) {
                    matches.push_back({mapping.begin + i * sizeof(uint32_t),
                        folder_spacing::kFunctionWords, folder_spacing::kReturnIndices});
                } else if (folder_spacing::matches_338(span)) {
                    matches.push_back({mapping.begin + i * sizeof(uint32_t),
                        folder_spacing::kRelease9239FunctionWords, folder_spacing::kRelease9239ReturnIndices, true});
                } else if (folder_spacing::matches_9239(span)) {
                    matches.push_back({mapping.begin + i * sizeof(uint32_t),
                        folder_spacing::kRelease9239FunctionWords, folder_spacing::kRelease9239ReturnIndices});
                }
            }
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
        const bool verified = match.shifted ? folder_spacing::matches_338(live)
            : match.words == folder_spacing::kRelease9239FunctionWords
            ? folder_spacing::matches_9239(live) : folder_spacing::matches(live);
        if (!verified) continue;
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
    std::ifstream maps("/proc/self/maps");
    std::vector<home_effects::AddressRange> ranges;
    std::string line;
    while (std::getline(maps, line)) {
        unsigned long long begin = 0, end = 0;
        if (std::sscanf(line.c_str(), "%llx-%llx", &begin, &end) == 2 && end > begin)
            ranges.push_back({static_cast<uintptr_t>(begin), static_cast<uintptr_t>(end)});
    }
    for (uintptr_t hint : home_effects::island_candidates(ranges, target, page_size, page_size * 2)) {
            // MAP_FIXED_NOREPLACE never overwrites a concurrently allocated map.
            // Older kernels may ignore the flag; verify the actual return address.
            void *page = mmap(reinterpret_cast<void *>(hint), page_size * 2,
                PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | 0x100000, -1, 0);
            if (page == MAP_FAILED) continue;
            const uintptr_t address = reinterpret_cast<uintptr_t>(page);
            if (address != hint) { munmap(page, page_size * 2); continue; }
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
    __android_log_print(ANDROID_LOG_WARN, kTag, "No effect island: target=%p gaps=%zu errno=%d",
        reinterpret_cast<void *>(target), ranges.size(), errno);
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

void update_home_appearance(const std::vector<nhk::ExecutableMapping> &mappings,
                        int32_t blur, uint32_t viewport, folder_spacing::Appearance appearance, const folder_spacing::ShortcutMenu &menu) {
    folder_fullscreen_blur.store(blur, std::memory_order_release);
    folder_viewport_flags.store(viewport, std::memory_order_release);
    if (!appearance.icon_tenths) home_icon_value.store(0, std::memory_order_release);
    if (!appearance.radius) home_radius_value.store(0, std::memory_order_release);
    if (!appearance.blur) home_recents_value.store(0, std::memory_order_release);
    if (!menu.blur) shortcut_blur.store(0);
    if (menu.dim == 100) shortcut_dim.store(100);
    if (!menu.glass.enabled) shortcut_glass.store(0);
    if (blur == 0 && viewport == 0 && !appearance.enabled() && !menu.enabled()) return;

    constexpr uintptr_t kBuildId = 0x1d8;
    constexpr std::array<uint8_t, 16> build_id{
        0x4f, 0x1b, 0xda, 0xed, 0x01, 0x1b, 0xbe, 0x71,
        0x56, 0xbd, 0xe6, 0x44, 0x9a, 0x5e, 0xfb, 0x49,
    };
    struct PatchSite {
        uintptr_t offset;
        std::array<uint32_t, 6> preimage;
        void (*entry)();
        const char *label;
    };
    constexpr PatchSite menu_scene[]{
        {0x1780278, {0xfd445620, 0xfc027000, 0xaa1d03ef, 0xa8c179fd, 0xd65f03c0, 0xa9bf79fd},
            shortcut_scene, "shortcut_scene"},
    };
    constexpr PatchSite menu_surface[]{
        {0x14b2e4c, {0xf85c83a1, 0xb800b001, 0xaa1d03ef, 0xa8c179fd, 0xd65f03c0, 0xf85f83a0},
            shortcut_static, "shortcut_static"},
    };
    constexpr PatchSite menu_scene_338[]{
        {0x1061e4c, {0xfd474a20, 0xfc027000, 0xaa1d03ef, 0xa8c179fd, 0xd65f03c0, 0xa9bf79fd},
            shortcut_scene, "shortcut_scene"},
    };
    constexpr PatchSite menu_surface_338[]{
        {0x172b70c, {0xf85c83a1, 0xb800b001, 0xaa1d03ef, 0xa8c179fd, 0xd65f03c0, 0xf85f83a0},
            shortcut_static_338, "shortcut_static_338"},
    };
    constexpr PatchSite icon_sites[]{
        {0x17e28b0, {0xf9435f64, 0x97f220be, 0xaa1d03ef, 0xa8c179fd, 0xd65f03c0, 0xa9bf79fd},
            home_icon_scale, "home_icon_scale"},
    };
    constexpr PatchSite icon_sites_338[]{
        {0x19f2e74, {0xf9435b64, 0x97f3bdf3, 0xaa1d03ef, 0xa8c179fd, 0xd65f03c0, 0xa9bf79fd},
            home_icon_scale_338, "home_icon_scale_338"},
    };
    constexpr PatchSite radius_sites[]{
        {0x11611a4, {0x1e669000, 0xf85f83a0, 0xfc1583a0, 0xb840b001, 0x8b1c8021, 0x6b16003f},
            home_thumbnail, "home_thumbnail"},
        {0x1161e10, {0x14000002, 0x1e669000, 0xfc1e83a0, 0x9421a92f, 0xfc5e83a0, 0xf81f83a0},
            home_anim, "home_anim"},
        {0x1160ca0, {0xf85d83a0, 0x9400003f, 0xfc1d03a0, 0x942650ee, 0xaa0003e1, 0xf85f03a0},
            home_stacked, "home_stacked"},
        {0x10b6b34, {0xaa0f03fd, 0xd10121ef, 0xfc1d83a0, 0xf9403f40, 0xf953e000, 0x6b16001f},
            home_gesture, "home_gesture"},
    };
    constexpr PatchSite radius_sites_338[]{
        {0x140a03c, {0x1e669000, 0xf85f83a0, 0xfc1583a0, 0xb840b001, 0x8b1c8021, 0x6b16003f},
            home_thumbnail, "home_thumbnail"},
        {0x140aba4, {0x14000002, 0x1e669000, 0xfc1e83a0, 0x941e7f8a, 0xfc5e83a0, 0xf81f83a0},
            home_anim, "home_anim"},
        {0x1409b38, {0xf85d83a0, 0x9400003f, 0xfc1d03a0, 0x942519ae, 0xaa0003e1, 0xf85f03a0},
            home_stacked, "home_stacked"},
        {0x1365f24, {0xaa0f03fd, 0xd10121ef, 0xfc1d83a0, 0xf9403f40, 0xf955b800, 0x6b16001f},
            home_gesture_338, "home_gesture_338"},
    };
    constexpr PatchSite recents_sites[]{
        {0x177eed0, {0x9411cbb6, 0xfc5f83a0, 0xfc007000, 0x1e6e1000, 0xfc00f000, 0xf801701f},
            home_recent_state, "home_recent_state"},
        {0x1782c68, {0xfc1f83a3, 0x97fff0a8, 0x4ea01c02, 0xfc5f83a1, 0x1e6c1000, 0x1e600823},
            home_recent_drag, "home_recent_drag"},
    };
    constexpr PatchSite recents_sites_338[]{
        {0x1061854, {0x94322d7a, 0xfc5f83a0, 0xfc007000, 0x1e6e1000, 0xfc00f000, 0xf801701f},
            home_recent_state, "home_recent_state"},
        {0x10647e8, {0xfc1f83a3, 0x97fff429, 0x4ea01c02, 0xfc5f83a1, 0x1e6c1000, 0x1e600823},
            home_recent_drag, "home_recent_drag"},
    };
    constexpr PatchSite blur_sites[]{
        {0x9a1a80, {0xaa0f03fd, 0xd100e1ef, 0xfc1d83a0, 0xb8413080, 0xb841f081, 0x8b1c8021},
            folder_fullscreen_blur_owner, "Folder window blur owner"},
        {0x9a1ed0, {0xfc407000, 0x9400008b, 0xaa0003e1, 0x9400000c, 0xaa1603e0, 0xaa1d03ef},
            folder_fullscreen_blur_window, "Folder window blur radius"},
        {0xa7fbdc, {0xf85f03a1, 0xb8017001, 0xaa1d03ef, 0xa8c179fd, 0xd65f03c0, 0x3c9f0de0},
            folder_fullscreen_blur_style, "Folder full-screen blur radius"},
        {0x1479890, {0xfc5e83a0, 0xf81f03a0, 0xfc007000, 0xfc00f000, 0x910082c1, 0xb801b001},
            folder_fullscreen_blur_initial, "Folder initial blur radius"},
    };
    // 338 shares the blur object and return ABI, but the folder caller now
    // precedes fastBlur.
    constexpr std::array<uint8_t, 16> build_id_338{
        0x4f, 0x1b, 0xda, 0xed, 0x6e, 0x39, 0xb0, 0x0f,
        0xfb, 0x2d, 0xd5, 0xed, 0xd6, 0x58, 0x36, 0x91,
    };
    constexpr PatchSite blur_sites_338[]{
        {0xa3cf50, blur_sites[0].preimage, folder_fullscreen_blur_owner_338, "Folder window blur owner"},
        {0xa3d39c, blur_sites[1].preimage, folder_fullscreen_blur_window, "Folder window blur radius"},
        {0xa3ef9c, blur_sites[2].preimage, folder_fullscreen_blur_style, "Folder full-screen blur radius"},
        {0x106d398, blur_sites[3].preimage, folder_fullscreen_blur_initial, "Folder initial blur radius"},
    };
    constexpr PatchSite edge_sites[]{
        {0x1505748, {0xfc5c03a0, 0xfc00f000, 0xf85f83a1, 0xfc42f020, 0xfc437021, 0xf85f03b0},
            folder_edge_blur_endpoints, "Folder gradient endpoints"},
        {0x147cd10, {0xb800f040, 0xf85f03a0, 0xb800b040, 0x91409b61, 0xf9445021, 0x94156550},
            folder_edge_blur_divider, "Folder grid divider"},
        {0x147d8bc, {0xb8013060, 0xf85c03a0, 0xb800b060, 0x9143c361, 0xf9418421, 0xaa1603e2},
            folder_edge_blur_wrap, "Folder gradient viewport"},
    };
    constexpr PatchSite edge_sites_338[]{
        {0x177e3c8, {0xfc5c03a0, 0xfc00f000, 0xf85f83a1, 0xfc42f020, 0xfc437021, 0xf85f03b0},
            folder_edge_blur_endpoints, "Folder gradient endpoints"},
        {0x16f4f38, {0xb800f040, 0xf85f03a0, 0xb800b040, 0x9140af61, 0xf946f821, 0x9413e69b},
            folder_edge_blur_divider_338, "Folder grid divider"},
        {0x16f5ae4, {0xb8013060, 0xf85c03a0, 0xb800b060, 0x9143f361, 0xf9450c21, 0xaa1603e2},
            folder_edge_blur_wrap_338, "Folder gradient viewport"},
    };
    for (const auto &map : mappings) {
        const auto generation = nhk::generation_key(map);
        if (!generation) continue;
        const auto base = generation->load_bias;
        if (base > UINTPTR_MAX - icon_sites_338[0].offset - 16) continue;
        std::array<uint8_t, build_id.size()> live_id{};
        if (!nhk::safe_read(base + kBuildId, std::as_writable_bytes(std::span(live_id)))) continue;
        const bool release338 = live_id == build_id_338;
        if (live_id != build_id && !release338) continue;
        const auto &edges = release338 ? edge_sites_338 : edge_sites;
        const auto &fullscreen = release338 ? blur_sites_338 : blur_sites;
        const auto anchor = viewport ? edges[2].offset : fullscreen[0].offset;
        const auto source = map.source_at(base + anchor, sizeof(uint32_t));
        if (!source || source->file_offset != anchor) continue;
        auto install_gate = [&](auto &gates, size_t limit, uintptr_t offset, const auto &shape,
                                uintptr_t destination, const char *label) {
            const auto site = static_cast<uintptr_t>(base + offset);
            const auto site_source = source_at(mappings, site);
            if (!site_source || site_source->inode != source->inode
                || site_source->device_major != source->device_major
                || site_source->device_minor != source->device_minor
                || site_source->file_offset != offset) return false;
            auto gate = std::ranges::find_if(gates, [&](const NativeGate &candidate) {
                return candidate.address == site && candidate.source == *site_source;
            });
            if (gate != gates.end()) return write_native_gate(*gate, true);
            if (gates.size() >= limit) return false;
            auto live = shape;
            if (!nhk::safe_read(site - 8, std::as_writable_bytes(std::span(live)))
                || live != shape) return false;
            const auto branch = allocate_branch(site, destination, site + 4);
            if (!branch || source_at(inventory(), site) != site_source) return false;
            return write_native_gate(gates.emplace_back(NativeGate{
                site, *site_source, shape[2], *branch, 0, label,
            }), true);
        };
        const auto install_sites = [&](auto &gates, const auto &sites) {
            return std::ranges::all_of(sites, [&](const auto &site) {
                return install_gate(gates, kMaxSlots * std::size(sites), site.offset, site.preimage,
                                    reinterpret_cast<uintptr_t>(site.entry), site.label);
            });
        };
        if ((menu.blur || menu.dim != 100) &&
            install_sites(menu_scene_gates, release338 ? menu_scene_338 : menu_scene)) {
            shortcut_blur.store(menu.blur);
            shortcut_dim.store(menu.dim);
        }
        if (menu.glass.enabled && install_sites(menu_surface_gates, release338 ? menu_surface_338 : menu_surface))
            shortcut_glass.store(1);
        if (appearance.icon_tenths && install_sites(icon_gates, release338 ? icon_sites_338 : icon_sites))
            home_icon_value.store(appearance.icon_tenths, std::memory_order_release);
        if (appearance.radius && install_sites(radius_gates, release338 ? radius_sites_338 : radius_sites))
            home_radius_value.store(appearance.radius, std::memory_order_release);
        if ((blur || appearance.blur) && install_sites(window_blur_gates, std::span(fullscreen).first<2>())) {
            if (blur) install_sites(folder_fullscreen_blur_gates, std::span(fullscreen).subspan<2>());
            if (appearance.blur && install_sites(recents_gates, release338 ? recents_sites_338 : recents_sites))
                home_recents_value.store(appearance.blur, std::memory_order_release);
        }
        // Install the wrapper last. The masked grid is the only non-positioned child.
        if (viewport) {
            if (install_sites(folder_edge_blur_gates, edges)) {
                folder_edge_blur_image_base.store(base, std::memory_order_release);
            } else if (folder_edge_blur_image_base.load(std::memory_order_relaxed) == base) {
                folder_edge_blur_image_base.store(0, std::memory_order_release);
            }
        }
    }
}


// Resolve reviewed Dart functions as complete preimages. Normalize only patches
// owned by this implementation with the same backing file identity.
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
        if (std::ranges::find(widget_rejected_generations, generation) != widget_rejected_generations.end()) continue;
        if (std::ranges::count_if(widget_gates, [&](const NativeGate &g) {
            return source_at(generation, g.address) == g.source;
        }) == 3) continue;
        size_t total = 0;
        for (const auto &m : generation) total += m.end - m.begin;
        if (total > nhk::kMaxExecutableCodeBytes) continue;
        struct Match { uintptr_t base; const home_widgets::Profile *profile; };
        std::vector<Match> matches;
        const auto preimage = [&](uintptr_t address, size_t size, uint64_t hash) {
            std::vector<uint32_t> words(size / 4);
            if (!source_at(generation, address) || !source_at(generation, address + size - 4)
                || !nhk::safe_read(address, std::as_writable_bytes(std::span(words)))) return false;
            for (const auto &gate : widget_gates)
                if (gate.address >= address && gate.address < address + size
                    && source_at(generation, gate.address) == gate.source
                    && words[(gate.address - address) / 4] == gate.replacement)
                    words[(gate.address - address) / 4] = gate.original;
            uint64_t h = 14695981039346656037ULL;
            for (const auto byte : std::as_bytes(std::span(words))) h = (h ^ std::to_integer<uint8_t>(byte)) * 1099511628211ULL;
            return h == hash;
        };
        for (const auto &m : generation) {
            std::vector<uint32_t> code((m.end - m.begin) / 4);
            if (!nhk::safe_read(m.begin, std::as_writable_bytes(std::span(code)))) continue;
            for (size_t i = 0; i + 8 <= code.size(); ++i) {
                if (code[i] != 0xa9bf79fd) continue;
                for (const auto &p : home_widgets::profiles) {
                    if (!std::equal(p.anchor.begin(), p.anchor.end(), code.begin() + i)) continue;
                    const uintptr_t address = m.begin + i * 4;
                    if (address < p.support) continue;
                    const uintptr_t base = address - p.support;
                    if (preimage(address, p.support_size, p.support_hash)
                        && preimage(base + p.picker, p.picker_size, p.picker_hash)) matches.push_back({base, &p});
                }
            }
        }
        if (matches.size() != 1) {
            // Unknown images are scanned once per mapping generation, rather
            // than allocating/scanning their complete code every five seconds.
            if (widget_rejected_generations.size() < nhk::kMaxExecutableMappings)
                widget_rejected_generations.push_back(generation);
            __android_log_print(ANDROID_LOG_WARN, kTag, "Widget Dart profile rejected: matches=%zu", matches.size());
            continue;
        }
        const auto &[base, profile] = matches[0];
        const auto add = [&](uintptr_t address, uint32_t original, uint32_t replacement, uint32_t mask) {
            const auto source = source_at(generation, address);
            if (!source || source_at(inventory(), address) != source
                || std::ranges::any_of(widget_gates, [&](const NativeGate &g) { return g.address == address && g.source == *source; })) return;
            widget_gates.push_back({address, *source, original, replacement, 0, "Widgets", false, mask});
        };
        for (const auto offset : profile->returns) {
            const uintptr_t address = base + profile->support + offset;
            if (std::ranges::any_of(widget_gates, [&](const NativeGate &g) { return g.address == address && source_at(generation,address) == g.source; })) continue;
            if (auto branch = allocate_branch(address, reinterpret_cast<uintptr_t>(widget_support_return)))
                add(address, 0xaa1d03ef, *branch, 1);
        }
        // TBNZ false -> Android inclusion. NOP falls through into the MIUI
        // exclusion path and hides providers. Preserve the false successor.
        add(base + profile->picker + profile->picker_gate, 0x37200a00, 0x14000050, 6);
    }
}

bool multi_split_entry_matches(std::span<const uint32_t> code) {
    if (code.size() < 12) return false;
    // The Dart pool loads are image-specific. Keep the stable frame, null
    // singleton compare, and return epilogue; the call displacement is masked.
    if (code[0] != 0xa9bf79fd || code[1] != 0xaa0f03fd
        || (code[2] & 0xffc00000) != 0xf9400000
        || (code[3] & 0xffc00000) != 0xf9400000
        || (code[4] & 0xffc00000) != 0xf9400000
        || (code[5] & 0xffe0001f) != 0xeb00001f
        || (code[6] & 0xff00001f) != 0x54000000
        || (code[8] & 0xfc000000) != 0x94000000
        || (code[9] & 0xffc00000) != 0xb8400000) return false;
    return true;
}

void resolve_multi_split(const std::vector<nhk::ExecutableMapping> &mappings) {
    for (const auto &generation : nhk::runtime_generations(mappings)) {
        std::vector<uintptr_t> supports, release8583_supports;
        for (const auto &mapping : generation) {
            const size_t bytes = mapping.end - mapping.begin;
            if (bytes < home_native_dock::kNewerSupportShape.size() * 4) continue;
            std::vector<uint32_t> code(bytes / sizeof(uint32_t));
            if (!nhk::safe_read(mapping.begin, std::as_writable_bytes(std::span(code)))) continue;
            for (const auto &gate : native_gates) {
                if (mapping.source_at(gate.address, 4) != gate.source) continue;
                const size_t at = (gate.address - mapping.begin) / 4;
                if (code[at] == gate.replacement) code[at] = gate.original;
            }
            for (size_t i = 0; i + home_native_dock::kNewerSupportShape.size() <= code.size(); ++i) {
                const auto span = std::span(code).subspan(i);
                if (home_native_dock::matches(span, home_native_dock::kNewerSupportShape))
                    supports.push_back(mapping.begin + i * sizeof(uint32_t));
                if (home_native_dock::matches(span, home_native_dock::kRelease8583SupportShape))
                    release8583_supports.push_back(mapping.begin + i * sizeof(uint32_t));
            }
        }
        const auto install_target = [&](uintptr_t target, const char *label) {
            std::array<uint32_t, 12> live{};
            const auto source = source_at(generation, target);
            if (!source || !nhk::safe_read(target, std::as_writable_bytes(std::span(live)))
                || !multi_split_entry_matches(live)) return;
            if (std::ranges::any_of(native_gates, [&](const NativeGate &gate) {
                    return gate.address == target && gate.source == *source;
                })) return;
            const auto branch = allocate_branch(target, reinterpret_cast<uintptr_t>(multi_split_support_return));
            if (!branch || source_at(inventory(), target) != source) return;
            native_gates.push_back({target, *source, live[0], *branch, 0, "Multiple split", true});
            __android_log_print(ANDROID_LOG_INFO, kTag,
                "Multiple split support resolver matched %s at %p", label, reinterpret_cast<void *>(target));
        };
        if (supports.size() == 1 && supports[0] >= home_native_dock::kNewestSupportRva) {
            const uintptr_t base = supports[0] - home_native_dock::kNewestSupportRva;
            install_target(base + 0x1690b5c, "8.01.02.7748");
        }
        if (release8583_supports.size() == 1) {
            struct ReleaseMultiSplit {
                uintptr_t support, background, layout, offset, position, target;
                const char *label;
            };
            constexpr std::array candidates{
                ReleaseMultiSplit{home_native_dock::kRelease8583SupportRva,
                    home_native_dock::kRelease8583BackgroundGateRva,
                    home_native_dock::kRelease8583NoLabelLayoutGateRva,
                    home_native_dock::kRelease8583NoLabelOffsetGateRva,
                    home_native_dock::kRelease8583NoLabelPositionGateRva, 0x16f85ec, "8.01.02.8583"},
                ReleaseMultiSplit{home_native_dock::kRelease8593SupportRva,
                    home_native_dock::kRelease8593BackgroundGateRva,
                    home_native_dock::kRelease8593NoLabelLayoutGateRva,
                    home_native_dock::kRelease8593NoLabelOffsetGateRva,
                    home_native_dock::kRelease8593NoLabelPositionGateRva, 0x16fa088, "8.01.02.8593"},
                ReleaseMultiSplit{home_native_dock::kRelease9239SupportRva,
                    home_native_dock::kRelease9239BackgroundGateRva,
                    home_native_dock::kRelease9239NoLabelLayoutGateRva,
                    home_native_dock::kRelease9239NoLabelOffsetGateRva,
                    home_native_dock::kRelease9239NoLabelPositionGateRva, 0x16e8398, "8.01.02.9239"},
                ReleaseMultiSplit{home_native_dock::kRelease338SupportRva,
                    home_native_dock::kRelease338BackgroundGateRva,
                    home_native_dock::kRelease338NoLabelLayoutGateRva,
                    home_native_dock::kRelease338NoLabelOffsetGateRva,
                    home_native_dock::kRelease338NoLabelPositionGateRva, 0x19290a4, "8.01.03.338"},
            };
            const ReleaseMultiSplit *selected = nullptr;
            for (const auto &candidate : candidates) {
                if (release8583_supports[0] < candidate.support) continue;
                const uintptr_t base = release8583_supports[0] - candidate.support;
                const std::array<std::pair<uintptr_t, uint32_t>, 4> checks{{
                    {base + candidate.background, 0x37200101},
                    {base + candidate.layout, 0x37200220},
                    {base + candidate.offset, 0x37200160},
                    {base + candidate.position, 0x372000a0},
                }};
                bool valid = true;
                for (const auto &[address, expected] : checks) {
                    uint32_t live = 0;
                    if (!source_at(generation, address)
                        || !nhk::safe_read(address, std::as_writable_bytes(std::span(&live, 1)))) {
                        valid = false;
                        break;
                    }
                    for (const auto &gate : native_gates)
                        if (gate.address == address && source_at(generation, address) == gate.source
                            && live == gate.replacement) live = gate.original;
                    if (live != expected) { valid = false; break; }
                }
                if (valid) {
                    if (selected) { selected = nullptr; break; }
                    selected = &candidate;
                }
            }
            if (selected) {
                const uintptr_t base = release8583_supports[0] - selected->support;
                install_target(base + selected->target, selected->label);
            }
        }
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

void install_full_glass(uintptr_t v7, const std::vector<nhk::ExecutableMapping> &generation,
        const folder_spacing::MaterialSettings &settings) {
    using namespace home_full_glass;
    uintptr_t base = 0;
    const Profile *selected = nullptr;
    const auto verify = [&](uintptr_t rva, const auto &shape) {
        std::vector<uint32_t> live(shape.size());
        if (!source_at(generation, base+rva) || !nhk::safe_read(base+rva, std::as_writable_bytes(std::span(live)))) return false;
        for (const auto &slot : full_glass_slots) {
            if (slot.address < base+rva || slot.address >= base+rva+live.size()*4
                || source_at(generation,slot.address) != slot.source) continue;
            auto &word = live[(slot.address-base-rva)/4];
            if (word == slot.branch) word = slot.original;
        }
        return home_full_glass::matches(live,shape);
    };
    for (const auto &candidate : kProfiles) {
        if (v7 < candidate.v7) continue;
        base = v7 - candidate.v7;
        if (verify(candidate.constructor, *candidate.constructor_shape)
            && verify(candidate.factory_tail, *candidate.factory_tail_shape)
            && verify(candidate.dark_call, candidate.dark_shape)
            && verify(candidate.light_call, candidate.light_shape)) {
            if (selected) return; // Refuse an ambiguous profile.
            selected = &candidate;
        }
    }
    if (!selected) return;
    const auto &profile = *selected;
    base = v7 - profile.v7;
    // Confirm both Dock builders call this factory, and the factory this exact
    // constructor. A BL-shaped instruction alone is not an ABI proof.
    for (const auto &[rva, target] : std::array<std::pair<uintptr_t,uintptr_t>,3>{{
            {profile.dark_return-4,profile.factory}, {profile.light_return-4,profile.factory}, {profile.factory_call,profile.constructor}}}) {
        uint32_t call=0;
        if (!nhk::safe_read(base+rva,std::as_writable_bytes(std::span(&call,1)))
            || home_native_dock::call_target(base+rva,call) != base+target) return;
    }
    for (const auto &field : kFields) {
        const uintptr_t address=base+profile.constructor+field.index*4;
        const auto source=source_at(generation,address);
        if (!source || full_glass_slots.size() >= 60 || std::ranges::any_of(full_glass_slots,[&](const EffectSlot &s) {
                return s.address==address && s.source==*source;
            })) continue;
        uint32_t live=0;
        if (source_at(inventory(),address)!=source || !nhk::safe_read(address,std::as_writable_bytes(std::span(&live,1)))
            || live!=(*profile.constructor_shape)[field.index]) continue;
        auto slot=make_effect(address,*source,live,field.parameter,field.reg,false,false,5);
        if (!slot) continue;
        __atomic_store_n(slot->data+10,uint64_t{base+profile.dark_return},__ATOMIC_RELEASE);
        __atomic_store_n(slot->data+11,uint64_t{base+profile.light_return},__ATOMIC_RELEASE);
        __atomic_store_n(slot->data+12,uint64_t{base+profile.factory_call+4},__ATOMIC_RELEASE);
        const uint64_t widget_class = profile.constructor == 0x10d5630 ? 0x22b1
            : profile.constructor == 0x1384094 ? 0x24a9 : 0;
        __atomic_store_n(slot->data+13,widget_class,__ATOMIC_RELEASE);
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
    for (const auto &generation : nhk::runtime_generations(mappings)) {
        size_t total = 0;
        for (const auto &mapping : generation) total += mapping.end - mapping.begin;
        if (total > nhk::kMaxExecutableCodeBytes) continue;
        const auto known = [&](bool dock) {
            return std::ranges::count_if(effect_slots, [&](const EffectSlot &slot) {
                return slot.native_parameter == 0 && slot.dock == dock && source_at(generation, slot.address) == slot.source;
            });
        };
        const bool need_glass = settings.enabled && known(false) != home_effects::kGlassFields.size();
        const bool need_full = full_enabled && std::ranges::count_if(full_glass_slots,[&](const EffectSlot &s) {
            return source_at(generation,s.address)==s.source;
        }) != home_full_glass::kFields.size();
        const bool need_dock = settings.dock_enabled && known(true) != 1;
        const bool need_native = settings.native_dock_enabled && std::ranges::count_if(effect_slots, [&](const EffectSlot &s) {
            return s.native_parameter != 0 && source_at(generation,s.address) == s.source;
        }) != 4;
        if (!need_glass && !need_dock && !need_native && !need_full) continue;
        std::vector<uintptr_t> glass, gates, supports, new_supports, newer_supports, strategies, glass_radii, advanced_radii, paddings;
        struct DockOffset { uintptr_t address; std::span<const uint32_t> shape; size_t index; };
        std::vector<DockOffset> dock;
        std::vector<uintptr_t> release338_gates;
        std::vector<uintptr_t> release8583_supports;
        std::vector<uintptr_t> release8583_strategies, release8583_glass_radii,
            release8583_advanced_radii, release8583_paddings;
        std::vector<uintptr_t> release8593_strategies, release8593_glass_radii, release8593_advanced_radii;
        std::vector<uintptr_t> release9239_strategies, release9239_glass_radii,
            release9239_advanced_radii, release9239_paddings;
        std::vector<uintptr_t> release338_strategies, release338_glass_radii,
            release338_advanced_radii, release338_paddings;
        for (const auto &mapping : generation) {
            std::vector<uint32_t> code((mapping.end - mapping.begin) / 4);
            if (!nhk::safe_read(mapping.begin, std::as_writable_bytes(std::span(code)))) continue;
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
            for (size_t i = 0; i < code.size(); ++i) {
                const auto candidate = std::span(code).subspan(i);
                if (need_native && code[i] == home_native_dock::kGateShape[0]
                    && home_native_dock::matches(candidate,home_native_dock::kGateShape)) gates.push_back(mapping.begin+i*4);
                if (need_native && code[i] == home_native_dock::kRelease338GateShape[0]
                    && home_native_dock::matches(candidate, home_native_dock::kRelease338GateShape))
                    release338_gates.push_back(mapping.begin + i * 4);
                if (need_native && code[i] == home_native_dock::kSupportShape[0]
                    && home_native_dock::matches(candidate,home_native_dock::kSupportShape)) supports.push_back(mapping.begin+i*4);
                if (need_native && code[i] == home_native_dock::kNewSupportShape[0]
                    && home_native_dock::matches(candidate,home_native_dock::kNewSupportShape)) new_supports.push_back(mapping.begin+i*4);
                if (need_native && code[i] == home_native_dock::kNewerSupportShape[0]
                    && home_native_dock::matches(candidate,home_native_dock::kNewerSupportShape)) newer_supports.push_back(mapping.begin+i*4);
                if (need_native && code[i] == home_native_dock::kRelease8583SupportShape[0]
                    && home_native_dock::matches(candidate,home_native_dock::kRelease8583SupportShape))
                    release8583_supports.push_back(mapping.begin+i*4);
                if (code[i] != 0xa9bf79fd) continue;
                if ((need_glass || need_full) && home_effects::matches_glass(candidate)) glass.push_back(mapping.begin + i * 4);
                if (need_dock) {
                    if (home_effects::matches_dock(candidate)) dock.push_back({mapping.begin + i * 4, home_effects::kDockShape, home_effects::kDockReturnIndex});
                    else if (home_effects::matches_dock_9239(candidate)) dock.push_back({mapping.begin + i * 4, home_effects::kRelease9239DockShape, home_effects::kRelease9239DockReturnIndex});
                    else if (home_effects::matches_dock_shape(candidate, home_effects::kRelease338DockShape))
                        dock.push_back({mapping.begin + i * 4, home_effects::kRelease338DockShape, home_effects::kRelease9239DockReturnIndex});
                }
                if (need_native) {
                    if(home_native_dock::matches(candidate,home_native_dock::kStrategyShape)) strategies.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kGlassRadiusShape)) glass_radii.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kAdvancedRadiusShape)) advanced_radii.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kPaddingShape)) paddings.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease8583StrategyShape)) release8583_strategies.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease8583GlassRadiusShape)) release8583_glass_radii.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease8583AdvancedRadiusShape)) release8583_advanced_radii.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease8583PaddingShape)) release8583_paddings.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease8593StrategyShape)) release8593_strategies.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease8593GlassRadiusShape)) release8593_glass_radii.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease8593AdvancedRadiusShape)) release8593_advanced_radii.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease9239StrategyShape)) release9239_strategies.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease9239GlassRadiusShape)) release9239_glass_radii.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease9239AdvancedRadiusShape)) release9239_advanced_radii.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease9239PaddingShape)) release9239_paddings.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease338StrategyShape)) release338_strategies.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease338GlassRadiusShape)) release338_glass_radii.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease338AdvancedRadiusShape)) release338_advanced_radii.push_back(mapping.begin+i*4);
                    if(home_native_dock::matches(candidate,home_native_dock::kRelease338PaddingShape)) release338_paddings.push_back(mapping.begin+i*4);
                }
            }
        }
        if (need_native)
            __android_log_print(ANDROID_LOG_INFO, kTag,
                "Native Dock scan: legacy_gates=%zu legacy_support=%zu new_support=%zu newer_support=%zu release8583_support=%zu strategies=%zu radius=%zu advanced=%zu padding=%zu",
                gates.size(), supports.size(), new_supports.size(), newer_supports.size(), release8583_supports.size(),
                strategies.size(), glass_radii.size(), advanced_radii.size(), paddings.size());
        // Refuse unsupported/ambiguous bodies; never derive an address from
        // load_bias, which includes the ZIP container offset for APK images.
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
        if (need_full && glass.size()==1) install_full_glass(glass[0],generation,settings);
        if (need_glass && glass.size() == 1) for (const auto &field : home_effects::kGlassFields)
            install(glass[0], std::span(home_effects::kGlassShape), field.index, field.parameter, field.reg, field.refractive_index, false);
        if (dock.size() == 1) {
            install(dock[0].address, dock[0].shape, dock[0].index, 0, 0, false, true);
        }
        // The Dock capability branch is independent from the optional
        // material parameter constructors. Install it as soon as its unique
        // guarded body is found; requiring every secondary body used to make
        // the native Dock silently miss on this launcher build.
        if (need_native && gates.size() == 1) {
            const uintptr_t address = gates[0] + 2 * 4;
            const auto source = source_at(generation, address);
            if (source && source_at(inventory(), address) == source
                && !std::ranges::any_of(native_gates, [&](const NativeGate &s) {
                    return s.address == address && s.source == *source;
                })) {
                native_gates.push_back({address, *source, home_native_dock::kGateShape[2], 0xd503201f});
                __android_log_print(ANDROID_LOG_INFO, kTag,
                    "Native Dock capability gate found at %p", reinterpret_cast<void *>(address));
            }
        }
        if (need_native && supports.size() == 1) {
            const uintptr_t address = supports[0] + 2 * 4;
            const auto source = source_at(generation, address);
            if (source && source_at(inventory(), address) == source
                && !std::ranges::any_of(native_gates, [&](const NativeGate &s) {
                    return s.address == address && s.source == *source;
                })) {
                native_gates.push_back({address, *source, home_native_dock::kSupportShape[2], 0xd503201f});
                __android_log_print(ANDROID_LOG_INFO, kTag,
                    "Native Dock support predicate found at %p", reinterpret_cast<void *>(address));
            }
        }
        // 8.01.02.6245 and later keep the same support predicate semantics but
        // moved the actual Dock background decision into _DockBackgroundViewState.build.
        // Anchor the new targets to that predicate instead of guessing a load bias.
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
            __android_log_print(ANDROID_LOG_INFO, kTag,
                "Native Dock %s validated at %p live=%08x replacement=%08x",
                label, reinterpret_cast<void *>(address), live, replacement);
        };
        if (need_native && new_supports.size() == 1) {
            const uintptr_t base = new_supports[0] - home_native_dock::kNewSupportRva;
            // The support predicate's TBZ branches to the fallback object when
            // the capability bit is clear. Jump over that fallback to the
            // supported object path (the ADD immediately after TBZ). The old
            // +3 target entered the fallback path and made the Dock invisible
            // on the new launcher.
            add_gate(new_supports[0] + 8, home_native_dock::kNewSupportShape[2], 0x14000001, "support");
            add_gate(base + home_native_dock::kNewBackgroundGateRva, 0x37200101, 0x14000008, "background");
            // The new launcher computes the Dock bounds through backgroundLayout.
            // Select Dart true's fallthrough in all three Dock-only callers.
            add_gate(base + home_native_dock::kNewNoLabelLayoutGateRva, 0x37200220,
                home_native_dock::kNoLabelFallthrough, "no-label-layout", home_native_dock::kNoLabelLayoutShape);
            add_gate(base + home_native_dock::kNewNoLabelOffsetGateRva, 0x37200160,
                home_native_dock::kNoLabelFallthrough, "no-label-offset", home_native_dock::kNoLabelOffsetShape);
            add_gate(base + home_native_dock::kNewNoLabelPositionGateRva, 0x372000a0,
                home_native_dock::kNoLabelFallthrough, "no-label-position", home_native_dock::kNoLabelPositionShape);
        }
        // 8.01.02.7722 keeps the same generated bodies, but the support
        // predicate and background builder moved. Resolve the newer anchor from
        // its own signature instead of applying old RVAs to the wrong image.
        if (need_native && newer_supports.size() == 1) {
            struct LayoutRvas {
                uintptr_t support;
                uintptr_t background;
                uintptr_t layout;
                uintptr_t offset;
                uintptr_t position;
                const char *label;
            };
            const std::array candidates{
                LayoutRvas{home_native_dock::kNewerSupportRva,
                    home_native_dock::kNewerBackgroundGateRva,
                    home_native_dock::kNewerNoLabelLayoutGateRva,
                    home_native_dock::kNewerNoLabelOffsetGateRva,
                    home_native_dock::kNewerNoLabelPositionGateRva, "8.01.02.7722"},
                LayoutRvas{home_native_dock::kNewestSupportRva,
                    home_native_dock::kNewestBackgroundGateRva,
                    home_native_dock::kNewestNoLabelLayoutGateRva,
                    home_native_dock::kNewestNoLabelOffsetGateRva,
                    home_native_dock::kNewestNoLabelPositionGateRva, "8.01.02.7748"},
            };
            const auto valid_candidate = [&](const LayoutRvas &rvas) {
                if (newer_supports[0] < rvas.support) return false;
                const uintptr_t base = newer_supports[0] - rvas.support;
                const std::array<std::pair<uintptr_t, uint32_t>, 4> checks{{
                    {base + rvas.background, 0x37200101},
                    {base + rvas.layout, 0x37200220},
                    {base + rvas.offset, 0x37200160},
                    {base + rvas.position, 0x372000a0},
                }};
                for (const auto &[address, expected] : checks) {
                    uint32_t live = 0;
                    if (!source_at(generation, address)
                        || source_at(inventory(), address) != source_at(generation, address)
                        || !nhk::safe_read(address, std::as_writable_bytes(std::span(&live, 1)))
                        || live != expected) return false;
                }
                return true;
            };
            const LayoutRvas *selected = nullptr;
            for (const auto &candidate : candidates) {
                if (valid_candidate(candidate)) {
                    selected = &candidate;
                    break;
                }
            }
            if (!selected) {
                __android_log_print(ANDROID_LOG_WARN, kTag,
                    "Native Dock support matched but no known layout variant validated at %p",
                    reinterpret_cast<void *>(newer_supports[0]));
                continue;
            }
            const uintptr_t base = newer_supports[0] - selected->support;
            __android_log_print(ANDROID_LOG_INFO, kTag,
                "Native Dock layout variant %s validated (base=%p)", selected->label,
                reinterpret_cast<void *>(base));
            add_gate(newer_supports[0] + 8, home_native_dock::kNewerSupportShape[2], 0x14000001, "support");
            add_gate(base + selected->background, 0x37200101, 0x14000008, "background");
            add_gate(base + selected->layout, 0x37200220,
                home_native_dock::kNoLabelFallthrough, "no-label-layout", home_native_dock::kNoLabelLayoutShape);
            add_gate(base + selected->offset, 0x37200160,
                home_native_dock::kNoLabelFallthrough, "no-label-offset", home_native_dock::kNoLabelOffsetShape);
            add_gate(base + selected->position, 0x372000a0,
                home_native_dock::kNoLabelFallthrough, "no-label-position", home_native_dock::kNoLabelPositionShape);
        }
        // 8583, 8593, 9239 and 338 share the support bytes. Choose exactly one complete
        // layout; a shared predicate alone must never select another image's RVAs.
        enum class ReleaseVariant { none, r8583, r8593, r9239, r338 };
        ReleaseVariant variant = ReleaseVariant::none;
        if (need_native && release8583_supports.size() == 1) {
            struct Layout {
                uintptr_t support, background, layout, offset, position;
                const char *name;
                ReleaseVariant variant;
            };
            const std::array layouts{
                Layout{home_native_dock::kRelease8583SupportRva,
                    home_native_dock::kRelease8583BackgroundGateRva,
                    home_native_dock::kRelease8583NoLabelLayoutGateRva,
                    home_native_dock::kRelease8583NoLabelOffsetGateRva,
                    home_native_dock::kRelease8583NoLabelPositionGateRva, "8.01.02.8583", ReleaseVariant::r8583},
                Layout{home_native_dock::kRelease8593SupportRva,
                    home_native_dock::kRelease8593BackgroundGateRva,
                    home_native_dock::kRelease8593NoLabelLayoutGateRva,
                    home_native_dock::kRelease8593NoLabelOffsetGateRva,
                    home_native_dock::kRelease8593NoLabelPositionGateRva, "8.01.02.8593", ReleaseVariant::r8593},
                Layout{home_native_dock::kRelease9239SupportRva,
                    home_native_dock::kRelease9239BackgroundGateRva,
                    home_native_dock::kRelease9239NoLabelLayoutGateRva,
                    home_native_dock::kRelease9239NoLabelOffsetGateRva,
                    home_native_dock::kRelease9239NoLabelPositionGateRva, "8.01.02.9239", ReleaseVariant::r9239},
                Layout{home_native_dock::kRelease338SupportRva,
                    home_native_dock::kRelease338BackgroundGateRva,
                    home_native_dock::kRelease338NoLabelLayoutGateRva,
                    home_native_dock::kRelease338NoLabelOffsetGateRva,
                    home_native_dock::kRelease338NoLabelPositionGateRva, "8.01.03.338", ReleaseVariant::r338},
            };
            const Layout *selected = nullptr;
            for (const auto &candidate : layouts) {
                if (release8583_supports[0] < candidate.support) continue;
                const uintptr_t base = release8583_supports[0] - candidate.support;
                const std::array<std::pair<uintptr_t, uint32_t>, 4> checks{{
                    {base + candidate.background, 0x37200101},
                    {base + candidate.layout, 0x37200220},
                    {base + candidate.offset, 0x37200160},
                    {base + candidate.position, 0x372000a0},
                }};
                bool valid = true;
                for (const auto &[address, expected] : checks) {
                    uint32_t live = 0;
                    if (!source_at(generation, address)
                        || source_at(inventory(), address) != source_at(generation, address)
                        || !nhk::safe_read(address, std::as_writable_bytes(std::span(&live, 1)))) {
                        valid = false;
                        break;
                    }
                    // A previous pass may have installed only some targets. Accept
                    // only our own replacement with the same image ownership so
                    // material-island allocation can retry after gates are active.
                    for (const auto &gate : native_gates)
                        if (gate.address == address && source_at(generation, address) == gate.source
                            && live == gate.replacement) live = gate.original;
                    if (live != expected) { valid = false; break; }
                }
                if (valid) {
                    if (selected) { selected = nullptr; break; }
                    selected = &candidate;
                }
            }
            if (!selected) {
                __android_log_print(ANDROID_LOG_WARN, kTag,
                    "Native Dock 8583/8593/9239/338 support matched but layout validation failed at %p",
                    reinterpret_cast<void *>(release8583_supports[0]));
                continue;
            }
            const uintptr_t base = release8583_supports[0] - selected->support;
            variant = selected->variant;
            if (variant == ReleaseVariant::r338) {
                if (!gates.empty() || release338_gates.size() != 1
                    || release338_gates[0] != base + home_native_dock::kRelease338GateRva) continue;
                gates = std::move(release338_gates);
                add_gate(gates[0] + 8, home_native_dock::kRelease338GateShape[2], 0xd503201f, "capability");
            }
            __android_log_print(ANDROID_LOG_INFO, kTag,
                "Native Dock layout variant %s validated (base=%p)", selected->name,
                reinterpret_cast<void *>(base));
            add_gate(release8583_supports[0] + 8, home_native_dock::kRelease8583SupportShape[2],
                0x14000001, "support");
            add_gate(base + selected->background, 0x37200101, 0x14000008, "background");
            add_gate(base + selected->layout, 0x37200220,
                home_native_dock::kNoLabelFallthrough, "no-label-layout", home_native_dock::kNoLabelLayoutShape);
            add_gate(base + selected->offset, 0x37200160,
                home_native_dock::kNoLabelFallthrough, "no-label-offset",
                variant == ReleaseVariant::r338 ? home_native_dock::kRelease338NoLabelOffsetShape
                    : home_native_dock::kNoLabelOffsetShape);
            add_gate(base + selected->position, 0x372000a0,
                home_native_dock::kNoLabelFallthrough, "no-label-position", home_native_dock::kNoLabelPositionShape);
        }
        const bool release8583 = variant != ReleaseVariant::none;
        if (variant == ReleaseVariant::r338) {
            strategies = std::move(release338_strategies);
            glass_radii = std::move(release338_glass_radii);
            advanced_radii = std::move(release338_advanced_radii);
            paddings = std::move(release338_paddings);
        } else if (variant == ReleaseVariant::r9239) {
            strategies = std::move(release9239_strategies);
            glass_radii = std::move(release9239_glass_radii);
            advanced_radii = std::move(release9239_advanced_radii);
            paddings = std::move(release9239_paddings);
        } else if (variant == ReleaseVariant::r8593) {
            strategies = std::move(release8593_strategies);
            glass_radii = std::move(release8593_glass_radii);
            advanced_radii = std::move(release8593_advanced_radii);
            paddings = std::move(release8583_paddings);
        } else if (variant == ReleaseVariant::r8583) {
            strategies = std::move(release8583_strategies);
            glass_radii = std::move(release8583_glass_radii);
            advanced_radii = std::move(release8583_advanced_radii);
            paddings = std::move(release8583_paddings);
        }
        const auto &strategy_shape = variant == ReleaseVariant::r338 ? home_native_dock::kRelease338StrategyShape
            : variant == ReleaseVariant::r9239 ? home_native_dock::kRelease9239StrategyShape
            : variant == ReleaseVariant::r8593 ? home_native_dock::kRelease8593StrategyShape
            : variant == ReleaseVariant::r8583 ? home_native_dock::kRelease8583StrategyShape
            : home_native_dock::kStrategyShape;
        const auto &glass_shape = variant == ReleaseVariant::r338 ? home_native_dock::kRelease338GlassRadiusShape
            : variant == ReleaseVariant::r9239 ? home_native_dock::kRelease9239GlassRadiusShape
            : variant == ReleaseVariant::r8593 ? home_native_dock::kRelease8593GlassRadiusShape
            : variant == ReleaseVariant::r8583 ? home_native_dock::kRelease8583GlassRadiusShape
            : home_native_dock::kGlassRadiusShape;
        const auto &advanced_shape = variant == ReleaseVariant::r338 ? home_native_dock::kRelease338AdvancedRadiusShape
            : variant == ReleaseVariant::r9239 ? home_native_dock::kRelease9239AdvancedRadiusShape
            : variant == ReleaseVariant::r8593 ? home_native_dock::kRelease8593AdvancedRadiusShape
            : variant == ReleaseVariant::r8583 ? home_native_dock::kRelease8583AdvancedRadiusShape
            : home_native_dock::kAdvancedRadiusShape;
        const auto &padding_shape = variant == ReleaseVariant::r338 ? home_native_dock::kRelease338PaddingShape
            : variant == ReleaseVariant::r9239 ? home_native_dock::kRelease9239PaddingShape
            : release8583 ? home_native_dock::kRelease8583PaddingShape : home_native_dock::kPaddingShape;
        if (need_native && gates.size()==1 && strategies.size()==1 && glass_radii.size()==1 && advanced_radii.size()==1 && paddings.size()==1) {
            std::array<uint32_t,109> strategy{};
            std::array<uint32_t,14> gate{};
            if(!nhk::safe_read(strategies[0],std::as_writable_bytes(std::span(strategy)))
                || !nhk::safe_read(gates[0],std::as_writable_bytes(std::span(gate)))) continue;
            for (const auto &patched : native_gates) {
                if (patched.address == gates[0] + 8 && source_at(generation, patched.address) == patched.source
                    && gate[2] == 0xd503201f) gate[2] = patched.original;
            }
            if (!home_native_dock::matches(std::span(strategy), strategy_shape)
                || !home_native_dock::matches(std::span(gate), variant == ReleaseVariant::r338
                    ? home_native_dock::kRelease338GateShape : home_native_dock::kGateShape)) continue;
            // Discover both official class headers from the strategy's allocation
            // calls; class IDs are neither guessed nor pinned to a runtime address.
            const uintptr_t glass_stub=home_native_dock::call_target(strategies[0]+44*4,strategy[44]);
            const uintptr_t advanced_stub=home_native_dock::call_target(strategies[0]+59*4,strategy[59]);
            const uintptr_t wrapper=home_native_dock::call_target(gates[0]+6*4,gate[6]);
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
            add_native(glass_radii[0]+22*4,glass_shape[22],2);
            add_native(advanced_radii[0]+28*4,advanced_shape[28],3);
            add_native(paddings[0]+9*4,padding_shape[9],4);
        }
    }
}

void *worker(void *) {
    pthread_setname_np(pthread_self(), "hc-folder");
    int previous = -1000;
    bool previous_glass = false;
    bool previous_dock = false;
    bool previous_native_dock = false;
    unsigned tick = 0;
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
        if (settings.enabled || !slots.empty() || material.enabled || material.dock_enabled
            || material.native_dock_enabled || snapshot.multi_split.enabled
            || snapshot.widgets || !widget_gates.empty()
            || snapshot.appearance.enabled() || snapshot.menu.enabled() || appearance_active()
            || snapshot.folder_fullscreen_blur != 0 || folder_fullscreen_blur.load(std::memory_order_relaxed) != 0
            || snapshot.folder_viewport != 0 || folder_viewport_flags.load(std::memory_order_relaxed) != 0
            || !effect_slots.empty() || !native_gates.empty()) {
            const std::lock_guard lock(observer_mutex);
            const auto mappings = inventory();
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
        }
        ++tick;
        const bool waiting_for_app = effect_slots.empty() && native_gates.empty()
            && folder_fullscreen_blur_gates.empty() && folder_edge_blur_gates.empty();
        const useconds_t delay = (waiting_for_app && tick < 200) ? 2000
            : ((settings.enabled && slots.empty()) || (snapshot.multi_split.enabled && native_gates.empty())
                || tick < 40 ? 50000 : 500000);
        usleep(delay);
    }
    return nullptr;
}
} // namespace

void refresh_home_effects_on_load() {
    const std::lock_guard lock(observer_mutex);
    const auto snapshot = read_config();
    if (snapshot.material.enabled || snapshot.material.dock_enabled || snapshot.material.native_dock_enabled
        || snapshot.multi_split.enabled || snapshot.widgets
        || snapshot.appearance.enabled() || snapshot.menu.enabled() || appearance_active()
            || snapshot.folder_fullscreen_blur != 0 || snapshot.folder_viewport != 0) {
        const auto mappings = inventory();
        update_widgets(mappings, snapshot.widgets, 0);
        update_home_appearance(mappings, snapshot.folder_fullscreen_blur, snapshot.folder_viewport, snapshot.appearance, snapshot.menu);
        update_effects(mappings, snapshot.material, snapshot.multi_split, 0);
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
