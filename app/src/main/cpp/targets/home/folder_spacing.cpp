// SPDX-License-Identifier: AGPL-3.0-or-later
#include "folder_spacing.h"
#include "home_appearance_resolver.h"
#include "home_effects.h"
#include "home_full_glass.h"
#include "home_native_dock.h"
#include "shortcut_nomask_resolver.h"
#include "shortcut_icon_resolver.h"
#include "app_nomask_resolver.h"
#include "night_icon_resolver.h"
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
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <map>
#include <mutex>
#include <optional>
#include <pthread.h>
#include <string>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>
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
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_nomask_force_delta{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> shortcut_nomask_active_slot{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> shortcut_nomask_hit{0};
[[gnu::visibility("hidden")]] alignas(8) uint8_t shortcut_nomask_buf[2][shortcut_nomask::kTableCapacity]{};
void shortcut_icon_sc_gate();
void shortcut_icon_bytes_gate();
void shortcut_icon_uri_gate();
void shortcut_icon_persist_gate();
void shortcut_icon_refresh_gate();
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_pkg_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_id_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_comp_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> shortcut_icon_late_sentinel_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_sc_model_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_sc_this_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_bytes_model_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_bytes_this_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_uri_model_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_uri_this_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_func_id_sc{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_func_id_bytes{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_func_id_uri{0};
[[gnu::visibility("hidden")]] alignas(8) std::atomic<uintptr_t> shortcut_icon_sc_target{0};
[[gnu::visibility("hidden")]] alignas(8) std::atomic<uintptr_t> shortcut_icon_bytes_target{0};
[[gnu::visibility("hidden")]] alignas(8) std::atomic<uintptr_t> shortcut_icon_uri_target{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_persist_skip_delta{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> shortcut_icon_ctrl_model_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> shortcut_icon_model_cid{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> shortcut_icon_ctrl_cids[4]{};
[[gnu::visibility("hidden")]] alignas(8) std::atomic<uintptr_t> shortcut_icon_set_sc_fn{0};
[[gnu::visibility("hidden")]] alignas(8) std::atomic<uintptr_t> shortcut_icon_notify_fn{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> shortcut_icon_thr_globals_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> shortcut_icon_night_global_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> shortcut_icon_active_slot{0};
[[gnu::visibility("hidden")]] alignas(8) shortcut_icon::PendingHandoffSlot shortcut_icon_pending[shortcut_icon::kPendingSlots]{};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> shortcut_icon_hit{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> shortcut_icon_refresh_hit{0};
[[gnu::visibility("hidden")]] alignas(8) uint8_t shortcut_icon_buf[shortcut_icon::kRingSlots][shortcut_icon::kTableCapacity]{};
void theme_stylize_gate();
void composer_nomask_gate();
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> app_nomask_theme_ctx_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> app_nomask_theme_pkg_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> app_nomask_theme_act_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> app_nomask_theme_apply_delta{0};
[[gnu::visibility("hidden")]] alignas(8) std::atomic<uintptr_t> app_nomask_return_async{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> app_nomask_comp_img_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> app_nomask_comp_pkg_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> app_nomask_comp_act_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> app_nomask_comp_themed_delta{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> app_nomask_active_slot{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> app_nomask_hit{0};
[[gnu::visibility("hidden")]] alignas(8) uint8_t app_nomask_buf[2][app_nomask::kTableCapacity]{};
void night_icon_prefix_gate();
void night_icon_apply_epilogue_gate();
void night_refresh_collect_gate();
void night_refresh_v1_gate();
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> night_icon_enabled{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> night_icon_wrapped_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> night_icon_thr_globals_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> night_icon_global_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> night_icon_prefix_day_delta{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> night_icon_empty_pool_off{0};
[[gnu::visibility("hidden")]] alignas(8) std::atomic<uintptr_t> night_icon_refresh_fn{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> night_icon_collect_match_delta{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> night_icon_collect_skip_delta{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> night_icon_v1_pkg_off{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<int32_t> night_icon_v1_skip_delta{0};
[[gnu::visibility("hidden")]] alignas(4) std::atomic<uint32_t> night_icon_hit{0};
}
static_assert(sizeof(folder_spacing_value) == sizeof(int32_t));
static_assert(std::atomic<int32_t>::is_always_lock_free);
static_assert(shortcut_nomask::kTableCapacity == (size_t{1} << 14));
static_assert(shortcut_icon::kTableCapacity == (size_t{1} << 17));
static_assert(app_nomask::kTableCapacity == (size_t{1} << 17));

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
std::vector<NativeGate> shortcut_icon_sc_gates;
std::vector<NativeGate> shortcut_icon_bytes_gates;
std::vector<NativeGate> shortcut_icon_uri_gates;
std::vector<NativeGate> shortcut_icon_persist_gates;
std::vector<NativeGate> shortcut_icon_refresh_gates;
std::vector<nhk::CodeSource> shortcut_icon_missed_sources;
std::vector<NativeGate> app_nomask_theme_gates;
std::vector<NativeGate> app_nomask_comp_gates;
std::vector<nhk::CodeSource> app_nomask_missed_sources;
std::vector<NativeGate> night_icon_prefix_gates;
std::vector<NativeGate> night_icon_apply_gates;
std::vector<NativeGate> night_icon_collect_gates;
std::vector<NativeGate> night_icon_v1_gates;
std::vector<nhk::CodeSource> night_icon_missed_sources;

struct ConfigFileMeta {
    bool exists = false;
    uint64_t inode = 0;
    int64_t mtime_sec = 0;
    int64_t mtime_nsec = 0;
    int64_t size = 0;
};

enum class FileReadStatus {
    MissingOrEmpty,
    UnchangedOrTransientError,
    Loaded,
};

// Opens, fstats, and reads a config file off a single file descriptor so stat-to-open TOCTOU
// and transient I/O errors can never poison cached metadata or wipe an active config.
FileReadStatus read_config_file_if_changed(
    const std::string &path,
    size_t max_bytes,
    const char *label,
    ConfigFileMeta &meta,
    std::string &out_content) {
    const int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        if (errno == ENOENT || errno == ENOTDIR) {
            return FileReadStatus::MissingOrEmpty;
        }
        return FileReadStatus::UnchangedOrTransientError;
    }
    struct stat st{};
    if (fstat(fd, &st) != 0) {
        close(fd);
        return FileReadStatus::UnchangedOrTransientError;
    }
    if (!S_ISREG(st.st_mode) || st.st_size <= 0) {
        close(fd);
        return FileReadStatus::MissingOrEmpty;
    }
    const uint64_t inode = static_cast<uint64_t>(st.st_ino);
    const int64_t sec = static_cast<int64_t>(st.st_mtim.tv_sec);
    const int64_t nsec = static_cast<int64_t>(st.st_mtim.tv_nsec);
    const int64_t sz = static_cast<int64_t>(st.st_size);
    if (meta.exists &&
        meta.inode == inode &&
        meta.mtime_sec == sec &&
        meta.mtime_nsec == nsec &&
        meta.size == sz) {
        close(fd);
        return FileReadStatus::UnchangedOrTransientError;
    }
    if (static_cast<uint64_t>(sz) > max_bytes) {
        close(fd);
        __android_log_print(ANDROID_LOG_WARN, kTag,
            "%s exceeds %zu bytes (%lld bytes), ignoring",
            label, max_bytes, static_cast<long long>(sz));
        out_content.clear();
        meta = {true, inode, sec, nsec, sz};
        return FileReadStatus::Loaded;
    }

    out_content.clear();
    out_content.reserve(static_cast<size_t>(sz));
    char chunk[4096];
    while (out_content.size() < max_bytes) {
        const size_t want = std::min(sizeof(chunk), max_bytes - out_content.size());
        const ssize_t n = read(fd, chunk, want);
        if (n > 0) {
            out_content.append(chunk, static_cast<size_t>(n));
        } else if (n == 0) {
            break;
        } else if (errno == EINTR) {
            continue;
        } else {
            close(fd);
            out_content.clear();
            return FileReadStatus::UnchangedOrTransientError;
        }
    }
    close(fd);
    meta = {true, inode, sec, nsec, sz};
    return FileReadStatus::Loaded;
}

struct AppNoMaskFileState {
    ConfigFileMeta meta{};
    uint32_t mode = app_nomask::kModeDisabled;
    size_t count = 0;
    uint32_t last_slot = 0;
};
AppNoMaskFileState app_nomask_file_state{};

uint32_t sync_app_nomask_config() {
    static const std::string path = "/data/user/" + std::to_string(getuid() / 100000)
        + "/com.miui.home/files/hyperchanger-app-nomask";
    std::string content;
    const auto status = read_config_file_if_changed(
        path, 262144U, "App mask mode list", app_nomask_file_state.meta, content);
    if (status == FileReadStatus::MissingOrEmpty) {
        if (app_nomask_file_state.meta.exists || app_nomask_file_state.mode != app_nomask::kModeDisabled) {
            app_nomask_active_slot.store(0, std::memory_order_release);
            const uint32_t preserved_slot = app_nomask_file_state.last_slot;
            app_nomask_file_state = {};
            app_nomask_file_state.last_slot = preserved_slot;
            __android_log_print(ANDROID_LOG_INFO, kTag, "App mask mode list cleared");
        }
        return app_nomask::kModeDisabled;
    }
    if (status == FileReadStatus::UnchangedOrTransientError) {
        return app_nomask_file_state.mode;
    }

    const uint32_t next_idx = (app_nomask_file_state.last_slot & 1U) ^ 1U;
    const auto encoded = app_nomask::encode_table(
        content, app_nomask_buf[next_idx], app_nomask::kTableCapacity);
    const bool has_rule = encoded.mode == app_nomask::kModeSkipAll
        || (encoded.mode != app_nomask::kModeDisabled && encoded.count > 0);
    const uint32_t slot_word = has_rule ? ((encoded.mode << 1) | next_idx) : 0U;
    app_nomask_active_slot.store(slot_word, std::memory_order_release);
    app_nomask_file_state.mode = encoded.mode;
    app_nomask_file_state.count = encoded.count;
    app_nomask_file_state.last_slot = next_idx;
    if (encoded.truncated) {
        __android_log_print(ANDROID_LOG_WARN, kTag,
            "App mask mode table truncated: loaded=%zu skipped=%zu (capacity=%zu)",
            encoded.count, encoded.skipped, app_nomask::kTableCapacity);
    }
    __android_log_print(ANDROID_LOG_INFO, kTag,
        "App mask mode list loaded: mode=%u entries=%zu", encoded.mode, encoded.count);
    return encoded.mode;
}

struct ShortcutNoMaskFileState {
    ConfigFileMeta meta{};
    uint32_t mode = shortcut_nomask::kModeDisabled;
    size_t count = 0;
    uint32_t last_slot = 0;
};
ShortcutNoMaskFileState shortcut_nomask_file_state{};

uint32_t sync_shortcut_nomask_config() {
    static const std::string path = "/data/user/" + std::to_string(getuid() / 100000)
        + "/com.miui.home/files/hyperchanger-shortcut-nomask";
    std::string content;
    const auto status = read_config_file_if_changed(
        path, 65536U, "Shortcut mask mode list", shortcut_nomask_file_state.meta, content);
    if (status == FileReadStatus::MissingOrEmpty) {
        if (shortcut_nomask_file_state.meta.exists || shortcut_nomask_file_state.mode != shortcut_nomask::kModeDisabled) {
            shortcut_nomask_active_slot.store(0, std::memory_order_release);
            const uint32_t preserved_slot = shortcut_nomask_file_state.last_slot;
            shortcut_nomask_file_state = {};
            shortcut_nomask_file_state.last_slot = preserved_slot;
            __android_log_print(ANDROID_LOG_INFO, kTag, "Shortcut mask mode list cleared");
        }
        return shortcut_nomask::kModeDisabled;
    }
    if (status == FileReadStatus::UnchangedOrTransientError) {
        return shortcut_nomask_file_state.mode;
    }

    const uint32_t next_idx = (shortcut_nomask_file_state.last_slot & 1U) ^ 1U;
    const auto encoded = shortcut_nomask::encode_table(
        content, shortcut_nomask_buf[next_idx], shortcut_nomask::kTableCapacity);
    const bool has_rule = encoded.mode == shortcut_nomask::kModeSkipAll
        || (encoded.mode != shortcut_nomask::kModeDisabled && encoded.count > 0);
    const uint32_t slot_word = has_rule ? ((encoded.mode << 1) | next_idx) : 0U;
    shortcut_nomask_active_slot.store(slot_word, std::memory_order_release);
    shortcut_nomask_file_state.mode = encoded.mode;
    shortcut_nomask_file_state.count = encoded.count;
    shortcut_nomask_file_state.last_slot = next_idx;
    if (encoded.truncated) {
        __android_log_print(ANDROID_LOG_WARN, kTag,
            "Shortcut mask mode table truncated: loaded=%zu skipped=%zu (capacity=%zu)",
            encoded.count, encoded.skipped, shortcut_nomask::kTableCapacity);
    }
    __android_log_print(ANDROID_LOG_INFO, kTag,
        "Shortcut mask mode list loaded: mode=%u entries=%zu",
        encoded.mode, encoded.count);
    return encoded.mode;
}

const std::string &shortcut_icons_dir_prefix() {
    static const std::string dir_prefix = "/data/user/" + std::to_string(getuid() / 100000)
        + "/com.miui.home/files/hyperchanger-shortcuts/";
    return dir_prefix;
}

struct ShortcutIconFileState {
    ConfigFileMeta meta{};
    size_t count = 0;
    size_t night_count = 0;
    uint32_t last_slot = 0;
};
ShortcutIconFileState shortcut_icon_file_state{};

bool sync_shortcut_icon_config() {
    static const std::string path = shortcut_icons_dir_prefix() + "index.tsv";
    std::string content;
    const auto status = read_config_file_if_changed(
        path, 131072U, "Shortcut icon index", shortcut_icon_file_state.meta, content);
    if (status == FileReadStatus::MissingOrEmpty) {
        if (shortcut_icon_file_state.meta.exists || shortcut_icon_file_state.count != 0) {
            shortcut_icon_active_slot.store(0, std::memory_order_release);
            for (auto &slot : shortcut_icon_pending) {
                __atomic_store_n(&slot.path, nullptr, __ATOMIC_RELEASE);
            }
            const uint32_t preserved_slot = shortcut_icon_file_state.last_slot;
            shortcut_icon_file_state = {};
            shortcut_icon_file_state.last_slot = preserved_slot;
            __android_log_print(ANDROID_LOG_INFO, kTag, "Shortcut icon index cleared");
        }
        return false;
    }
    if (status == FileReadStatus::UnchangedOrTransientError) {
        return shortcut_icon_file_state.count > 0;
    }

    const uint32_t next_idx = (shortcut_icon_file_state.last_slot + 1U) & (shortcut_icon::kRingSlots - 1U);
    const auto encoded = shortcut_icon::encode_table(
        content, shortcut_icon_buf[next_idx], shortcut_icon::kTableCapacity);
    const uint32_t slot_word = encoded.count > 0 ? (4U | next_idx) : 0U;
    shortcut_icon_active_slot.store(slot_word, std::memory_order_release);
    shortcut_icon_file_state.count = encoded.count;
    shortcut_icon_file_state.night_count = encoded.night_count;
    shortcut_icon_file_state.last_slot = next_idx;
    if (encoded.truncated) {
        __android_log_print(ANDROID_LOG_WARN, kTag,
            "Shortcut icon table truncated: loaded=%zu skipped=%zu (capacity=%zu)",
            encoded.count, encoded.skipped, shortcut_icon::kTableCapacity);
    }
    __android_log_print(ANDROID_LOG_INFO, kTag,
        "Shortcut icon index loaded: entries=%zu night=%zu",
        encoded.count, encoded.night_count);
    return encoded.count > 0;
}

using FrbDispatcherFn = void (*)(int32_t, int64_t, uint8_t *, int32_t, int32_t);
using FrbFreeVecFn = void (*)(uint8_t *, int32_t);
using DartPostCObjectFn = bool (*)(int64_t, const void *);

struct DartCObjectTypedData {
    int32_t type;           // 7 = Dart_CObject_kTypedData
    int32_t pad0;
    int32_t td_type;        // 2 = Dart_TypedData_kUint8
    int32_t pad1;
    intptr_t length;
    const uint8_t *values;
    uint64_t pad2[2];
};
static_assert(sizeof(DartCObjectTypedData) == 48);

std::atomic<FrbDispatcherFn> g_orig_frb_dispatcher{nullptr};
std::atomic<FrbFreeVecFn> g_frb_free_vec{nullptr};
std::atomic<std::atomic<void *> *> g_dart_post_slot{nullptr};
std::atomic<bool> g_frb_hook_installed{false};
std::atomic<bool> g_frb_hook_failed{false};
uint64_t g_frb_first_miss_ms = 0;
uint64_t g_frb_last_probe_ms = 0;
std::map<std::string, std::optional<std::pair<uint64_t, uint64_t>>> launcher_zip_cache;

uint64_t monotonic_ms() {
    struct timespec ts{};
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return static_cast<uint64_t>(ts.tv_sec) * 1000ULL + static_cast<uint64_t>(ts.tv_nsec) / 1000000ULL;
}

void hooked_frb_pde_ffi_dispatcher_primary(
    int32_t func_id,
    int64_t port,
    uint8_t *ptr,
    int32_t rust_vec_len,
    int32_t data_len) {
    uint64_t cur_tid = 0;
    asm volatile("mrs %0, tpidr_el0" : "=r"(cur_tid));
    const size_t pending_idx = ((cur_tid >> 14) ^ (cur_tid >> 17) ^ (cur_tid >> 20))
        & (shortcut_icon::kPendingSlots - 1U);
    auto &pending_slot = shortcut_icon_pending[pending_idx];
    const char *pending = __atomic_load_n(&pending_slot.path, __ATOMIC_ACQUIRE);
    if (__builtin_expect(pending != nullptr, 0)) {
        if (cur_tid == __atomic_load_n(&pending_slot.tid, __ATOMIC_RELAXED) &&
            func_id == __atomic_load_n(&pending_slot.func_id, __ATOMIC_RELAXED)) {
            const auto buf_begin = reinterpret_cast<uintptr_t>(&shortcut_icon_buf[0][0]);
            const auto buf_end = reinterpret_cast<uintptr_t>(&shortcut_icon_buf[shortcut_icon::kRingSlots][0]);
            const auto p_addr = reinterpret_cast<uintptr_t>(pending);

            char rel_name[129];
            size_t rel_len = 0;
            if (p_addr >= buf_begin && p_addr < buf_end) {
                const size_t slot_idx = (p_addr - buf_begin) / shortcut_icon::kTableCapacity;
                const uintptr_t slot_end = buf_begin + (slot_idx + 1U) * shortcut_icon::kTableCapacity;
                const size_t max_scan = std::min<size_t>(128U, static_cast<size_t>(slot_end - p_addr));
                while (rel_len < max_scan && pending[rel_len] != '\0') {
                    rel_name[rel_len] = pending[rel_len];
                    ++rel_len;
                }
            }
            rel_name[rel_len] = '\0';
            const char *expected = pending;
            __atomic_compare_exchange_n(
                &pending_slot.path, &expected, nullptr, false, __ATOMIC_RELEASE, __ATOMIC_RELAXED);

            const std::string_view rel_view(rel_name, rel_len);
            const std::string &prefix = shortcut_icons_dir_prefix();
            if (shortcut_icon::is_safe_png_basename(rel_view) && prefix.size() + rel_len <= 511U) {
                char local_path[512];
                std::memcpy(local_path, prefix.data(), prefix.size());
                std::memcpy(local_path + prefix.size(), rel_name, rel_len);
                const size_t path_len = prefix.size() + rel_len;
                local_path[path_len] = '\0';

                auto *slot = g_dart_post_slot.load(std::memory_order_acquire);
                auto post_fn = slot != nullptr
                    ? reinterpret_cast<DartPostCObjectFn>(slot->load(std::memory_order_acquire))
                    : nullptr;
                if (post_fn != nullptr && access(local_path, R_OK) == 0) {
                    uint8_t sse_buf[9 + 512];
                    sse_buf[0] = 0x00; // SimpleDecoder::ACTION_SUCCESS
                    const uint32_t variant_file = 1U; // UriDrawable.File(String path)
                    const uint32_t utf8_len = static_cast<uint32_t>(path_len);
                    std::memcpy(sse_buf + 1, &variant_file, sizeof(variant_file));
                    std::memcpy(sse_buf + 5, &utf8_len, sizeof(utf8_len));
                    std::memcpy(sse_buf + 9, local_path, path_len);

                    DartCObjectTypedData msg{};
                    msg.type = 7;    // Dart_CObject_kTypedData
                    msg.td_type = 2; // Dart_TypedData_kUint8
                    msg.length = static_cast<intptr_t>(9U + path_len);
                    msg.values = sse_buf;

                    if (post_fn(port, &msg)) {
                        if (ptr != nullptr && rust_vec_len > 0) {
                            if (auto free_fn = g_frb_free_vec.load(std::memory_order_acquire)) {
                                free_fn(ptr, rust_vec_len);
                            }
                        }
                        shortcut_icon_hit.store(1U, std::memory_order_release);
                        return;
                    }
                }
            }
        }
    }
    if (auto orig = g_orig_frb_dispatcher.load(std::memory_order_acquire)) {
        orig(func_id, port, ptr, rust_vec_len, data_len);
    }
}

struct NightIconFileState {
    ConfigFileMeta meta{};
    bool enabled = false;
};
NightIconFileState night_icon_file_state{};

bool sync_night_icon_config() {
    static const std::string path = "/data/user/" + std::to_string(getuid() / 100000)
        + "/com.miui.home/files/hyperchanger-night-icons";
    std::string content;
    const auto status = read_config_file_if_changed(
        path, 64U, "Night mode static icons config", night_icon_file_state.meta, content);
    if (status == FileReadStatus::MissingOrEmpty) {
        if (night_icon_file_state.meta.exists || night_icon_file_state.enabled) {
            night_icon_enabled.store(0, std::memory_order_release);
            night_icon_file_state = {};
            __android_log_print(ANDROID_LOG_INFO, kTag, "Night mode static icons disabled");
        }
        return false;
    }
    if (status == FileReadStatus::UnchangedOrTransientError) {
        return night_icon_file_state.enabled;
    }
    const bool enabled = !content.empty() && content[0] == '1';
    night_icon_enabled.store(enabled ? 1U : 0U, std::memory_order_release);
    night_icon_file_state.enabled = enabled;
    __android_log_print(ANDROID_LOG_INFO, kTag,
        "Night mode static icons config loaded: enabled=%d", enabled ? 1 : 0);
    return enabled;
}
bool appearance_active() {
    if (shortcut_color_mode.load()) return true;
    if (shortcut_blur.load() || shortcut_dim.load() != 100 || shortcut_glass.load()) return true;
    return home_icon_value.load(std::memory_order_relaxed)
        || home_radius_value.load(std::memory_order_relaxed)
        || home_recents_value.load(std::memory_order_relaxed);
}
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
    auto mappings = nhk::owned_image_mappings(entries, containers);
    // The launcher maps libapp.so straight out of the APK, and this device splits
    // that RX image into dozens of adjacent pages. Resolvers that scan each page
    // independently can accept a unique false match and patch the wrong site.
    if (mappings.size() < 2) return mappings;
    std::vector<nhk::ExecutableMapping> merged;
    merged.reserve(mappings.size());
    merged.push_back(mappings.front());
    for (size_t i = 1; i < mappings.size(); ++i) {
        auto &prev = merged.back();
        const auto &cur = mappings[i];
        const uint64_t prev_len = prev.end - prev.begin;
        if (prev.end == cur.begin
            && prev.file_offset + prev_len == cur.file_offset
            && prev.device_major == cur.device_major
            && prev.device_minor == cur.device_minor
            && prev.inode == cur.inode) {
            prev.end = cur.end;
        } else {
            merged.push_back(cur);
        }
    }
    return merged;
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

// One snapshot for all scene and appearance targets. This is called under
// observer_mutex. Never publish callers from separate generations together.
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
                &shortcut_nomask_gates, &shortcut_icon_sc_gates, &shortcut_icon_bytes_gates,
                &shortcut_icon_uri_gates, &shortcut_icon_persist_gates, &shortcut_icon_refresh_gates,
                &app_nomask_theme_gates, &app_nomask_comp_gates,
                &night_icon_prefix_gates, &night_icon_apply_gates,
                &night_icon_collect_gates, &night_icon_v1_gates,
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

void update_shortcut_nomask(const std::vector<nhk::ExecutableMapping> &mappings, uint32_t mode) {
    const bool active = (mode == shortcut_nomask::kModeSkip
        || mode == shortcut_nomask::kModeForce
        || mode == shortcut_nomask::kModeSkipAll);
    for (auto &gate : shortcut_nomask_gates) {
        if (source_at(mappings, gate.address) == gate.source) {
            write_native_gate(gate, active);
        }
    }
    if (!active) return;

    const auto generations = nhk::runtime_generations(mappings);
    if (generations.size() != 1) return;
    for (const auto &generation : generations) {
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
                    "Shortcut mask gate: expected 1 site, found %zu", matches.size());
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
        shortcut_nomask_force_delta.store(site.force_delta, std::memory_order_release);
        auto &gate = shortcut_nomask_gates.emplace_back(
            NativeGate{site.gate_addr, *source, site.orig_insn, *branch, 0, "shortcut_nomask"});
        if (write_native_gate(gate, true)) {
            __android_log_print(ANDROID_LOG_INFO, kTag,
                "Shortcut mask gate installed at %p model_off=%d pkg_off=%d id_off=%d stock_delta=%d force_delta=%d",
                reinterpret_cast<void *>(site.gate_addr), site.model_off, site.pkg_off, site.id_off,
                site.stock_delta, site.force_delta);
        }
    }
}

std::optional<shortcut_icon::DynamicSymbolView> find_launcher_elf_view() {
    std::ifstream maps("/proc/self/maps");
    const auto entries = nhk::parse_file_mappings(maps);
    std::vector<nhk::ImageContainer> containers;
    for (const auto &entry : entries) {
        if (!entry.executable || entry.writable) continue;
        const std::string path(nhk::strip_deleted(entry.path));
        if (path.ends_with("/libapp_launcher.so")) {
            containers.push_back({path, 0, UINT64_MAX});
        } else if (path.ends_with(".apk")) {
            auto cached = launcher_zip_cache.find(path);
            if (cached == launcher_zip_cache.end()) {
                cached = launcher_zip_cache.emplace(
                    path, nhk::zip_stored_entry(path, "libapp_launcher.so")).first;
            }
            if (cached->second) {
                const auto [start, size] = *cached->second;
                const uint64_t view_begin = nhk::page_down(start);
                const uint64_t view_end = nhk::page_up(start + size);
                if (entry.file_offset >= view_begin && entry.file_offset < view_end) {
                    containers.push_back({path, view_begin, view_end});
                }
            }
        }
    }
    std::sort(containers.begin(), containers.end(), [](const auto &a, const auto &b) {
        return a.path < b.path || (a.path == b.path && a.view_begin < b.view_begin);
    });
    containers.erase(std::unique(containers.begin(), containers.end(), [](const auto &a, const auto &b) {
        return a.path == b.path && a.view_begin == b.view_begin && a.view_end == b.view_end;
    }), containers.end());
    if (containers.size() != 1) return {};

    const auto &container = containers[0];
    uintptr_t header_addr = 0;
    for (const auto &entry : entries) {
        if (entry.writable || nhk::strip_deleted(entry.path) != container.path) continue;
        if (entry.file_offset == container.view_begin && (entry.end - entry.begin) >= 4096U) {
            header_addr = entry.begin;
            break;
        }
    }
    if (header_addr == 0) return {};

    std::array<std::byte, 4096> head{};
    if (!nhk::safe_read(header_addr, head)) return {};
    const auto segments = nhk::elf::parse_program_segments(head, /*require_arm64_dyn=*/true);
    if (!segments) return {};
    const auto view = nhk::image_view_from_segments_in_window(
        entries, container.path, *segments, container.view_begin, container.view_end);
    if (!view || view->load_base == 0) return {};

    return shortcut_icon::parse_dynamic_symbol_view(
        static_cast<uintptr_t>(view->load_base),
        *segments,
        [](uintptr_t addr, std::span<std::byte> out) { return nhk::safe_read(addr, out); });
}

bool ensure_shortcut_frb_hook(bool force_probe = false) {
    if (g_frb_hook_installed.load(std::memory_order_acquire)) return true;
    if (g_frb_hook_failed.load(std::memory_order_acquire)) return false;

    // Throttle /proc/self/maps probes to at most once every 250 ms over a 20 s cold-start
    // window while Flutter lazily dlopens libapp_launcher.so; `force_probe` bypasses the
    // throttle when triggered directly by a library load callback.
    const uint64_t now_ms = monotonic_ms();
    if (!force_probe && g_frb_last_probe_ms != 0 && now_ms >= g_frb_last_probe_ms
        && (now_ms - g_frb_last_probe_ms) < 250ULL) {
        return false;
    }
    g_frb_last_probe_ms = now_ms;

    // Resolve libapp_launcher.so purely via /proc/self/maps + ELF64 PT_DYNAMIC so we never call
    // dlopen/dlsym/dl_iterate_phdr while holding observer_mutex (avoiding Bionic g_dl_mutex
    // AB-BA deadlocks during launcher startup).
    const auto sym_view = find_launcher_elf_view();
    if (!sym_view) {
        if (g_frb_first_miss_ms == 0) {
            g_frb_first_miss_ms = now_ms;
        } else if (now_ms >= g_frb_first_miss_ms && (now_ms - g_frb_first_miss_ms) >= 20000ULL) {
            g_frb_hook_failed.store(true, std::memory_order_release);
            __android_log_print(ANDROID_LOG_WARN, kTag,
                "Shortcut FRB: libapp_launcher.so not mapped after 20s, disabling shortcut icon hook");
        }
        return false; // Retry on next throttled observer pass once libapp_launcher.so is mapped.
    }

    const auto read_fn = [](uintptr_t addr, std::span<std::byte> out) {
        return nhk::safe_read(addr, out);
    };
    const auto disp_addr_opt = shortcut_icon::find_dynamic_symbol(
        *sym_view, "frb_pde_ffi_dispatcher_primary", read_fn);
    const auto store_addr_opt = shortcut_icon::find_dynamic_symbol(
        *sym_view, "store_dart_post_cobject", read_fn);
    auto free_addr_opt = shortcut_icon::find_dynamic_symbol(
        *sym_view, "frb_rust_vec_u8_free", read_fn);
    if (!free_addr_opt) {
        free_addr_opt = shortcut_icon::find_dynamic_symbol(
            *sym_view, "frb_free_wire_sync_rust2dart_sse", read_fn);
    }
    if (!disp_addr_opt || !store_addr_opt) {
        g_frb_hook_failed.store(true, std::memory_order_release);
        __android_log_print(ANDROID_LOG_WARN, kTag,
            "Shortcut FRB symbols missing in libapp_launcher.so (disp=%d store=%d)",
            disp_addr_opt.has_value() ? 1 : 0, store_addr_opt.has_value() ? 1 : 0);
        return false;
    }

    uint32_t store_insns[5]{};
    const uintptr_t store_addr = *store_addr_opt;
    if (!nhk::safe_read(store_addr, std::as_writable_bytes(std::span(store_insns)))) {
        g_frb_hook_failed.store(true, std::memory_order_release);
        return false;
    }
    const auto post_slot_addr = shortcut_icon::decode_dart_post_cobject_slot(store_addr, store_insns);
    if (!post_slot_addr
        || !sym_view->addr_in_segment(
            *post_slot_addr, sizeof(void *), nhk::elf::kFlagRead | nhk::elf::kFlagWrite)) {
        g_frb_hook_failed.store(true, std::memory_order_release);
        __android_log_print(ANDROID_LOG_WARN, kTag,
            "Shortcut FRB: unexpected store_dart_post_cobject sequence (%08x %08x %08x %08x)",
            store_insns[0], store_insns[1], store_insns[2], store_insns[3]);
        return false;
    }

    uint32_t disp_insns[2]{};
    const uintptr_t disp_entry = *disp_addr_opt;
    if (!nhk::safe_read(disp_entry, std::as_writable_bytes(std::span(disp_insns)))) {
        g_frb_hook_failed.store(true, std::memory_order_release);
        return false;
    }
    // Support optional ARMv8.5 `bti c` (`0xd503245f`) preceding the 1-instruction tail jump.
    const bool has_bti = (disp_insns[0] == 0xd503245fU);
    const uintptr_t disp_addr = has_bti ? (disp_entry + 4U) : disp_entry;
    const uint32_t first_insn = has_bti ? disp_insns[1] : disp_insns[0];

    // Install a single 4-byte atomic B-island when `frb_pde_ffi_dispatcher_primary` is a
    // 1-instruction tail-jump stub (adjacent to `frb_pde_ffi_dispatcher_sync` at +4 bytes).
    const auto tail_target = shortcut_icon::decode_unconditional_branch_target(disp_addr, first_insn);
    if (!tail_target
        || !sym_view->addr_in_segment(
            *tail_target, 4U, nhk::elf::kFlagRead | nhk::elf::kFlagExecute, nhk::elf::kFlagWrite)) {
        g_frb_hook_failed.store(true, std::memory_order_release);
        __android_log_print(ANDROID_LOG_WARN, kTag,
            "Shortcut FRB: dispatcher at %p is not a 1-insn tail jump (insn=%08x)",
            reinterpret_cast<void *>(disp_addr), first_insn);
        return false;
    }
    if (has_bti) {
        uint32_t target_first = 0;
        const bool is_bti_pad = nhk::safe_read(
                *tail_target, std::as_writable_bytes(std::span(&target_first, 1)))
            && (target_first == 0xd503245fU     // bti c
                || target_first == 0xd50324dfU  // bti jc
                || target_first == 0xd503233fU  // paciasp
                || target_first == 0xd503237fU); // pacibsp
        if (!is_bti_pad) {
            g_frb_hook_failed.store(true, std::memory_order_release);
            __android_log_print(ANDROID_LOG_WARN, kTag,
                "Shortcut FRB: BTI-enabled tail target %p lacks indirect-call landing pad (%08x)",
                reinterpret_cast<void *>(*tail_target), target_first);
            return false;
        }
    }

    const auto branch = allocate_branch(
        disp_addr, reinterpret_cast<uintptr_t>(&hooked_frb_pde_ffi_dispatcher_primary));
    if (!branch) {
        g_frb_hook_failed.store(true, std::memory_order_release);
        return false;
    }

    uint32_t live_disp = 0;
    if (!nhk::safe_read(disp_addr, std::as_writable_bytes(std::span(&live_disp, 1)))
        || live_disp != first_insn) {
        g_frb_hook_failed.store(true, std::memory_order_release);
        return false;
    }

    g_frb_free_vec.store(
        free_addr_opt ? reinterpret_cast<FrbFreeVecFn>(*free_addr_opt) : nullptr,
        std::memory_order_release);
    g_dart_post_slot.store(
        reinterpret_cast<std::atomic<void *> *>(*post_slot_addr),
        std::memory_order_release);
    g_orig_frb_dispatcher.store(
        reinterpret_cast<FrbDispatcherFn>(*tail_target),
        std::memory_order_release);

    const uintptr_t page = nhk::page_down(disp_addr);
    const size_t page_size = nhk::host_page_size();
    if (mprotect(reinterpret_cast<void *>(page), page_size, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        g_frb_hook_failed.store(true, std::memory_order_release);
        return false;
    }
    __atomic_store_n(reinterpret_cast<uint32_t *>(disp_addr), *branch, __ATOMIC_RELEASE);
    __builtin___clear_cache(reinterpret_cast<char *>(disp_addr), reinterpret_cast<char *>(disp_addr + 4));
    if (mprotect(reinterpret_cast<void *>(page), page_size, PROT_READ | PROT_EXEC) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag,
            "Shortcut FRB: failed to restore RX permissions on %p (errno=%d)",
            reinterpret_cast<void *>(page), errno);
    }
    g_frb_hook_installed.store(true, std::memory_order_release);
    __android_log_print(ANDROID_LOG_INFO, kTag,
        "Shortcut FRB primary hook installed (lock-free ELF + 4-byte B-island) at %p -> orig=%p post_slot=%p",
        reinterpret_cast<void *>(disp_addr), reinterpret_cast<void *>(*tail_target),
        reinterpret_cast<void *>(*post_slot_addr));
    return true;
}

void update_shortcut_icon(
    const std::vector<nhk::ExecutableMapping> &mappings,
    bool active,
    bool force_frb_probe = false) {
    for (auto *gates : {&shortcut_icon_sc_gates, &shortcut_icon_bytes_gates,
            &shortcut_icon_uri_gates, &shortcut_icon_persist_gates, &shortcut_icon_refresh_gates}) {
        for (auto &gate : *gates) {
            if (source_at(mappings, gate.address) == gate.source) {
                write_native_gate(gate, active);
            }
        }
    }
    if (!active || mappings.empty()) return;
    if (!ensure_shortcut_frb_hook(force_frb_probe)) return;

    const auto generations = nhk::runtime_generations(mappings);
    if (generations.size() != 1) return;
    for (const auto &generation : generations) {
        if (generation.empty()) continue;
        const bool already_installed = std::ranges::any_of(shortcut_icon_sc_gates, [&](const NativeGate &g) {
            return source_at(generation, g.address) == g.source;
        });
        if (already_installed) continue;

        const auto gen_tag = generation[0].source_at(generation[0].begin, sizeof(uint32_t));
        if (gen_tag && std::ranges::find(shortcut_icon_missed_sources, *gen_tag) != shortcut_icon_missed_sources.end()) {
            continue;
        }

        size_t total = 0;
        for (const auto &mapping : generation) total += mapping.end - mapping.begin;
        if (total > nhk::kMaxExecutableCodeBytes) continue;

        bool read_ok = true;
        std::optional<shortcut_icon::GateSites> resolved;
        size_t resolved_count = 0;
        for (const auto &mapping : generation) {
            const size_t bytes = mapping.end - mapping.begin;
            std::vector<uint32_t> code(bytes / sizeof(uint32_t));
            if (!nhk::safe_read(mapping.begin, std::as_writable_bytes(std::span(code)))) {
                read_ok = false;
                resolved.reset();
                resolved_count = 0;
                break;
            }
            // Restore already-patched shortcut_nomask / night_icon words before scanning.
            for (const auto *gates : {&shortcut_nomask_gates, &night_icon_prefix_gates,
                    &night_icon_apply_gates, &night_icon_collect_gates, &night_icon_v1_gates}) {
                for (const auto &gate : *gates) {
                    if (mapping.source_at(gate.address, 4) != gate.source) continue;
                    auto &word = code[(gate.address - mapping.begin) / 4];
                    if (word == gate.replacement) word = gate.original;
                }
            }
            if (auto r = shortcut_icon::resolve_sites(code, mapping.begin)) {
                resolved = *r;
                ++resolved_count;
            }
        }
        if (resolved_count != 1 || !resolved) {
            if (read_ok && gen_tag && shortcut_icon_missed_sources.size() < 16) {
                shortcut_icon_missed_sources.push_back(*gen_tag);
                __android_log_print(ANDROID_LOG_WARN, kTag,
                    "Shortcut icon gates: expected 1 match, found %zu", resolved_count);
            }
            continue;
        }
        if (shortcut_icon_sc_gates.size() >= kMaxSlots
            || shortcut_icon_bytes_gates.size() >= kMaxSlots
            || shortcut_icon_uri_gates.size() >= kMaxSlots
            || shortcut_icon_persist_gates.size() >= kMaxSlots) {
            continue;
        }

        const auto &site = *resolved;
        const auto fresh = inventory();
        const auto sc_src = source_at(generation, site.sc_call_addr);
        const auto bytes_src = source_at(generation, site.bytes_call_addr);
        const auto uri_src = source_at(generation, site.uri_call_addr);
        const auto persist_src = source_at(generation, site.persist_gate_addr);
        if (!sc_src || !bytes_src || !uri_src || !persist_src
            || source_at(fresh, site.sc_call_addr) != sc_src
            || source_at(fresh, site.bytes_call_addr) != bytes_src
            || source_at(fresh, site.uri_call_addr) != uri_src
            || source_at(fresh, site.persist_gate_addr) != persist_src) {
            continue;
        }

        uint32_t live_sc = 0, live_bytes = 0, live_uri = 0, live_persist = 0;
        if (!nhk::safe_read(site.sc_call_addr, std::as_writable_bytes(std::span(&live_sc, 1)))
            || live_sc != site.sc_call_orig_insn
            || !nhk::safe_read(site.bytes_call_addr, std::as_writable_bytes(std::span(&live_bytes, 1)))
            || live_bytes != site.bytes_call_orig_insn
            || !nhk::safe_read(site.uri_call_addr, std::as_writable_bytes(std::span(&live_uri, 1)))
            || live_uri != site.uri_call_orig_insn
            || !nhk::safe_read(site.persist_gate_addr, std::as_writable_bytes(std::span(&live_persist, 1)))
            || live_persist != site.persist_orig_insn) {
            continue;
        }

        const auto sc_br = allocate_branch(
            site.sc_call_addr, reinterpret_cast<uintptr_t>(shortcut_icon_sc_gate), site.sc_call_addr + 4);
        const auto bytes_br = allocate_branch(
            site.bytes_call_addr, reinterpret_cast<uintptr_t>(shortcut_icon_bytes_gate), site.bytes_call_addr + 4);
        const auto uri_br = allocate_branch(
            site.uri_call_addr, reinterpret_cast<uintptr_t>(shortcut_icon_uri_gate), site.uri_call_addr + 4);
        const auto persist_br = allocate_branch(
            site.persist_gate_addr, reinterpret_cast<uintptr_t>(shortcut_icon_persist_gate), site.persist_gate_addr + 4);
        if (!sc_br || !bytes_br || !uri_br || !persist_br) continue;

        const auto recheck = inventory();
        if (source_at(recheck, site.sc_call_addr) != sc_src
            || source_at(recheck, site.bytes_call_addr) != bytes_src
            || source_at(recheck, site.uri_call_addr) != uri_src
            || source_at(recheck, site.persist_gate_addr) != persist_src) {
            continue;
        }

        for (auto &cid_slot : shortcut_icon_ctrl_cids) {
            cid_slot.store(0, std::memory_order_release);
        }
        shortcut_icon_pkg_off.store(site.pkg_off, std::memory_order_release);
        shortcut_icon_id_off.store(site.id_off, std::memory_order_release);
        shortcut_icon_comp_off.store(site.comp_off, std::memory_order_release);
        shortcut_icon_late_sentinel_off.store(site.late_sentinel_off, std::memory_order_release);
        shortcut_icon_sc_model_off.store(site.sc_model_off, std::memory_order_release);
        shortcut_icon_sc_this_off.store(site.sc_this_off, std::memory_order_release);
        shortcut_icon_bytes_model_off.store(site.bytes_model_off, std::memory_order_release);
        shortcut_icon_bytes_this_off.store(site.bytes_this_off, std::memory_order_release);
        shortcut_icon_uri_model_off.store(site.uri_model_off, std::memory_order_release);
        shortcut_icon_uri_this_off.store(site.uri_this_off, std::memory_order_release);
        shortcut_icon_func_id_sc.store(site.func_id_sc, std::memory_order_release);
        shortcut_icon_func_id_bytes.store(site.func_id_bytes, std::memory_order_release);
        shortcut_icon_func_id_uri.store(site.func_id_uri, std::memory_order_release);
        shortcut_icon_sc_target.store(site.sc_target_addr, std::memory_order_release);
        shortcut_icon_bytes_target.store(site.bytes_target_addr, std::memory_order_release);
        shortcut_icon_uri_target.store(site.uri_target_addr, std::memory_order_release);
        shortcut_icon_persist_skip_delta.store(site.persist_skip_delta, std::memory_order_release);
        shortcut_icon_thr_globals_off.store(site.thr_globals_off, std::memory_order_release);
        shortcut_icon_night_global_off.store(site.night_global_off, std::memory_order_release);

        auto &g_sc = shortcut_icon_sc_gates.emplace_back(
            NativeGate{site.sc_call_addr, *sc_src, site.sc_call_orig_insn, *sc_br, 0, "shortcut_icon_sc"});
        auto &g_bytes = shortcut_icon_bytes_gates.emplace_back(
            NativeGate{site.bytes_call_addr, *bytes_src, site.bytes_call_orig_insn, *bytes_br, 0, "shortcut_icon_bytes"});
        auto &g_uri = shortcut_icon_uri_gates.emplace_back(
            NativeGate{site.uri_call_addr, *uri_src, site.uri_call_orig_insn, *uri_br, 0, "shortcut_icon_uri"});
        auto &g_persist = shortcut_icon_persist_gates.emplace_back(
            NativeGate{site.persist_gate_addr, *persist_src, site.persist_orig_insn, *persist_br, 0, "shortcut_icon_persist"});

        const bool sc_ok = write_native_gate(g_sc, true);
        const bool bytes_ok = write_native_gate(g_bytes, true);
        const bool uri_ok = write_native_gate(g_uri, true);
        const bool persist_ok = write_native_gate(g_persist, true);

        bool refresh_ok = false;
        if (site.has_live_refresh() && shortcut_icon_refresh_gates.size() < kMaxSlots) {
            const auto inv = inventory();
            const auto ref_src = source_at(generation, site.refresh_call_addr);
            uint32_t live_ref = 0;
            if (ref_src && source_at(inv, site.refresh_call_addr) == ref_src
                && nhk::safe_read(site.refresh_call_addr, std::as_writable_bytes(std::span(&live_ref, 1)))
                && live_ref == site.refresh_call_orig_insn) {
                const auto ref_br = allocate_branch(
                    site.refresh_call_addr,
                    reinterpret_cast<uintptr_t>(shortcut_icon_refresh_gate),
                    site.refresh_call_addr + 4);
                if (ref_br && source_at(inventory(), site.refresh_call_addr) == ref_src) {
                    shortcut_icon_ctrl_model_off.store(site.ctrl_model_off, std::memory_order_release);
                    shortcut_icon_model_cid.store(site.shortcut_model_cid, std::memory_order_release);
                    shortcut_icon_set_sc_fn.store(site.set_sc_fn_addr, std::memory_order_release);
                    shortcut_icon_notify_fn.store(site.notify_fn_addr, std::memory_order_release);
                    auto &g_ref = shortcut_icon_refresh_gates.emplace_back(
                        NativeGate{site.refresh_call_addr, *ref_src, site.refresh_call_orig_insn, *ref_br, 0, "shortcut_icon_refresh"});
                    refresh_ok = write_native_gate(g_ref, true);
                }
            }
        }

        if (sc_ok || bytes_ok || uri_ok) {
            __android_log_print(ANDROID_LOG_INFO, kTag,
                "Shortcut icon gates installed: sc=%d(fid=%d) bytes=%d(fid=%d) uri=%d(fid=%d) persist=%d refresh=%d(cid=0x%x)",
                sc_ok ? 1 : 0, site.func_id_sc,
                bytes_ok ? 1 : 0, site.func_id_bytes,
                uri_ok ? 1 : 0, site.func_id_uri,
                persist_ok ? 1 : 0, refresh_ok ? 1 : 0, site.shortcut_model_cid);
        }
    }
}

void update_app_nomask(const std::vector<nhk::ExecutableMapping> &mappings, uint32_t mode) {
    const bool theme_active = (mode == app_nomask::kModeSkip
        || mode == app_nomask::kModeForce
        || mode == app_nomask::kModeSkipAll);
    const bool comp_active = (mode == app_nomask::kModeSkip || mode == app_nomask::kModeSkipAll);
    for (auto &gate : app_nomask_theme_gates) {
        if (source_at(mappings, gate.address) == gate.source) {
            write_native_gate(gate, theme_active);
        }
    }
    for (auto &gate : app_nomask_comp_gates) {
        if (source_at(mappings, gate.address) == gate.source) {
            write_native_gate(gate, comp_active);
        }
    }
    if (!theme_active) return;

    const auto generations = nhk::runtime_generations(mappings);
    if (generations.size() != 1) return;
    for (const auto &generation : generations) {
        if (generation.empty()) continue;
        const bool already_installed = std::ranges::any_of(app_nomask_theme_gates, [&](const NativeGate &g) {
            return source_at(generation, g.address) == g.source;
        });
        if (already_installed) continue;

        const auto gen_tag = generation[0].source_at(generation[0].begin, sizeof(uint32_t));
        if (gen_tag && std::ranges::find(app_nomask_missed_sources, *gen_tag) != app_nomask_missed_sources.end()) {
            continue;
        }

        size_t total = 0;
        for (const auto &mapping : generation) total += mapping.end - mapping.begin;
        if (total > nhk::kMaxExecutableCodeBytes) continue;

        bool read_ok = true;
        std::vector<app_nomask::GateSites> matches;
        for (const auto &mapping : generation) {
            const size_t bytes = mapping.end - mapping.begin;
            std::vector<uint32_t> code(bytes / sizeof(uint32_t));
            if (!nhk::safe_read(mapping.begin, std::as_writable_bytes(std::span(code)))) {
                read_ok = false;
                matches.clear();
                break;
            }
            app_nomask::scan_sites(code, mapping.begin, matches);
            if (matches.size() > 1) break;
        }
        if (matches.size() != 1) {
            if (read_ok && gen_tag && app_nomask_missed_sources.size() < 16) {
                app_nomask_missed_sources.push_back(*gen_tag);
                __android_log_print(ANDROID_LOG_WARN, kTag,
                    "App mask gates: expected 1 site, found %zu", matches.size());
            }
            continue;
        }
        if (app_nomask_theme_gates.size() >= kMaxSlots || app_nomask_comp_gates.size() >= kMaxSlots) continue;

        const auto &site = matches[0];
        const auto fresh = inventory();
        const auto theme_source = source_at(generation, site.theme_gate_addr);
        const auto comp_source = source_at(generation, site.comp_gate_addr);
        if (!theme_source || !comp_source
            || source_at(fresh, site.theme_gate_addr) != theme_source
            || source_at(fresh, site.comp_gate_addr) != comp_source) {
            continue;
        }

        uint32_t live_theme = 0;
        uint32_t live_comp = 0;
        if (!nhk::safe_read(site.theme_gate_addr, std::as_writable_bytes(std::span(&live_theme, 1)))
            || live_theme != site.theme_orig_insn
            || !nhk::safe_read(site.comp_gate_addr, std::as_writable_bytes(std::span(&live_comp, 1)))
            || live_comp != site.comp_orig_insn) {
            continue;
        }

        const auto theme_branch = allocate_branch(
            site.theme_gate_addr,
            reinterpret_cast<uintptr_t>(theme_stylize_gate),
            site.theme_gate_addr + 4);
        const auto comp_branch = allocate_branch(
            site.comp_gate_addr,
            reinterpret_cast<uintptr_t>(composer_nomask_gate),
            site.comp_gate_addr + 4);
        if (!theme_branch || !comp_branch) continue;
        const auto recheck = inventory();
        if (source_at(recheck, site.theme_gate_addr) != theme_source
            || source_at(recheck, site.comp_gate_addr) != comp_source) {
            continue;
        }

        app_nomask_theme_ctx_off.store(site.theme_ctx_off, std::memory_order_release);
        app_nomask_theme_pkg_off.store(site.theme_pkg_off, std::memory_order_release);
        app_nomask_theme_act_off.store(site.theme_act_off, std::memory_order_release);
        app_nomask_theme_apply_delta.store(site.theme_apply_delta, std::memory_order_release);
        app_nomask_return_async.store(site.return_async_addr, std::memory_order_release);
        app_nomask_comp_img_off.store(site.comp_img_off, std::memory_order_release);
        app_nomask_comp_pkg_off.store(site.comp_pkg_off, std::memory_order_release);
        app_nomask_comp_act_off.store(site.comp_act_off, std::memory_order_release);
        app_nomask_comp_themed_delta.store(site.comp_themed_delta, std::memory_order_release);

        auto &t_gate = app_nomask_theme_gates.emplace_back(
            NativeGate{site.theme_gate_addr, *theme_source, site.theme_orig_insn, *theme_branch, 0, "app_mask_theme"});
        auto &c_gate = app_nomask_comp_gates.emplace_back(
            NativeGate{site.comp_gate_addr, *comp_source, site.comp_orig_insn, *comp_branch, 0, "app_mask_composer"});
        const bool t_ok = write_native_gate(t_gate, theme_active);
        const bool c_ok = write_native_gate(c_gate, comp_active);
        if (t_ok || c_ok) {
            __android_log_print(ANDROID_LOG_INFO, kTag,
                "App mask gates installed: theme=%p(en=%d) comp=%p(en=%d) ret_async=%p",
                reinterpret_cast<void *>(site.theme_gate_addr), theme_active ? 1 : 0,
                reinterpret_cast<void *>(site.comp_gate_addr), comp_active ? 1 : 0,
                reinterpret_cast<void *>(site.return_async_addr));
        }
    }
}

void update_night_icon(const std::vector<nhk::ExecutableMapping> &mappings, bool active) {
    // Keep enable/disable ordering safe: enable collect & v1 before applyNightMode tail-call;
    // disable applyNightMode tail-call before collect & v1.
    if (!active) {
        for (auto &gate : night_icon_apply_gates) {
            if (source_at(mappings, gate.address) == gate.source) write_native_gate(gate, false);
        }
    }
    for (auto &gate : night_icon_prefix_gates) {
        if (source_at(mappings, gate.address) == gate.source) write_native_gate(gate, active);
    }
    for (auto &gate : night_icon_collect_gates) {
        if (source_at(mappings, gate.address) == gate.source) write_native_gate(gate, active);
    }
    for (auto &gate : night_icon_v1_gates) {
        if (source_at(mappings, gate.address) == gate.source) write_native_gate(gate, active);
    }
    if (active) {
        for (auto &gate : night_icon_apply_gates) {
            if (source_at(mappings, gate.address) == gate.source) write_native_gate(gate, true);
        }
    }
    if (!active) return;

    const auto generations = nhk::runtime_generations(mappings);
    if (generations.size() != 1) return;
    for (const auto &generation : generations) {
        if (generation.empty()) continue;
        const bool already_installed = std::ranges::any_of(night_icon_prefix_gates, [&](const NativeGate &g) {
            return source_at(generation, g.address) == g.source;
        });
        if (already_installed) continue;

        const auto gen_tag = generation[0].source_at(generation[0].begin, sizeof(uint32_t));
        if (gen_tag && std::ranges::find(night_icon_missed_sources, *gen_tag) != night_icon_missed_sources.end()) {
            continue;
        }

        size_t total = 0;
        for (const auto &mapping : generation) total += mapping.end - mapping.begin;
        if (total > nhk::kMaxExecutableCodeBytes) continue;

        bool read_ok = true;
        std::optional<night_icon::GateSites> resolved;
        size_t resolved_count = 0;
        for (const auto &mapping : generation) {
            const size_t bytes = mapping.end - mapping.begin;
            std::vector<uint32_t> code(bytes / sizeof(uint32_t));
            if (!nhk::safe_read(mapping.begin, std::as_writable_bytes(std::span(code)))) {
                read_ok = false;
                resolved.reset();
                resolved_count = 0;
                break;
            }
            if (auto r = night_icon::resolve_sites(code, mapping.begin)) {
                resolved = *r;
                ++resolved_count;
            }
        }
        if (resolved_count != 1 || !resolved) {
            if (read_ok && gen_tag && night_icon_missed_sources.size() < 16) {
                night_icon_missed_sources.push_back(*gen_tag);
                __android_log_print(ANDROID_LOG_WARN, kTag,
                    "Night mode icon gates: expected 1 match, found %zu", resolved_count);
            }
            continue;
        }
        if (night_icon_prefix_gates.size() >= kMaxSlots) continue;

        const auto &site = *resolved;
        const auto fresh = inventory();
        const auto prefix_source = source_at(generation, site.prefix_gate_addr);
        if (!prefix_source || source_at(fresh, site.prefix_gate_addr) != prefix_source) continue;

        uint32_t live_prefix = 0;
        if (!nhk::safe_read(site.prefix_gate_addr, std::as_writable_bytes(std::span(&live_prefix, 1)))
            || live_prefix != site.prefix_orig_insn) {
            continue;
        }
        const auto prefix_branch = allocate_branch(
            site.prefix_gate_addr,
            reinterpret_cast<uintptr_t>(night_icon_prefix_gate),
            site.prefix_gate_addr + 4);
        if (!prefix_branch || source_at(inventory(), site.prefix_gate_addr) != prefix_source) continue;

        night_icon_wrapped_off.store(site.wrapped_off, std::memory_order_release);
        night_icon_thr_globals_off.store(site.thr_globals_off, std::memory_order_release);
        night_icon_global_off.store(site.night_global_off, std::memory_order_release);
        night_icon_prefix_day_delta.store(site.prefix_day_delta, std::memory_order_release);

        auto &p_gate = night_icon_prefix_gates.emplace_back(
            NativeGate{site.prefix_gate_addr, *prefix_source, site.prefix_orig_insn, *prefix_branch, 0, "night_icon_prefix"});
        const bool p_ok = write_native_gate(p_gate, true);

        bool live_ok = false;
        if (site.has_live_refresh()
            && night_icon_apply_gates.size() < kMaxSlots
            && night_icon_collect_gates.size() < kMaxSlots
            && night_icon_v1_gates.size() < kMaxSlots) {
            const auto inv = inventory();
            const auto apply_src = source_at(generation, site.apply_epilogue_addr);
            const auto col_src = source_at(generation, site.collect_gate_addr);
            const auto v1_src = source_at(generation, site.v1_gate_addr);
            uint32_t live_apply = 0, live_col = 0, live_v1 = 0;
            if (apply_src && col_src && v1_src
                && source_at(inv, site.apply_epilogue_addr) == apply_src
                && source_at(inv, site.collect_gate_addr) == col_src
                && source_at(inv, site.v1_gate_addr) == v1_src
                && nhk::safe_read(site.apply_epilogue_addr, std::as_writable_bytes(std::span(&live_apply, 1)))
                && live_apply == site.apply_epilogue_orig_insn
                && nhk::safe_read(site.collect_gate_addr, std::as_writable_bytes(std::span(&live_col, 1)))
                && live_col == site.collect_orig_insn
                && nhk::safe_read(site.v1_gate_addr, std::as_writable_bytes(std::span(&live_v1, 1)))
                && live_v1 == site.v1_orig_insn) {
                const auto col_br = allocate_branch(
                    site.collect_gate_addr,
                    reinterpret_cast<uintptr_t>(night_refresh_collect_gate),
                    site.collect_gate_addr + 4);
                const auto v1_br = allocate_branch(
                    site.v1_gate_addr,
                    reinterpret_cast<uintptr_t>(night_refresh_v1_gate),
                    site.v1_gate_addr + 4);
                const auto apply_br = allocate_branch(
                    site.apply_epilogue_addr,
                    reinterpret_cast<uintptr_t>(night_icon_apply_epilogue_gate),
                    site.apply_epilogue_addr + 4);
                const auto inv2 = inventory();
                if (col_br && v1_br && apply_br
                    && source_at(inv2, site.apply_epilogue_addr) == apply_src
                    && source_at(inv2, site.collect_gate_addr) == col_src
                    && source_at(inv2, site.v1_gate_addr) == v1_src) {
                    night_icon_empty_pool_off.store(site.empty_str_pool_off, std::memory_order_release);
                    night_icon_collect_match_delta.store(site.collect_match_delta, std::memory_order_release);
                    night_icon_collect_skip_delta.store(site.collect_skip_delta, std::memory_order_release);
                    night_icon_v1_pkg_off.store(site.v1_pkg_off, std::memory_order_release);
                    night_icon_v1_skip_delta.store(site.v1_skip_delta, std::memory_order_release);
                    auto &c_gate = night_icon_collect_gates.emplace_back(
                        NativeGate{site.collect_gate_addr, *col_src, site.collect_orig_insn, *col_br, 0, "night_icon_collect"});
                    auto &v_gate = night_icon_v1_gates.emplace_back(
                        NativeGate{site.v1_gate_addr, *v1_src, site.v1_orig_insn, *v1_br, 0, "night_icon_v1"});
                    const bool c_ok = write_native_gate(c_gate, true);
                    const bool v_ok = write_native_gate(v_gate, true);
                    if (c_ok && v_ok) {
                        auto &a_gate = night_icon_apply_gates.emplace_back(
                            NativeGate{site.apply_epilogue_addr, *apply_src, site.apply_epilogue_orig_insn, *apply_br, 0, "night_icon_apply"});
                        night_icon_refresh_fn.store(site.refresh_fn_addr, std::memory_order_release);
                        live_ok = write_native_gate(a_gate, true);
                    }
                }
            }
        }

        if (p_ok) {
            __android_log_print(ANDROID_LOG_INFO, kTag,
                "Night mode icon gates installed: prefix=%p wrapped=0x%x glob=0x%x live_refresh=%d",
                reinterpret_cast<void *>(site.prefix_gate_addr),
                site.wrapped_off, site.night_global_off, live_ok ? 1 : 0);
        }
    }
}

void *worker(void *) {
    pthread_setname_np(pthread_self(), "hc-folder");
    int previous = -1000;
    bool previous_glass = false;
    bool previous_dock = false;
    bool previous_native_dock = false;
    uint32_t previous_shortcut_nomask_mode = shortcut_nomask::kModeDisabled;
    bool previous_shortcut_icon_active = false;
    uint32_t previous_app_nomask_mode = app_nomask::kModeDisabled;
    bool previous_night_icon_active = false;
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
        uint32_t shortcut_nomask_mode = shortcut_nomask::kModeDisabled;
        bool has_shortcut_nomask_gates = false;
        bool shortcut_nomask_has_missed = false;
        bool shortcut_icon_active = false;
        bool has_shortcut_icon_gates = false;
        bool shortcut_icon_has_missed = false;
        uint32_t app_nomask_mode = app_nomask::kModeDisabled;
        bool has_app_nomask_gates = false;
        bool app_nomask_has_missed = false;
        bool night_icon_active = false;
        bool has_night_icon_gates = false;
        bool night_icon_has_missed = false;
        {
            const std::lock_guard lock(observer_mutex);
            shortcut_nomask_mode = sync_shortcut_nomask_config();
            has_shortcut_nomask_gates = !shortcut_nomask_gates.empty();
            shortcut_nomask_has_missed = !shortcut_nomask_missed_sources.empty();
            shortcut_icon_active = sync_shortcut_icon_config();
            has_shortcut_icon_gates = !shortcut_icon_sc_gates.empty();
            shortcut_icon_has_missed = !shortcut_icon_missed_sources.empty()
                || g_frb_hook_failed.load(std::memory_order_acquire);
            app_nomask_mode = sync_app_nomask_config();
            has_app_nomask_gates = !app_nomask_theme_gates.empty();
            app_nomask_has_missed = !app_nomask_missed_sources.empty();
            night_icon_active = sync_night_icon_config();
            has_night_icon_gates = !night_icon_prefix_gates.empty();
            night_icon_has_missed = !night_icon_missed_sources.empty();
        }
        const bool shortcut_nomask_active = shortcut_nomask_mode != shortcut_nomask::kModeDisabled;
        const bool shortcut_nomask_changed = shortcut_nomask_mode != previous_shortcut_nomask_mode;
        const bool shortcut_nomask_pending =
            shortcut_nomask_active && !has_shortcut_nomask_gates && !shortcut_nomask_has_missed;
        const bool shortcut_nomask_needs_inventory =
            shortcut_nomask_changed
            || shortcut_nomask_pending
            || (shortcut_nomask_active && has_shortcut_nomask_gates && tick % 20 == 0);
        const bool shortcut_icon_changed = shortcut_icon_active != previous_shortcut_icon_active;
        const bool shortcut_icon_pending =
            shortcut_icon_active && !has_shortcut_icon_gates && !shortcut_icon_has_missed;
        const bool shortcut_icon_needs_inventory =
            shortcut_icon_changed
            || shortcut_icon_pending
            || (shortcut_icon_active && has_shortcut_icon_gates && tick % 20 == 0);
        const bool app_nomask_active = app_nomask_mode != app_nomask::kModeDisabled;
        const bool app_nomask_changed = app_nomask_mode != previous_app_nomask_mode;
        const bool app_nomask_pending =
            app_nomask_active && !has_app_nomask_gates && !app_nomask_has_missed;
        const bool app_nomask_needs_inventory =
            app_nomask_changed
            || app_nomask_pending
            || (app_nomask_active && has_app_nomask_gates && tick % 20 == 0);
        const bool night_icon_changed = night_icon_active != previous_night_icon_active;
        const bool night_icon_pending =
            night_icon_active && !has_night_icon_gates && !night_icon_has_missed;
        const bool night_icon_needs_inventory =
            night_icon_changed
            || night_icon_pending
            || (night_icon_active && has_night_icon_gates && tick % 20 == 0);
        if (settings.enabled || !slots.empty() || material.enabled || material.dock_enabled
            || material.native_dock_enabled || snapshot.multi_split.enabled
            || snapshot.widgets || !widget_gates.empty()
            || snapshot.appearance.enabled() || snapshot.menu.enabled() || appearance_active()
            || snapshot.folder_fullscreen_blur != 0 || folder_fullscreen_blur.load(std::memory_order_relaxed) != 0
            || snapshot.folder_viewport != 0 || folder_viewport_flags.load(std::memory_order_relaxed) != 0
            || !effect_slots.empty() || !native_gates.empty()
            || shortcut_nomask_needs_inventory
            || shortcut_icon_needs_inventory
            || app_nomask_needs_inventory
            || night_icon_needs_inventory) {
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
            update_shortcut_nomask(mappings, shortcut_nomask_mode);
            update_shortcut_icon(mappings, shortcut_icon_active);
            update_app_nomask(mappings, app_nomask_mode);
            update_night_icon(mappings, night_icon_active);
            has_shortcut_nomask_gates = !shortcut_nomask_gates.empty();
            shortcut_nomask_has_missed = !shortcut_nomask_missed_sources.empty();
            has_shortcut_icon_gates = !shortcut_icon_sc_gates.empty();
            shortcut_icon_has_missed = !shortcut_icon_missed_sources.empty()
                || g_frb_hook_failed.load(std::memory_order_acquire);
            has_app_nomask_gates = !app_nomask_theme_gates.empty();
            app_nomask_has_missed = !app_nomask_missed_sources.empty();
            has_night_icon_gates = !night_icon_prefix_gates.empty();
            night_icon_has_missed = !night_icon_missed_sources.empty();
        }
        previous_shortcut_nomask_mode = shortcut_nomask_mode;
        previous_shortcut_icon_active = shortcut_icon_active;
        previous_app_nomask_mode = app_nomask_mode;
        previous_night_icon_active = night_icon_active;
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
        const auto sc_mask_hit = shortcut_nomask_hit.exchange(0, std::memory_order_acquire);
        if (sc_mask_hit != 0) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "Shortcut mask gate fired (mode=%u)", sc_mask_hit);
        }
        if (shortcut_icon_hit.exchange(0, std::memory_order_acquire) != 0) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "Shortcut icon FRB override served PNG");
        }
        if (shortcut_icon_refresh_hit.exchange(0, std::memory_order_acquire) != 0) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "Shortcut icon live Dark Mode refresh fired");
        }
        const auto app_hit = app_nomask_hit.exchange(0, std::memory_order_acquire);
        if (app_hit != 0) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "App mask gate fired (hit=%u)", app_hit);
        }
        const auto night_hit = night_icon_hit.exchange(0, std::memory_order_acquire);
        if (night_hit != 0) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "Night mode icon gate fired (hit=%u)", night_hit);
        }
        ++tick;
        const bool waiting_for_app = effect_slots.empty() && native_gates.empty()
            && folder_fullscreen_blur_gates.empty() && folder_edge_blur_gates.empty()
            && !has_shortcut_nomask_gates && !shortcut_nomask_has_missed
            && !has_shortcut_icon_gates && !shortcut_icon_has_missed
            && !has_app_nomask_gates && !app_nomask_has_missed
            && !has_night_icon_gates && !night_icon_has_missed;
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
    const uint32_t shortcut_nomask_mode = sync_shortcut_nomask_config();
    const bool shortcut_icon_active = sync_shortcut_icon_config();
    const uint32_t app_nomask_mode = sync_app_nomask_config();
    const bool night_icon_active = sync_night_icon_config();
    if (snapshot.material.enabled || snapshot.material.dock_enabled || snapshot.material.native_dock_enabled
        || snapshot.multi_split.enabled || snapshot.widgets
        || snapshot.appearance.enabled() || snapshot.menu.enabled() || appearance_active()
            || snapshot.folder_fullscreen_blur != 0 || snapshot.folder_viewport != 0
            || shortcut_nomask_mode != shortcut_nomask::kModeDisabled || !shortcut_nomask_gates.empty()
            || shortcut_icon_active || !shortcut_icon_sc_gates.empty()
            || app_nomask_mode != app_nomask::kModeDisabled || !app_nomask_theme_gates.empty()
            || night_icon_active || !night_icon_prefix_gates.empty()) {
        const auto mappings = inventory();
        update_widgets(mappings, snapshot.widgets, 0);
        update_home_appearance(mappings, snapshot.folder_fullscreen_blur, snapshot.folder_viewport, snapshot.appearance, snapshot.menu);
        update_effects(mappings, snapshot.material, snapshot.multi_split, 0);
        update_shortcut_nomask(mappings, shortcut_nomask_mode);
        update_shortcut_icon(mappings, shortcut_icon_active, /*force_frb_probe=*/true);
        update_app_nomask(mappings, app_nomask_mode);
        update_night_icon(mappings, night_icon_active);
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
