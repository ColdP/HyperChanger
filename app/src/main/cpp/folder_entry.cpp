// SPDX-License-Identifier: AGPL-3.0-or-later
// Independent folder feature entry; also coordinates solidified launcher libs & assets.
#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <array>
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <mutex>
#include <string>
#include <string_view>
#include <vector>
#include "module_safety.h"
#include <span>
#include "nativehook/got_hook_backend.h"
#include "nativehook/memory_io.h"
#include "nativehook/native_image.h"
#include "targets/home/widgets/widget_capabilities.h"

using Hook = int (*)(void *, void *, void **);
using Unhook = int (*)(void *);
using Loaded = void (*)(const char *, void *);
struct NativeApiEntries { uint32_t version; Hook hook_func; Unhook unhook_func; };
using NativeInitFn = Loaded (*)(const NativeApiEntries *);
using DlopenFn = void *(*)(const char *, int);
using AndroidDlopenExtFn = void *(*)(const char *, int, const void *);
using ShadowhookDlInfoFn = void (*)(struct dl_phdr_info *, size_t, void *);
using ShadowhookInitFn = int (*)(int, bool);
using ShadowhookHookFuncAddrFn = void *(*)(void *, void *, void **);
using ShadowhookRegisterDlInitCallbackFn = int (*)(ShadowhookDlInfoFn, ShadowhookDlInfoFn, void *);

void start_folder_spacing();
void refresh_home_effects_on_load();
void start_dock_native_reveal(Hook);
void start_home_launch_tilt(Hook);
void ensure_companion_libs_initialized();

namespace {
void (*original_name)(const char *) = nullptr;
int (*original_property)(const char *, char *) = nullptr;
pid_t entry_pid = 0;
Hook reveal_hook = nullptr;
std::atomic<bool> standalone_initialized{false};
std::atomic<bool> solidified_mode{false};
std::atomic<bool> shadowhook_ready{false};
std::atomic<bool> assets_seeded{false};
std::recursive_mutex companion_mutex;
std::atomic<bool> companion_init_active{false};
std::mutex got_hook_mutex;

DlopenFn orig_dlopen = nullptr;
AndroidDlopenExtFn orig_android_dlopen_ext = nullptr;
ShadowhookHookFuncAddrFn sh_hook_func_addr = nullptr;

struct CompanionLib {
    std::string name;
    void *handle;
    Loaded on_loaded;
    bool initialized;
};

std::vector<CompanionLib> companion_libs;
bool companion_libs_discovered = false;

std::string find_solidified_apk_path() {
    std::ifstream maps("/proc/self/maps");
    const auto entries = nhk::parse_file_mappings(maps);
    for (const auto &entry : entries) {
        const std::string_view stripped = nhk::strip_deleted(entry.path);
        if (!stripped.ends_with(".apk")) continue;
        if (stripped.find("/com.miui.home") == std::string_view::npos) continue;
        const std::string candidate(stripped);
        if (nhk::zip_stored_entry(candidate, "assets/hc_home/solidified").has_value()
            || nhk::zip_stored_entry(candidate, "assets/hc_home/hyperpatch.bin").has_value()) {
            return candidate;
        }
    }
    return {};
}

std::vector<std::string> read_manifest_lines(const std::string &apk_path, const char *entry_name) {
    std::vector<std::string> out;
    if (apk_path.empty()) return out;
    const auto span_opt = nhk::zip_stored_entry(apk_path, entry_name);
    if (!span_opt || span_opt->second == 0 || span_opt->second > 64U * 1024U) return out;
    std::ifstream apk_file(apk_path, std::ios::binary);
    if (!apk_file) return out;
    std::string buf(static_cast<size_t>(span_opt->second), '\0');
    apk_file.seekg(static_cast<std::streamoff>(span_opt->first));
    apk_file.read(buf.data(), static_cast<std::streamsize>(buf.size()));
    if (apk_file.gcount() != static_cast<std::streamsize>(buf.size())) return out;
    size_t pos = 0;
    while (pos < buf.size()) {
        size_t end = buf.find('\n', pos);
        if (end == std::string::npos) end = buf.size();
        std::string line = buf.substr(pos, end - pos);
        while (!line.empty() && (line.back() == '\r' || line.back() == ' ' || line.back() == '\t')) {
            line.pop_back();
        }
        size_t start = 0;
        while (start < line.size() && (line[start] == ' ' || line[start] == '\t')) ++start;
        if (start > 0) line.erase(0, start);
        if (!line.empty() && line.find('/') == std::string::npos && line.find("..") == std::string::npos) {
            out.push_back(std::move(line));
        }
        pos = end + 1;
    }
    return out;
}

void discover_companion_libs_locked() {
    if (companion_libs_discovered) return;
    companion_libs_discovered = true;
    const std::string apk_path = find_solidified_apk_path();
    auto names = read_manifest_lines(apk_path, "assets/hc_home/companion_libs.list");
    if (names.empty()) {
        names = {"libhyperpatch.so", "libhyperchanger_dock.so"};
    }
    for (const auto &n : names) {
        if (!n.ends_with(".so") || n == "libhyperchanger_folder.so" || n == "libshadowhook.so") continue;
        companion_libs.push_back({n, nullptr, nullptr, false});
    }
}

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

std::string self_lib_dir() {
    Dl_info dli{};
    if (dladdr(reinterpret_cast<const void *>(&self_lib_dir), &dli) == 0 || dli.dli_fname == nullptr) {
        return {};
    }
    const std::string_view full(dli.dli_fname);
    const size_t slash = full.rfind('/');
    return slash == std::string_view::npos ? std::string{} : std::string(full.substr(0, slash + 1));
}

void seed_solidified_assets_if_missing() {
    if (!solidified_mode.load(std::memory_order_acquire) || getuid() < 10000) return;
    if (assets_seeded.exchange(true, std::memory_order_acq_rel)) return;

    const std::string files_dir = "/data/user/" + std::to_string(getuid() / 100000) + "/com.miui.home/files";
    const std::string apk_path = find_solidified_apk_path();
    if (apk_path.empty()) {
        assets_seeded.store(false, std::memory_order_release);
        return;
    }

    auto config_names = read_manifest_lines(apk_path, "assets/hc_home/config_files.list");
    if (config_names.empty()) {
        config_names = {
            "hyperpatch.bin",
            "hyperchanger-safety",
            "hyperdock-reveal-duration",
            "hyperchanger-launch-tilt",
            "hyperchanger-icon-no-clip",
            "hyperchanger-night-icons",
            "hyperchanger-app-nomask",
            "hyperchanger-shortcut-nomask",
        };
    }

    bool any_missing = false;
    for (const auto &name : config_names) {
        const std::string dst = files_dir + "/" + name;
        if (access(dst.c_str(), F_OK) != 0) {
            any_missing = true;
            break;
        }
    }
    if (!any_missing) return;

    mkdir(files_dir.c_str(), 0700);
    std::ifstream apk_file(apk_path, std::ios::binary);
    if (!apk_file) return;

    for (const auto &name : config_names) {
        const std::string dst = files_dir + "/" + name;
        if (access(dst.c_str(), F_OK) == 0) continue;
        const std::string zip_entry = std::string("assets/hc_home/") + name;
        const auto span_opt = nhk::zip_stored_entry(apk_path, zip_entry);
        if (!span_opt || span_opt->second == 0 || span_opt->second > 1024U * 1024U) continue;

        std::vector<char> buf(static_cast<size_t>(span_opt->second));
        apk_file.clear();
        apk_file.seekg(static_cast<std::streamoff>(span_opt->first));
        apk_file.read(buf.data(), static_cast<std::streamsize>(buf.size()));
        if (apk_file.gcount() != static_cast<std::streamsize>(buf.size())) continue;

        const std::string tmp = dst + ".tmp";
        FILE *out = std::fopen(tmp.c_str(), "wb");
        if (out == nullptr) continue;
        const size_t written = std::fwrite(buf.data(), 1, buf.size(), out);
        std::fflush(out);
        std::fclose(out);
        if (written == buf.size()) {
            chmod(tmp.c_str(), 0600);
            if (std::rename(tmp.c_str(), dst.c_str()) != 0) std::remove(tmp.c_str());
        } else {
            std::remove(tmp.c_str());
        }
    }
    __android_log_print(ANDROID_LOG_INFO, "HyperChangerFolder",
        "Seeded solidified fallback configs from %s", apk_path.c_str());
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
        seed_solidified_assets_if_missing();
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

void notify_companion_libs_loaded(const char *name, void *handle) {
    if (companion_init_active.load(std::memory_order_acquire)) return;
    ensure_companion_libs_initialized();
    std::lock_guard<std::recursive_mutex> lock(companion_mutex);
    for (auto &lib : companion_libs) {
        if (lib.initialized && lib.on_loaded != nullptr) {
            lib.on_loaded(name, handle);
        }
    }
}

void on_libapp_ready(const char *name, void *handle) {
    const bool active_launcher = solidified_mode.load(std::memory_order_acquire)
        ? (getuid() >= 10000)
        : (launcher() && getuid() >= 10000);
    if (!active_launcher) return;
    note_widget_library(name, handle);
    start_in_child();
    if (name != nullptr && hc_native_features_allowed()) {
        const std::string_view lib_name(name);
        if (lib_name.ends_with("libapp.so") || lib_name.ends_with("libapp_launcher.so")) {
            start_folder_spacing();
            refresh_home_effects_on_load();
        }
    }
    notify_companion_libs_loaded(name, handle);
}

void loaded(const char *name, void *handle) {
    on_libapp_ready(name, handle);
}

// Single-instruction ARM64 B-island fallback when ShadowHook cannot initialize or hook.
// Only skips BTI C (which does not sign LR); never skips PACIASP so LR signing stays intact.
int fallback_arm64_hook(void *target, void *replace, void **backup) {
    if (target == nullptr || replace == nullptr || backup == nullptr) return -1;
    uintptr_t patch_addr = reinterpret_cast<uintptr_t>(target);
    uint32_t insn = *reinterpret_cast<const uint32_t *>(patch_addr);
    if (insn == 0xd503245fU) { // bti c
        patch_addr += 4;
        insn = *reinterpret_cast<const uint32_t *>(patch_addr);
    }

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
    const uintptr_t detour_addr = reinterpret_cast<uintptr_t>(&code[0]);
    const uintptr_t replace_addr = reinterpret_cast<uintptr_t>(replace);
    code[0] = 0x58000050U; // LDR X16, [PC+8]
    code[1] = 0xd61f0200U; // BR X16
    code[2] = static_cast<uint32_t>(replace_addr);
    code[3] = static_cast<uint32_t>(replace_addr >> 32);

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
        code[t_idx++] = link ? 0xd63f0200U : 0xd61f0200U;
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
    if (shadowhook_ready.load(std::memory_order_acquire) && sh_hook_func_addr != nullptr) {
        void *stub = sh_hook_func_addr(target, replace, backup);
        if (stub != nullptr && *backup != nullptr) return 0;
    }
    return fallback_arm64_hook(target, replace, backup);
}

int standalone_unhook_func(void *target) {
    return target != nullptr ? 0 : -1;
}

// --- PAC-safe ELF GOT/PLT observer for dlopen / android_dlopen_ext ---
// Modifies only data pointers in .got/.got.plt of app/launcher ELF images, never
// executable instructions in libdl.so (avoiding hardware PAC faults).
void install_got_dlopen_hooks();

void on_after_dlopen(const char *filename, void *handle) {
    if (handle == nullptr) return;
    install_got_dlopen_hooks();
    ensure_companion_libs_initialized();
    const bool maybe_libapp = filename != nullptr && std::string_view(filename).ends_with("libapp.so");
    void *app_handle = maybe_libapp
        ? handle
        : (orig_dlopen != nullptr ? orig_dlopen("libapp.so", RTLD_NOLOAD) : dlopen("libapp.so", RTLD_NOLOAD));
    if (app_handle != nullptr) {
        on_libapp_ready("libapp.so", app_handle);
    }
}

void *got_dlopen(const char *filename, int flags) {
    void *handle = orig_dlopen != nullptr ? orig_dlopen(filename, flags) : nullptr;
    on_after_dlopen(filename, handle);
    return handle;
}

void *got_android_dlopen_ext(const char *filename, int flags, const void *extinfo) {
    void *handle = orig_android_dlopen_ext != nullptr
        ? orig_android_dlopen_ext(filename, flags, extinfo)
        : nullptr;
    on_after_dlopen(filename, handle);
    return handle;
}

void patch_got_rela_table(uintptr_t bias, const Elf64_Rela *relas, size_t byte_size,
                          const Elf64_Sym *symtab, const char *strtab) {
    if (relas == nullptr || byte_size == 0 || symtab == nullptr || strtab == nullptr) return;
    const size_t count = byte_size / sizeof(Elf64_Rela);
    for (size_t i = 0; i < count; ++i) {
        const Elf64_Rela &r = relas[i];
        const uint32_t type = ELF64_R_TYPE(r.r_info);
        if (type != R_AARCH64_JUMP_SLOT && type != R_AARCH64_GLOB_DAT) continue;
        const uint32_t sym_idx = ELF64_R_SYM(r.r_info);
        if (sym_idx == 0) continue;
        Elf64_Sym sym{};
        if (!nhk::safe_read(reinterpret_cast<uintptr_t>(&symtab[sym_idx]),
                            std::as_writable_bytes(std::span(&sym, 1)))) {
            continue;
        }
        char sym_name[32]{};
        if (!nhk::safe_read(reinterpret_cast<uintptr_t>(strtab) + sym.st_name,
                            std::as_writable_bytes(std::span(sym_name, sizeof(sym_name) - 1)))) {
            continue;
        }
        sym_name[sizeof(sym_name) - 1] = '\0';
        void *expected = nullptr;
        void *replacement = nullptr;
        if (std::strcmp(sym_name, "dlopen") == 0 && orig_dlopen != nullptr) {
            expected = reinterpret_cast<void *>(orig_dlopen);
            replacement = reinterpret_cast<void *>(got_dlopen);
        } else if (std::strcmp(sym_name, "android_dlopen_ext") == 0 && orig_android_dlopen_ext != nullptr) {
            expected = reinterpret_cast<void *>(orig_android_dlopen_ext);
            replacement = reinterpret_cast<void *>(got_android_dlopen_ext);
        } else {
            continue;
        }
        const uintptr_t slot_addr = bias + static_cast<uintptr_t>(r.r_offset);
        void *current = nullptr;
        if (!nhk::safe_read(slot_addr, std::as_writable_bytes(std::span(&current, 1)))) continue;
        if (current != expected) continue;
        const int prot = nhk::read_protection(static_cast<uintptr_t>(nhk::page_down(slot_addr)));
        if (prot == 0) continue;
        (void)nhk::perform_pointer_write(slot_addr, replacement, prot);
    }
}

int got_hook_phdr_cb(struct dl_phdr_info *info, size_t, void *) {
    if (info == nullptr || info->dlpi_name == nullptr || info->dlpi_name[0] == '\0') return 0;
    const std::string_view name(info->dlpi_name);
    if (name.starts_with("/system/") || name.starts_with("/system_ext/")
        || name.starts_with("/apex/") || name.starts_with("/vendor/")
        || name.starts_with("/odm/") || name.starts_with("/product/")
        || name.starts_with("[")
        || name.find("libhyperchanger_") != std::string_view::npos
        || name.find("libshadowhook") != std::string_view::npos
        || name.find("libhyperpatch") != std::string_view::npos) {
        return 0;
    }
    const bool is_target = name.find("com.miui.home") != std::string_view::npos
        || name.ends_with("libapp_launcher.so")
        || name.ends_with("libflutter.so");
    if (!is_target) return 0;
    const Elf64_Dyn *dyn = nullptr;
    for (Elf64_Half i = 0; i < info->dlpi_phnum; ++i) {
        if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) {
            dyn = reinterpret_cast<const Elf64_Dyn *>(info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
            break;
        }
    }
    if (dyn == nullptr) return 0;

    const char *strtab = nullptr;
    const Elf64_Sym *symtab = nullptr;
    const Elf64_Rela *jmprel = nullptr;
    size_t pltrelsz = 0;
    Elf64_Sxword pltrel_type = 0;
    const Elf64_Rela *rela = nullptr;
    size_t relasz = 0;

    const auto resolve_ptr = [bias = info->dlpi_addr](Elf64_Xword v) -> uintptr_t {
        if (v == 0) return 0;
        return v >= bias ? static_cast<uintptr_t>(v) : static_cast<uintptr_t>(bias + v);
    };

    for (const Elf64_Dyn *d = dyn; d->d_tag != DT_NULL; ++d) {
        switch (d->d_tag) {
            case DT_STRTAB: strtab = reinterpret_cast<const char *>(resolve_ptr(d->d_un.d_ptr)); break;
            case DT_SYMTAB: symtab = reinterpret_cast<const Elf64_Sym *>(resolve_ptr(d->d_un.d_ptr)); break;
            case DT_JMPREL: jmprel = reinterpret_cast<const Elf64_Rela *>(resolve_ptr(d->d_un.d_ptr)); break;
            case DT_PLTRELSZ: pltrelsz = static_cast<size_t>(d->d_un.d_val); break;
            case DT_PLTREL: pltrel_type = d->d_un.d_val; break;
            case DT_RELA: rela = reinterpret_cast<const Elf64_Rela *>(resolve_ptr(d->d_un.d_ptr)); break;
            case DT_RELASZ: relasz = static_cast<size_t>(d->d_un.d_val); break;
            default: break;
        }
    }
    if (pltrel_type == DT_RELA) {
        patch_got_rela_table(info->dlpi_addr, jmprel, pltrelsz, symtab, strtab);
    }
    patch_got_rela_table(info->dlpi_addr, rela, relasz, symtab, strtab);
    return 0;
}

void install_got_dlopen_hooks() {
    std::lock_guard<std::mutex> lock(got_hook_mutex);
    if (orig_dlopen == nullptr) {
        orig_dlopen = reinterpret_cast<DlopenFn>(dlsym(RTLD_DEFAULT, "dlopen"));
    }
    if (orig_android_dlopen_ext == nullptr) {
        orig_android_dlopen_ext = reinterpret_cast<AndroidDlopenExtFn>(dlsym(RTLD_DEFAULT, "android_dlopen_ext"));
    }
    dl_iterate_phdr(got_hook_phdr_cb, nullptr);
}

void on_dl_init_post(struct dl_phdr_info *info, size_t, void *) {
    if (info == nullptr || info->dlpi_name == nullptr || info->dlpi_name[0] == '\0') return;
    const std::string_view name(info->dlpi_name);
    if (name.find("libhyperchanger_") != std::string_view::npos
        || name.find("libhyperpatch") != std::string_view::npos
        || name.find("libshadowhook") != std::string_view::npos) {
        return;
    }
    void *handle = orig_dlopen != nullptr
        ? orig_dlopen(info->dlpi_name, RTLD_NOLOAD)
        : dlopen(info->dlpi_name, RTLD_NOLOAD);
    loaded(info->dlpi_name, handle);
}

void init_standalone_shadowhook() {
    if (standalone_initialized.exchange(true) || reveal_hook != nullptr) return;
    void *sh_handle = dlopen("libshadowhook.so", RTLD_NOW | RTLD_LOCAL);
    if (sh_handle == nullptr) {
        const std::string lib_dir = self_lib_dir();
        if (!lib_dir.empty()) {
            sh_handle = dlopen((lib_dir + "libshadowhook.so").c_str(), RTLD_NOW | RTLD_LOCAL);
        }
    }
    if (sh_handle != nullptr) {
        auto sh_init = reinterpret_cast<ShadowhookInitFn>(dlsym(sh_handle, "shadowhook_init"));
        sh_hook_func_addr = reinterpret_cast<ShadowhookHookFuncAddrFn>(dlsym(sh_handle, "shadowhook_hook_func_addr"));
        auto sh_reg_dl_init = reinterpret_cast<ShadowhookRegisterDlInitCallbackFn>(
            dlsym(sh_handle, "shadowhook_register_dl_init_callback"));
        if (sh_init != nullptr && sh_hook_func_addr != nullptr) {
            const int init_ret = sh_init(1 /* SHADOWHOOK_MODE_UNIQUE */, false);
            if (init_ret == 0) {
                shadowhook_ready.store(true, std::memory_order_release);
                if (sh_reg_dl_init != nullptr) {
                    sh_reg_dl_init(nullptr, on_dl_init_post, nullptr);
                }
            } else {
                __android_log_print(ANDROID_LOG_WARN, "HyperChangerFolder",
                    "ShadowHook init returned %d, using ARM64 inline fallback", init_ret);
            }
        }
    } else {
        __android_log_print(ANDROID_LOG_WARN, "HyperChangerFolder",
            "libshadowhook.so unavailable (%s), using ARM64 inline fallback", dlerror());
    }
    entry_pid = getpid();
    reveal_hook = standalone_hook_func;
    initialize_widget_backend(standalone_hook_func);
    install_got_dlopen_hooks();
    __android_log_print(ANDROID_LOG_INFO, "HyperChangerFolder",
        "Standalone entry pid=%d uid=%d sh_ready=%d", entry_pid, getuid(), shadowhook_ready.load());
    start_in_child();
    if (getuid() >= 10000 && hc_native_features_allowed()) {
        void *app_handle = orig_dlopen != nullptr
            ? orig_dlopen("libapp.so", RTLD_NOLOAD)
            : dlopen("libapp.so", RTLD_NOLOAD);
        if (app_handle != nullptr) {
            on_libapp_ready("libapp.so", app_handle);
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
} // namespace

void ensure_companion_libs_initialized() {
    if (!solidified_mode.load(std::memory_order_acquire)) return;
    if (getuid() < 10000 || !launcher() || !hc_native_features_allowed()) return;
    if (companion_init_active.exchange(true, std::memory_order_acq_rel)) return;
    struct Guard {
        std::atomic<bool> &flag;
        ~Guard() { flag.store(false, std::memory_order_release); }
    } guard{companion_init_active};

    std::lock_guard<std::recursive_mutex> lock(companion_mutex);
    discover_companion_libs_locked();
    const std::string lib_dir = self_lib_dir();
    const NativeApiEntries entries{1, standalone_hook_func, standalone_unhook_func};

    for (auto &lib : companion_libs) {
        if (lib.initialized) continue;
        DlopenFn do_dlopen = orig_dlopen != nullptr ? orig_dlopen : dlopen;
        if (lib.handle == nullptr) {
            lib.handle = do_dlopen(lib.name.c_str(), RTLD_NOW | RTLD_LOCAL);
            if (lib.handle == nullptr && !lib_dir.empty()) {
                const std::string full_path = lib_dir + lib.name;
                lib.handle = do_dlopen(full_path.c_str(), RTLD_NOW | RTLD_LOCAL);
            }
        }
        if (lib.handle == nullptr) continue;

        auto init_fn = reinterpret_cast<NativeInitFn>(dlsym(lib.handle, "native_init"));
        if (init_fn != nullptr) {
            lib.on_loaded = init_fn(&entries);
            __android_log_print(ANDROID_LOG_INFO, "HyperChangerFolder",
                "Initialized companion native lib %s (on_loaded=%p)",
                lib.name.c_str(), reinterpret_cast<void *>(lib.on_loaded));
            if (lib.on_loaded != nullptr) {
                void *app_handle = do_dlopen("libapp.so", RTLD_NOLOAD);
                if (app_handle != nullptr) lib.on_loaded("libapp.so", app_handle);
            }
        }
        lib.initialized = true;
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
    solidified_mode.store(true, std::memory_order_release);
    init_standalone_shadowhook();
}
