// SPDX-License-Identifier: AGPL-3.0-or-later
// Independent folder feature entry; the paused Dock observer is unchanged.
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <link.h>
#include <shadowhook.h>
#include <unistd.h>
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <string_view>
#include "module_safety.h"
#include "targets/home/widgets/widget_capabilities.h"

using Hook = int (*)(void *, void *, void **);
using Unhook = int (*)(void *);
using Loaded = void (*)(const char *, void *);
struct NativeApiEntries { uint32_t version; Hook hook_func; Unhook unhook_func; };
void start_folder_spacing();
void refresh_home_effects_on_load();
void start_dock_native_reveal(Hook);
void start_home_launch_tilt(Hook);

namespace {
void (*original_name)(const char *) = nullptr;
int (*original_property)(const char *, char *) = nullptr;
pid_t entry_pid = 0;
Hook reveal_hook = nullptr;
std::atomic<bool> standalone_initialized{false};
std::atomic<bool> solidified_mode{false};

bool launcher() {
    char name[128]{};
    FILE *file = std::fopen("/proc/self/cmdline", "r");
    if (file == nullptr) return false;
    const size_t size = std::fread(name, 1, sizeof(name) - 1, file);
    std::fclose(file);
    return size > 0 && std::string_view(name) == "com.miui.home";
}
bool spawner() {
    char path[128]{};
    const auto size = readlink("/proc/self/exe", path, sizeof(path) - 1);
    return size > 0 && std::string_view(path, size) == "/system_ext/bin/hyos_spawner";
}
void start_in_child() {
    // No thread or allocator activity in the process that will fork launchers.
    // A forked launcher still executes hyos_spawner. Its PID, unlike its exe,
    // differs from the pre-fork entry process. Also exclude the root spawner
    // that may temporarily use the launcher's process name.
    const bool is_launcher_proc = solidified_mode.load(std::memory_order_acquire)
        ? (getuid() >= 10000)
        : (launcher() && (!spawner() || getpid() != entry_pid || getuid() >= 10000));
    if (is_launcher_proc) {
        if (!hc_native_features_allowed()) return;
        start_folder_spacing();
        start_dock_native_reveal(reveal_hook);
        start_home_launch_tilt(reveal_hook);
    }
}
void process_name(const char *name) {
    if (original_name != nullptr) original_name(name);
    if (name != nullptr && std::string_view(name) == "com.miui.home") start_in_child();
}
int property_get(const char *name, char *value) {
    start_in_child();
    return original_property != nullptr ? original_property(name, value) : 0;
}
void loaded(const char *name, void *handle) {
    if (launcher() && getuid() >= 10000) note_widget_library(name, handle);
    start_in_child();
    // Rust launchers can report the linker callback before setprogname has been
    // called. Starting here makes the configuration observer independent of the
    // process-name hook ordering and lets native Dock hooks see the first AOT
    // image as soon as it is mapped.
    if (name != nullptr && std::string_view(name).ends_with("libapp.so") && launcher()
        && getuid() >= 10000 && hc_native_features_allowed()) {
        start_folder_spacing();
        refresh_home_effects_on_load();
    }
}

int standalone_hook_func(void *target, void *replace, void **backup) {
    if (target == nullptr || replace == nullptr) return -1;
    void *stub = shadowhook_hook_func_addr(target, replace, backup);
    return stub != nullptr ? 0 : -1;
}

void on_dl_init_post(struct dl_phdr_info *info, size_t, void *) {
    if (info == nullptr || info->dlpi_name == nullptr || info->dlpi_name[0] == '\0') return;
    void *handle = dlopen(info->dlpi_name, RTLD_NOLOAD);
    loaded(info->dlpi_name, handle);
}

void init_standalone_shadowhook() {
    if (standalone_initialized.exchange(true) || reveal_hook != nullptr) return;
    const int init_ret = shadowhook_init(SHADOWHOOK_MODE_UNIQUE, false);
    if (init_ret != 0) {
        __android_log_print(ANDROID_LOG_WARN, "HyperChangerFolder",
            "ShadowHook init returned %d", init_ret);
    }
    entry_pid = getpid();
    reveal_hook = standalone_hook_func;
    initialize_widget_backend(standalone_hook_func);
    shadowhook_register_dl_init_callback(nullptr, on_dl_init_post, nullptr);
    __android_log_print(ANDROID_LOG_INFO, "HyperChangerFolder",
        "Standalone ShadowHook entry pid=%d uid=%d launcher=%d", entry_pid, getuid(), launcher());
    start_in_child();
    if (getuid() >= 10000 && hc_native_features_allowed()) {
        void *app_handle = dlopen("libapp.so", RTLD_NOLOAD);
        if (app_handle != nullptr) {
            note_widget_library("libapp.so", app_handle);
            start_folder_spacing();
            refresh_home_effects_on_load();
        }
    }
}

[[gnu::constructor]] void on_hyperchanger_folder_loaded() {
    // Do not require /proc/self/cmdline == "com.miui.home" here: hyos_spawner can
    // dlopen libapp_launcher.so before setprogname() updates cmdline.
    if (getuid() < 10000) return;
    Dl_info dli{};
    if (dladdr(reinterpret_cast<const void *>(&on_hyperchanger_folder_loaded), &dli) == 0 ||
        dli.dli_fname == nullptr) {
        return;
    }
    // Auto-init only when loaded from com.miui.home's own solidified APK/lib directory,
    // never when injected from HyperChanger's APK by LSPosed (which calls native_init).
    if (std::string_view(dli.dli_fname).find("com.miui.home") == std::string_view::npos) {
        return;
    }
    solidified_mode.store(true, std::memory_order_release);
    init_standalone_shadowhook();
}
}

extern "C" [[gnu::visibility("default")]] [[gnu::used]]
Loaded native_init(const NativeApiEntries *api) {
    if (api == nullptr || api->hook_func == nullptr) return nullptr;
    entry_pid = getpid();
    reveal_hook = api->hook_func;
    initialize_widget_backend(api->hook_func);
    __android_log_print(ANDROID_LOG_INFO, "HyperChangerFolder",
        "Native entry pid=%d uid=%d spawner=%d launcher=%d", entry_pid, getuid(), spawner(), launcher());
    if (spawner() || launcher()) {
        void *target = dlsym(RTLD_DEFAULT, "__system_property_get");
        if (target != nullptr) api->hook_func(target, reinterpret_cast<void *>(property_get),
                                             reinterpret_cast<void **>(&original_property));
        target = dlsym(RTLD_DEFAULT, "setprogname");
        if (target != nullptr) api->hook_func(target, reinterpret_cast<void *>(process_name),
                                             reinterpret_cast<void **>(&original_name));
    }
    start_in_child();
    return loaded;
}

extern "C" JNIEXPORT void JNICALL
Java_btm_m_os4_hyperpatch_HomeSolidifierEntry_nativeInit(JNIEnv *, jclass) {
    init_standalone_shadowhook();
}
