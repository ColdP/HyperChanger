// SPDX-License-Identifier: AGPL-3.0-or-later
// Independent folder feature entry; the paused Dock observer is unchanged.
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <link.h>
#include <shadowhook.h>
#include <sys/mman.h>
#include <unistd.h>
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstring>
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
void *(*original_dlopen)(const char *, int) = nullptr;
void *(*original_android_dlopen_ext)(const char *, int, const void *) = nullptr;
pid_t entry_pid = 0;
Hook reveal_hook = nullptr;
std::atomic<bool> standalone_initialized{false};
std::atomic<bool> solidified_mode{false};
std::atomic<bool> shadowhook_ready{false};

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
    const bool active_launcher = solidified_mode.load(std::memory_order_acquire)
        ? (getuid() >= 10000)
        : (launcher() && getuid() >= 10000);
    if (active_launcher) note_widget_library(name, handle);
    start_in_child();
    // Rust launchers can report the linker callback before setprogname has been
    // called. Starting here makes the configuration observer independent of the
    // process-name hook ordering and lets native Dock hooks see the first AOT
    // image as soon as it is mapped.
    if (name != nullptr && std::string_view(name).ends_with("libapp.so") && active_launcher
        && hc_native_features_allowed()) {
        start_folder_spacing();
        refresh_home_effects_on_load();
    }
}

void *hooked_dlopen(const char *filename, int flags) {
    void *handle = original_dlopen != nullptr ? original_dlopen(filename, flags) : nullptr;
    if (handle != nullptr && filename != nullptr) {
        loaded(filename, handle);
    }
    return handle;
}

void *hooked_android_dlopen_ext(const char *filename, int flags, const void *extinfo) {
    void *handle = original_android_dlopen_ext != nullptr
        ? original_android_dlopen_ext(filename, flags, extinfo)
        : nullptr;
    if (handle != nullptr && filename != nullptr) {
        loaded(filename, handle);
    }
    return handle;
}

// Single-instruction ARM64 B-island fallback when ShadowHook cannot initialize or hook
// on newer Android linker/runtime builds. Preserves BTI C / PACIASP landing pads.
int fallback_arm64_hook(void *target, void *replace, void **backup) {
    if (target == nullptr || replace == nullptr || backup == nullptr) return -1;
    uintptr_t patch_addr = reinterpret_cast<uintptr_t>(target);
    uint32_t insn = *reinterpret_cast<const uint32_t *>(patch_addr);
    if (insn == 0xd503245fU || insn == 0xd503233fU) { // bti c / paciasp
        patch_addr += 4;
        insn = *reinterpret_cast<const uint32_t *>(patch_addr);
    }

    // Refuse PC-relative instructions we do not relocate here (except ADRP and B/BL).
    const bool is_adrp = (insn & 0x9f000000U) == 0x90000000U;
    const bool is_adr = (insn & 0x9f000000U) == 0x10000000U;
    const bool is_b_bl = (insn & 0x7c000000U) == 0x14000000U;
    const bool is_cond_b = (insn & 0xff000010U) == 0x54000000U;
    const bool is_cbz = (insn & 0x7e000000U) == 0x34000000U;
    const bool is_tbz = (insn & 0x7e000000U) == 0x36000000U;
    const bool is_ldr_lit = (insn & 0x3b000000U) == 0x18000000U;
    if (is_adr || is_cond_b || is_cbz || is_tbz || is_ldr_lit) {
        return -1;
    }

    const long raw_page_size = sysconf(_SC_PAGESIZE);
    const size_t page_size = raw_page_size > 0 ? static_cast<size_t>(raw_page_size) : 4096U;
    const uintptr_t page_mask = ~(static_cast<uintptr_t>(page_size) - 1U);
    constexpr intptr_t kReach = 128 * 1024 * 1024;

    void *island_page = MAP_FAILED;
    for (intptr_t dist = 1024 * 1024; dist < kReach; dist += 1024 * 1024) {
        for (const intptr_t dir : {-1, 1}) {
            const intptr_t hint = static_cast<intptr_t>(patch_addr & page_mask) + dir * dist;
            if (hint <= 0) continue;
            void *p = mmap(reinterpret_cast<void *>(hint), page_size,
                           PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
            if (p == MAP_FAILED) continue;
            const intptr_t rel = static_cast<intptr_t>(reinterpret_cast<uintptr_t>(p))
                - static_cast<intptr_t>(patch_addr);
            if (rel >= -kReach && rel < kReach && (rel % 4) == 0) {
                island_page = p;
                break;
            }
            munmap(p, page_size);
        }
        if (island_page != MAP_FAILED) break;
    }
    if (island_page == MAP_FAILED) return -1;

    auto *code = static_cast<uint32_t *>(island_page);
    // [0..3]: detour -> LDR X16, #8; BR X16; .quad replace
    const uintptr_t detour_addr = reinterpret_cast<uintptr_t>(&code[0]);
    const uintptr_t replace_addr = reinterpret_cast<uintptr_t>(replace);
    code[0] = 0x58000050U;
    code[1] = 0xd61f0200U;
    code[2] = static_cast<uint32_t>(replace_addr);
    code[3] = static_cast<uint32_t>(replace_addr >> 32);

    // [4..]: trampoline
    size_t t_idx = 4;
    void *trampoline_addr = &code[t_idx];
    if (is_adrp) {
        const uint32_t rd = insn & 0x1fU;
        const int64_t immlo = (insn >> 29) & 0x3;
        const int64_t immhi = (insn >> 5) & 0x7ffff;
        int64_t imm = (immhi << 2) | immlo;
        if (imm & (1LL << 20)) imm -= (1LL << 21);
        const uintptr_t target_page = static_cast<uintptr_t>(
            static_cast<int64_t>(patch_addr & ~0xfffULL) + (imm << 12));
        // MOVZ + MOVK + MOVK into rd (or LDR Xd, #8 + B +12)
        code[t_idx++] = 0x58000040U | rd; // LDR Xd, [PC+8]
        code[t_idx++] = 0x14000003U;      // B +12
        code[t_idx++] = static_cast<uint32_t>(target_page);
        code[t_idx++] = static_cast<uint32_t>(target_page >> 32);
    } else if (is_b_bl) {
        int64_t imm = insn & 0x03ffffffU;
        if (imm & (1LL << 25)) imm -= (1LL << 26);
        const uintptr_t branch_dst = static_cast<uintptr_t>(
            static_cast<int64_t>(patch_addr) + (imm << 2));
        const bool link = (insn & 0x80000000U) != 0;
        code[t_idx++] = 0x58000050U; // LDR X16, [PC+8]
        code[t_idx++] = link ? 0xd63f0200U : 0xd61f0200U; // BLR X16 / BR X16
        code[t_idx++] = static_cast<uint32_t>(branch_dst);
        code[t_idx++] = static_cast<uint32_t>(branch_dst >> 32);
    } else {
        code[t_idx++] = insn;
    }

    const uintptr_t resume_addr = patch_addr + 4;
    code[t_idx++] = 0x58000050U; // LDR X16, [PC+8]
    code[t_idx++] = 0xd61f0200U; // BR X16
    code[t_idx++] = static_cast<uint32_t>(resume_addr);
    code[t_idx++] = static_cast<uint32_t>(resume_addr >> 32);

    __builtin___clear_cache(static_cast<char *>(island_page),
                            reinterpret_cast<char *>(&code[t_idx]));
    if (mprotect(island_page, page_size, PROT_READ | PROT_EXEC) != 0) {
        munmap(island_page, page_size);
        return -1;
    }

    const uintptr_t target_page = patch_addr & page_mask;
    if (mprotect(reinterpret_cast<void *>(target_page), page_size,
                 PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        return -1;
    }
    const intptr_t rel = static_cast<intptr_t>(detour_addr) - static_cast<intptr_t>(patch_addr);
    const uint32_t branch_word = 0x14000000U | (static_cast<uint32_t>(rel / 4) & 0x03ffffffU);
    __atomic_store_n(reinterpret_cast<uint32_t *>(patch_addr), branch_word, __ATOMIC_RELEASE);
    __builtin___clear_cache(reinterpret_cast<char *>(patch_addr),
                            reinterpret_cast<char *>(patch_addr + 4));
    mprotect(reinterpret_cast<void *>(target_page), page_size, PROT_READ | PROT_EXEC);
    *backup = trampoline_addr;
    return 0;
}

int standalone_hook_func(void *target, void *replace, void **backup) {
    if (target == nullptr || replace == nullptr || backup == nullptr) return -1;
    if (shadowhook_ready.load(std::memory_order_acquire)) {
        void *stub = shadowhook_hook_func_addr(target, replace, backup);
        if (stub != nullptr && *backup != nullptr) return 0;
    }
    return fallback_arm64_hook(target, replace, backup);
}

void on_dl_init_post(struct dl_phdr_info *info, size_t, void *) {
    if (info == nullptr || info->dlpi_name == nullptr || info->dlpi_name[0] == '\0') return;
    void *handle = dlopen(info->dlpi_name, RTLD_NOLOAD);
    loaded(info->dlpi_name, handle);
}

void init_standalone_shadowhook() {
    if (standalone_initialized.exchange(true) || reveal_hook != nullptr) return;
    const int init_ret = shadowhook_init(SHADOWHOOK_MODE_UNIQUE, false);
    if (init_ret == 0) {
        shadowhook_ready.store(true, std::memory_order_release);
        shadowhook_register_dl_init_callback(nullptr, on_dl_init_post, nullptr);
    } else {
        __android_log_print(ANDROID_LOG_WARN, "HyperChangerFolder",
            "ShadowHook init returned %d, using ARM64 inline fallback", init_ret);
    }
    entry_pid = getpid();
    reveal_hook = standalone_hook_func;
    initialize_widget_backend(standalone_hook_func);

    // Hook dlopen / android_dlopen_ext directly so libapp.so is patched synchronously
    // on load even if ShadowHook's linker dl_init callback does not fire.
    void *sym_dlopen = dlsym(RTLD_DEFAULT, "dlopen");
    if (sym_dlopen != nullptr) {
        standalone_hook_func(sym_dlopen, reinterpret_cast<void *>(hooked_dlopen),
                             reinterpret_cast<void **>(&original_dlopen));
    }
    void *sym_android_dlopen = dlsym(RTLD_DEFAULT, "android_dlopen_ext");
    if (sym_android_dlopen != nullptr) {
        standalone_hook_func(sym_android_dlopen, reinterpret_cast<void *>(hooked_android_dlopen_ext),
                             reinterpret_cast<void **>(&original_android_dlopen_ext));
    }

    __android_log_print(ANDROID_LOG_INFO, "HyperChangerFolder",
        "Standalone entry pid=%d uid=%d sh_ready=%d", entry_pid, getuid(), shadowhook_ready.load());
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
