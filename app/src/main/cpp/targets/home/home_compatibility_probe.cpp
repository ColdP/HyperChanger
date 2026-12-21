// SPDX-License-Identifier: AGPL-3.0-or-later
#include "home_appearance_resolver.h"
#include "dock_native_resolver.h"
#include "widgets/dart_profiles.h"
#include "dock_reveal_profiles.h"
#include "home_full_glass.h"
#include <cstring>
#include <memory>
#include "nativehook/elf_image.h"
#include <jni.h>
#include <cstdio>
#include <vector>

namespace {
constexpr size_t kMaxExecutableBytes = 64U * 1024U * 1024U;
constexpr jint kUnreadable = -1;

using namespace home_compatibility;

MatchStatus both(MatchStatus a, MatchStatus b) {
    if (a == MatchStatus::ambiguous || b == MatchStatus::ambiguous) return MatchStatus::ambiguous;
    return a == MatchStatus::unique ? b : a;
}

// Each field is a two-bit result, ordered like LauncherCheck in Kotlin.
// Value 3 is reserved for a verified entry that also needs runtime evidence.
jlong probe(FILE *file, uint64_t size) {
    std::array<std::byte, 0x3000> header{};
    const auto count = std::fread(header.data(), 1, header.size(), file);
    const auto segments = nhk::elf::parse_program_segments(std::span(header).first(count));
    if (!segments) return kUnreadable;
    home_compatibility::Result spacing, scene;
    Sites sites;
    std::array<uint8_t, 16> build{};
    if (count >= 0x1e8) std::memcpy(build.data(), header.data() + 0x1d8, 16);
    const auto abi = object_layout(build);
    std::vector<std::vector<uint32_t>> storage;
    std::vector<dock_motion::CodeRange> ranges;
    Result offset, glass;
    DockSites dock_sites;
    size_t total = 0;
    for (const auto &segment : *segments) {
        using namespace nhk::elf;
        if (segment.type != kProgramTypeLoad || !(segment.flags & kFlagExecute)) continue;
        if ((segment.flags & kFlagWrite) || (segment.offset % 4) || (segment.filesz % 4)
            || !nhk::in_image(size, segment.offset, segment.filesz)
            || segment.filesz > kMaxExecutableBytes - total) return kUnreadable;
        if (!segment.filesz) continue;
        total += segment.filesz;
        if (segment.vaddr != segment.offset || !(segment.flags & kFlagRead) ||
            segment.filesz > segment.memsz || (!ranges.empty() &&
            segment.offset < ranges.back().address + ranges.back().words.size_bytes())) return kUnreadable;
        auto &code = storage.emplace_back(segment.filesz / 4);
        if (fseeko(file, static_cast<off_t>(segment.offset), SEEK_SET) != 0
            || std::fread(code.data(), sizeof(uint32_t), code.size(), file) != code.size())
            return kUnreadable;
        ranges.push_back({static_cast<uintptr_t>(segment.offset), code});
        sites.scan(code, segment.offset, false);
        dock_sites.collect(code, segment.offset);
        for (size_t i = 0; i < code.size(); ++i) {
            const auto words = std::span(code).subspan(i);
            const auto pc = segment.offset + i * 4;
            if (code[i] == 0xa9bf79fd) {
                if (home_effects::matches_dock(words) || home_effects::matches_dock_9239(words)
                    || home_effects::matches_dock_shape(words, home_effects::kRelease338DockShape)) offset.add(pc);
            }
            if (code[i] == home_effects::kGlassShape[0] && home_effects::matches_glass(words)) glass.add(pc);
        }
        if (spacing.status != home_compatibility::MatchStatus::ambiguous)
            folder_spacing::scan_spacing(code, [&](size_t i, const auto &) {
                spacing.add(segment.offset + i * 4);
                return spacing.status != home_compatibility::MatchStatus::ambiguous;
            });
        if (scene.status != home_compatibility::MatchStatus::ambiguous)
            home_compatibility::scan_shortcut_scene(code, [&](size_t i) {
                scene.add(segment.offset + i * 4);
                return scene.status != home_compatibility::MatchStatus::ambiguous;
            });
    }
    if (total == 0) return kUnreadable;
    for (const auto &range : ranges) sites.scan(range.words, range.address, true);
    const auto read = [&](uintptr_t pc, size_t n) -> std::span<const uint32_t> {
        for (const auto &range : ranges)
            if (range.contains(pc, n)) return range.words.subspan((pc - range.address) / 4, n);
        return {};
    };
    LauncherExtras extras;
    for (const auto &range : ranges) extras.scan(range.words, range.address, read);
    const auto full = home_full_glass::locate(ranges, read);
    const auto material = both(glass.status, full.status);
    const auto dock = dock_sites.status(sites[Background]);
    const auto motion = dock_motion::resolve_hook_targets(ranges, 0);
    Result reveal;
    std::string id;
    for (auto byte : build) {
        constexpr std::string_view hex = "0123456789abcdef";
        id += hex[byte >> 4];
        id += hex[byte & 15];
    }
    for (const auto &p : dock_reveal::kProfiles) {
        if (p.build != id) continue;
        const std::array<uint32_t, 4> capture{0xa9bf79fd,0xaa0f03fd,0xd10121ef,0xaa0103e5};
        const std::array<uint32_t, 4> icon{0xa9bf79fd,0xaa0f03fd,0xaa0203e0,p.icon_entry_word3};
        if (std::ranges::equal(read(p.capture,4), capture) && std::ranges::equal(read(p.icon,4), icon))
            reveal.add(p.capture);
    }
    const auto guarded = [&](Site site) {
        return abi == ObjectLayout::unknown ? MatchStatus::missing : sites[site].status;
    };
    jlong value = 0;
    unsigned shift = 0;
    const auto add = [&](MatchStatus status, bool partial = false) {
        value |= (partial && status == MatchStatus::unique ? 3 : static_cast<jlong>(status)) << shift;
        shift += 2;
    };
    add(sites[Columns].status, true);
    add(spacing.status);
    add(sites.folder());
    add(sites.edges(abi));
    add(offset.status);
    add(dock);
    add(both(both(dock, dock_sites.family().status), material));
    add(both(dock, reveal.status), true);
    add(motion ? MatchStatus::unique : MatchStatus::missing, true);
    add(guarded(Icon));
    add(material);
    add(sites[Clear].status, true);
    add(sites.radius());
    add(sites.recents());
    add(scene.status);
    add(both(guarded(Surface), material));
    add(sites.color());
    add(both(dock, dock_sites.family().status));
    add(extras.multiple_split().status, true);
    add(extras.picker.status);
    add(extras.picker.status, true);
    return value;
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_btm_m_os4_systemuihook_HomeCompatibilityProbe_scanImage(JNIEnv *env, jobject,
        jstring path, jlong size) {
    if (!path || size <= 0) return kUnreadable;
    const char *name = env->GetStringUTFChars(path, nullptr);
    if (!name) return kUnreadable;
    FILE *file = std::fopen(name, "rb");
    env->ReleaseStringUTFChars(path, name);
    if (!file) return kUnreadable;
    const auto result = probe(file, static_cast<uint64_t>(size));
    std::fclose(file);
    return result;
}


// Check the same exported SFAnimation and rotation symbols as home_launch_tilt.
// Reading the system ELF requires neither a launcher restart nor a hook.
extern "C" JNIEXPORT jint JNICALL
Java_btm_m_os4_systemuihook_HomeCompatibilityProbe_scanSystem(JNIEnv *, jobject) {
    std::unique_ptr<FILE, decltype(&std::fclose)> file(std::fopen("/system/lib64/libgui.so", "rb"), std::fclose);
    if (!file || std::fseek(file.get(), 0, SEEK_END) != 0) return kUnreadable;
    const auto size = std::ftell(file.get());
    if (size <= 0 || size > 32 * 1024 * 1024) return kUnreadable;
    std::rewind(file.get());
    std::vector<std::byte> bytes(static_cast<size_t>(size));
    if (std::fread(bytes.data(), 1, bytes.size(), file.get()) != bytes.size()) return kUnreadable;
    // PT_DYNAMIC and the symbol tables use virtual addresses. PT_LOAD segments
    // in the on-disk file may have distinct file-to-virtual displacements.
    const auto segments = nhk::elf::parse_program_segments(bytes);
    if (!segments) return kUnreadable;
    size_t end = 0;
    for (const auto &segment : *segments) {
        if (segment.type != nhk::elf::kProgramTypeLoad) continue;
        if (segment.filesz > segment.memsz || !nhk::in_image(bytes.size(), segment.offset, segment.filesz)
            || !nhk::in_image(kMaxExecutableBytes, segment.vaddr, segment.memsz)
            || segment.vaddr < end) return kUnreadable;
        end = segment.vaddr + segment.memsz;
    }
    if (!end) return kUnreadable;
    std::vector<std::byte> image(end);
    for (const auto &segment : *segments) {
        if (segment.type == nhk::elf::kProgramTypeLoad && segment.filesz)
            std::memcpy(image.data()+segment.vaddr, bytes.data()+segment.offset, segment.filesz);
    }
    const auto elf = nhk::elf::ElfImage::make_with_segments(0, image, *segments);
    if (!elf) return kUnreadable;
    const bool start = elf->find_symbol_rva("_ZN7android21SurfaceComposerClient11Transaction16startSFAnimationERKNS_2spINS_14SurfaceControlEEERKNS2_INS_3gui17SfAnimationParamsEEE").has_value();
    const bool tilt = elf->find_symbol_rva("_ZN7android21SurfaceComposerClient11Transaction18setSurfaceRotationERKNS_2spINS_14SurfaceControlEEEffffffffff").has_value();
    return (start ? 1 : 0) | (tilt ? 2 : 0);
}
