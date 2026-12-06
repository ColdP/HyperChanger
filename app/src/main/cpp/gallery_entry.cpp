// SPDX-License-Identifier: AGPL-3.0-or-later
// Independent native hook entry for com.miui.gallery (HyperOS 4 Flutter/Rust runtime).
#include <android/log.h>
#include <dlfcn.h>
#include <unistd.h>

#include <cstdint>
#include <cstdio>
#include <string_view>

#include "module_safety.h"

using Hook = int (*)(void*, void*, void**);
using Unhook = int (*)(void*);
using Loaded = void (*)(const char*, void*);
struct NativeApiEntries {
    uint32_t version;
    Hook hook_func;
    Unhook unhook_func;
};

namespace hc::gallery {
void install_gallery_font_hooks(Hook hook_func);
void start_gallery_hooks();
void refresh_gallery_hooks_on_load();
}  // namespace hc::gallery

namespace {
void (*original_name)(const char*) = nullptr;
int (*original_property)(const char*, char*) = nullptr;
pid_t entry_pid = 0;
Hook g_hook_func = nullptr;

bool is_gallery_process() {
    char name[128]{};
    FILE* file = std::fopen("/proc/self/cmdline", "r");
    if (file == nullptr) return false;
    const size_t size = std::fread(name, 1, sizeof(name) - 1, file);
    std::fclose(file);
    return size > 0 && std::string_view(name) == "com.miui.gallery";
}

bool is_spawner_process() {
    char path[128]{};
    const auto size = readlink("/proc/self/exe", path, sizeof(path) - 1);
    return size > 0 && std::string_view(path, static_cast<size_t>(size)) == "/system_ext/bin/hyos_spawner";
}

void start_in_gallery_child() {
    if (is_gallery_process() && (!is_spawner_process() || getpid() != entry_pid || getuid() >= 10000)) {
        if (!hc_native_features_allowed()) return;
        hc::gallery::install_gallery_font_hooks(g_hook_func);
        hc::gallery::start_gallery_hooks();
    }
}

void process_name_hook(const char* name) {
    if (original_name != nullptr) original_name(name);
    if (name != nullptr && std::string_view(name) == "com.miui.gallery") {
        start_in_gallery_child();
    }
}

int property_get_hook(const char* name, char* value) {
    start_in_gallery_child();
    return original_property != nullptr ? original_property(name, value) : 0;
}

void on_library_loaded(const char* name, void*) {
    start_in_gallery_child();
    if (name == nullptr || !is_gallery_process() || getuid() < 10000 || !hc_native_features_allowed()) {
        return;
    }
    std::string_view sv(name);
    if (sv.ends_with("libandroid.so") || sv.ends_with("libhyper_os_flutter.so")) {
        hc::gallery::install_gallery_font_hooks(g_hook_func);
    }
    if (sv.ends_with("libapp.so")) {
        hc::gallery::install_gallery_font_hooks(g_hook_func);
        hc::gallery::refresh_gallery_hooks_on_load();
    }
}
}  // namespace

extern "C" [[gnu::visibility("default")]] [[gnu::used]]
Loaded native_init(const NativeApiEntries* api) {
    if (api == nullptr || api->hook_func == nullptr) return nullptr;
    entry_pid = getpid();
    g_hook_func = api->hook_func;
    __android_log_print(ANDROID_LOG_INFO, "HyperChangerGallery",
                        "Native entry pid=%d uid=%d spawner=%d gallery=%d",
                        entry_pid, getuid(), is_spawner_process(), is_gallery_process());
    if (is_spawner_process() || is_gallery_process()) {
        void* target = dlsym(RTLD_DEFAULT, "__system_property_get");
        if (target != nullptr) {
            api->hook_func(target, reinterpret_cast<void*>(property_get_hook),
                           reinterpret_cast<void**>(&original_property));
        }
        target = dlsym(RTLD_DEFAULT, "setprogname");
        if (target != nullptr) {
            api->hook_func(target, reinterpret_cast<void*>(process_name_hook),
                           reinterpret_cast<void**>(&original_name));
        }
    }
    start_in_gallery_child();
    return on_library_loaded;
}
