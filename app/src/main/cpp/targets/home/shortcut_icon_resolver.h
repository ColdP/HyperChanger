// SPDX-License-Identifier: AGPL-3.0-or-later
#pragma once

#include "night_icon_resolver.h"
#include "shortcut_nomask_resolver.h"
#include "nativehook/elf_image.h"

#include <cstddef>
#include <cstdint>
#include <cstring>
#include <optional>
#include <span>
#include <string_view>
#include <vector>

namespace shortcut_icon {

// 128 KiB per ring-buffer slot holds 700+ adapted pinned shortcuts with day + night relative names.
inline constexpr size_t kTableCapacity = size_t{1} << 17;
inline constexpr size_t kRingSlots = 4;
inline constexpr size_t kPendingSlots = 8;

struct alignas(8) PendingHandoffSlot {
    uint64_t tid = 0;
    int32_t func_id = 0;
    int32_t pad0 = 0;
    const char *path = nullptr;
    uint64_t pad1 = 0;
};
static_assert(sizeof(PendingHandoffSlot) == 32);
static_assert(offsetof(PendingHandoffSlot, tid) == 0);
static_assert(offsetof(PendingHandoffSlot, func_id) == 8);
static_assert(offsetof(PendingHandoffSlot, path) == 16);

struct GateSites {
    // Shared ShortcutInfoModel field offsets & late sentinel offset.
    int32_t pkg_off = 0;
    int32_t id_off = 0;
    int32_t comp_off = 0;
    uint32_t late_sentinel_off = 0;

    // 1. UriIconMixin.setUriDrawableWithShortcutId -> bl ShortcutMenuModel.getShortcutIconDrawable
    uintptr_t set_sc_fn_addr = 0;
    uintptr_t sc_call_addr = 0;
    uint32_t sc_call_orig_insn = 0;
    uintptr_t sc_target_addr = 0;
    int32_t sc_model_off = 0;
    int32_t sc_this_off = 0;
    int32_t func_id_sc = 0;

    // 2. UriIconMixin.setUriDrawableWithIcon -> bl UriHandler.getDrawableFromBytes
    uintptr_t bytes_call_addr = 0;
    uint32_t bytes_call_orig_insn = 0;
    uintptr_t bytes_target_addr = 0;
    int32_t bytes_model_off = 0;
    int32_t bytes_this_off = 0;
    int32_t func_id_bytes = 0;

    // 3. UriIconMixin.setUriDrawableWithIconUri -> bl UriHandler.getDrawableFromUri
    uintptr_t uri_call_addr = 0;
    uint32_t uri_call_orig_insn = 0;
    uintptr_t uri_target_addr = 0;
    int32_t uri_model_off = 0;
    int32_t uri_this_off = 0;
    int32_t func_id_uri = 0;

    // 4. UriIconMixin._persistUriIconToDb -> b.ne skip_return
    uintptr_t persist_gate_addr = 0;
    uint32_t persist_orig_insn = 0;
    int32_t persist_skip_delta = 0;

    // 5. Optional live Dark Mode hot-refresh inside IconPackageRefresher.refreshPackageIcons:
    //    bl ListNotifierMixin._notifyIdUpdate -> reroutes matched shortcuts with night icons
    //    to UriIconMixin.setUriDrawableWithShortcutId(ctrl, model).
    uintptr_t refresh_call_addr = 0;
    uint32_t refresh_call_orig_insn = 0;
    uintptr_t notify_fn_addr = 0;
    int32_t ctrl_model_off = 0;
    uint32_t shortcut_model_cid = 0;

    // Global `_nightModeEnable` location (for selecting day vs night PNG path inside ASM gates).
    uint32_t thr_globals_off = 0;
    uint32_t night_global_off = 0;

    bool has_live_refresh() const {
        return refresh_call_addr != 0 &&
               notify_fn_addr != 0 &&
               set_sc_fn_addr != 0 &&
               sc_this_off < 0 &&
               ctrl_model_off >= 7 &&
               shortcut_model_cid != 0 &&
               comp_off >= 7 &&
               late_sentinel_off != 0;
    }
};

struct EncodedTable {
    size_t count = 0;
    size_t night_count = 0;
    bool truncated = false;
    size_t skipped = 0;
};

inline int32_t sign_extend(uint32_t value, unsigned bits) {
    const uint32_t shift = 32U - bits;
    return static_cast<int32_t>(value << shift) >> shift;
}

inline std::optional<size_t> branch_target_word(std::span<const uint32_t> code, size_t idx, uint32_t opcode) {
    if (idx >= code.size()) return {};
    const uint32_t w = code[idx];
    if ((w >> 26) != opcode) return {};
    const int64_t target = static_cast<int64_t>(idx) + sign_extend(w & 0x03ffffffU, 26);
    if (target < 0 || static_cast<size_t>(target) >= code.size()) return {};
    return static_cast<size_t>(target);
}

inline std::optional<size_t> find_dart_prologue(std::span<const uint32_t> code, size_t from, size_t max_back) {
    const size_t lim = from < max_back ? from : max_back;
    for (size_t back = 2; back <= lim; ++back) {
        if (code[from - back] == 0xa9bf79fdU && code[from - back + 1] == 0xaa0f03fdU) {
            return from - back;
        }
    }
    return {};
}

// Decodes an unconditional ARM64 `b +imm26` instruction and returns its destination address.
inline std::optional<uintptr_t> decode_unconditional_branch_target(uintptr_t insn_addr, uint32_t insn) {
    if ((insn >> 26) != 0x05U) return {};
    const int64_t delta = static_cast<int64_t>(sign_extend(insn & 0x03ffffffU, 26)) * 4;
    return static_cast<uintptr_t>(static_cast<int64_t>(insn_addr) + delta);
}

// Decodes `store_dart_post_cobject`, tolerating an optional leading `bti c` (`0xd503245f`)
// and either:
//   adrp x<rn>, page; str x0, [x<rn>, #imm12*8]; ret
//   adrp x<rn>, page; add x<rn>, x<rn>, #imm12; stlr x0, [x<rn>]; ret
// Returns the runtime address of the global `DART_POST_COBJECT` function-pointer slot.
inline std::optional<uintptr_t> decode_dart_post_cobject_slot(uintptr_t fn_addr, const uint32_t insns[5]) {
    size_t i = 0;
    if (insns[0] == 0xd503245fU) { // optional bti c
        i = 1;
    }
    const uint32_t w0 = insns[i];
    if ((w0 & 0x9f000000U) != 0x90000000U) return {}; // adrp
    const uint32_t rn = w0 & 0x1fU;
    const uint32_t immlo = (w0 >> 29) & 0x3U;
    const uint32_t immhi = (w0 >> 5) & 0x7ffffU;
    const int64_t imm_pages = sign_extend((immhi << 2) | immlo, 21);
    const uintptr_t page = static_cast<uintptr_t>(
        static_cast<int64_t>((fn_addr + i * 4U) & ~uintptr_t{0xfffU}) + (imm_pages << 12));

    const uint32_t w1 = insns[i + 1];
    const uint32_t w2 = insns[i + 2];
    if ((w1 & 0xffc003ffU) == (0xf9000000U | (rn << 5)) && w2 == 0xd65f03c0U) {
        const uint64_t off = static_cast<uint64_t>((w1 >> 10) & 0xfffU) * 8ULL;
        return static_cast<uintptr_t>(page + off);
    }
    // Variant B: adrp x<rn>, page; add x<rn>, x<rn>, #imm12; stlr x0, [x<rn>]; ret
    if (i + 3 < 5 &&
        (w1 & 0xffc003ffU) == (0x91000000U | (rn << 5) | rn) &&
        w2 == (0xc89ffc00U | (rn << 5)) &&
        insns[i + 3] == 0xd65f03c0U) {
        const uint64_t off = static_cast<uint64_t>((w1 >> 10) & 0xfffU);
        return static_cast<uintptr_t>(page + off);
    }
    return {};
}

// Lock-free ELF64 dynamic symbol lookup over an already-mapped image using a caller-supplied
// fault-safe memory reader `read_bytes(uintptr_t addr, std::span<std::byte> out) -> bool`.
// Avoids Bionic's `g_dl_mutex` (dlopen/dlsym/dl_iterate_phdr), preventing AB-BA deadlocks when
// invoked from the observer thread concurrently with dynamic library loads.
struct DynamicSymbolView {
    uintptr_t load_base = 0;
    uint64_t image_span = 0;
    uintptr_t symtab_addr = 0;
    uintptr_t strtab_addr = 0;
    uint64_t strtab_size = 0;
    uintptr_t gnu_hash_addr = 0;
    uintptr_t sysv_hash_addr = 0;
    std::vector<nhk::elf::ProgramSegment> load_segments;

    bool rva_in_segment(uint64_t rva, uint64_t bytes, uint32_t req_flags, uint32_t forbid_flags = 0) const {
        if (bytes == 0 || rva > UINT64_MAX - bytes) return false;
        for (const auto &seg : load_segments) {
            if (rva < seg.vaddr || seg.vaddr + seg.memsz < rva + bytes) continue;
            if ((seg.flags & req_flags) != req_flags) continue;
            if ((seg.flags & forbid_flags) != 0) continue;
            return true;
        }
        return false;
    }

    bool addr_in_segment(uintptr_t addr, uint64_t bytes, uint32_t req_flags, uint32_t forbid_flags = 0) const {
        if (addr < load_base) return false;
        return rva_in_segment(static_cast<uint64_t>(addr - load_base), bytes, req_flags, forbid_flags);
    }
};

template <typename ReadFn>
inline std::optional<DynamicSymbolView> parse_dynamic_symbol_view(
    uintptr_t load_base,
    std::span<const nhk::elf::ProgramSegment> segments,
    ReadFn &&read_bytes) {
    DynamicSymbolView view{};
    view.load_base = load_base;
    std::optional<nhk::elf::ProgramSegment> dyn_seg;
    for (const auto &seg : segments) {
        if (seg.type == nhk::elf::kProgramTypeLoad && seg.memsz > 0) {
            if (seg.vaddr + seg.memsz > view.image_span) {
                view.image_span = seg.vaddr + seg.memsz;
            }
            view.load_segments.push_back(seg);
        } else if (seg.type == nhk::elf::kProgramTypeDynamic && seg.filesz >= nhk::elf::kDynBytes) {
            dyn_seg = seg;
        }
    }
    if (!dyn_seg || view.load_segments.empty() || view.image_span == 0
        || dyn_seg->filesz > 64U * 1024U) {
        return {};
    }

    std::vector<std::byte> dyn_bytes(static_cast<size_t>(dyn_seg->filesz));
    if (!read_bytes(load_base + static_cast<uintptr_t>(dyn_seg->vaddr), dyn_bytes)) {
        return {};
    }

    const auto normalize_ptr = [&](uint64_t val) -> uintptr_t {
        if (val == 0) return 0;
        if (val >= load_base && val - load_base < view.image_span) {
            return static_cast<uintptr_t>(val);
        }
        if (val < view.image_span) {
            return load_base + static_cast<uintptr_t>(val);
        }
        return 0;
    };

    bool syment_ok = false;
    const size_t count = dyn_bytes.size() / nhk::elf::kDynBytes;
    for (size_t i = 0; i < count; ++i) {
        const std::byte *entry = dyn_bytes.data() + i * nhk::elf::kDynBytes;
        const uint64_t tag = nhk::load_le64(entry);
        if (tag == nhk::elf::kDynamicNull) break;
        const uint64_t val = nhk::load_le64(entry + 8);
        switch (static_cast<uint32_t>(tag)) {
            case nhk::elf::kDynamicSymtab: view.symtab_addr = normalize_ptr(val); break;
            case nhk::elf::kDynamicStrtab: view.strtab_addr = normalize_ptr(val); break;
            case nhk::elf::kDynamicStrsz: view.strtab_size = val; break;
            case nhk::elf::kDynamicSyment: syment_ok = (val == nhk::elf::kSymBytes); break;
            case nhk::elf::kDynamicGnuHash: view.gnu_hash_addr = normalize_ptr(val); break;
            case nhk::elf::kDynamicHash: view.sysv_hash_addr = normalize_ptr(val); break;
            default: break;
        }
    }
    if (!syment_ok || view.symtab_addr == 0 || view.strtab_addr == 0
        || view.strtab_size == 0 || (view.gnu_hash_addr == 0 && view.sysv_hash_addr == 0)) {
        return {};
    }
    if (!view.addr_in_segment(view.symtab_addr, nhk::elf::kSymBytes, nhk::elf::kFlagRead)
        || !view.addr_in_segment(view.strtab_addr, view.strtab_size, nhk::elf::kFlagRead)) {
        return {};
    }
    return view;
}

template <typename ReadFn>
inline std::optional<uintptr_t> find_dynamic_symbol(
    const DynamicSymbolView &view,
    std::string_view name,
    ReadFn &&read_bytes) {
    if (name.empty() || name.size() > 255U) return {};

    const auto check_sym = [&](uint32_t sym_idx) -> std::optional<uintptr_t> {
        const uint64_t sym_off = static_cast<uint64_t>(sym_idx) * nhk::elf::kSymBytes;
        const uintptr_t sym_addr = view.symtab_addr + static_cast<uintptr_t>(sym_off);
        if (!view.addr_in_segment(sym_addr, nhk::elf::kSymBytes, nhk::elf::kFlagRead)) return {};
        std::byte raw_sym[nhk::elf::kSymBytes]{};
        if (!read_bytes(sym_addr, raw_sym)) return {};
        const uint32_t st_name = nhk::load_le32(raw_sym);
        const uint16_t st_shndx = nhk::load_le16(raw_sym + 6);
        const uint64_t st_value = nhk::load_le64(raw_sym + 8);
        if (st_shndx == 0 || st_value == 0) return {};
        if (static_cast<uint64_t>(st_name) + name.size() + 1U > view.strtab_size) return {};
        char buf[256]{};
        if (!read_bytes(
                view.strtab_addr + st_name,
                std::as_writable_bytes(std::span(buf, name.size() + 1U)))) {
            return {};
        }
        if (buf[name.size()] != '\0' || std::memcmp(buf, name.data(), name.size()) != 0) {
            return {};
        }
        if (!view.rva_in_segment(st_value, 4U, nhk::elf::kFlagRead | nhk::elf::kFlagExecute, nhk::elf::kFlagWrite)) {
            return {};
        }
        return view.load_base + static_cast<uintptr_t>(st_value);
    };

    // Fast O(1) lookup via DT_GNU_HASH.
    if (view.gnu_hash_addr != 0
        && view.addr_in_segment(view.gnu_hash_addr, 16U, nhk::elf::kFlagRead)) {
        std::byte hdr[16]{};
        if (read_bytes(view.gnu_hash_addr, hdr)) {
            const uint32_t nbuckets = nhk::load_le32(hdr);
            const uint32_t symoffset = nhk::load_le32(hdr + 4);
            const uint32_t bloom_size = nhk::load_le32(hdr + 8);
            if (nbuckets > 0 && nbuckets <= 262144U && bloom_size > 0 && bloom_size <= 262144U) {
                uint32_t h = 5381U;
                for (char c : name) h = h * 33U + static_cast<uint8_t>(c);
                const uintptr_t buckets_addr = view.gnu_hash_addr + 16U
                    + static_cast<uintptr_t>(bloom_size) * sizeof(uint64_t);
                const uintptr_t chains_addr = buckets_addr
                    + static_cast<uintptr_t>(nbuckets) * sizeof(uint32_t);
                const uintptr_t bucket_entry = buckets_addr
                    + static_cast<uintptr_t>(h % nbuckets) * sizeof(uint32_t);
                std::byte bword[4]{};
                if (view.addr_in_segment(bucket_entry, 4U, nhk::elf::kFlagRead)
                    && read_bytes(bucket_entry, bword)) {
                    uint32_t idx = nhk::load_le32(bword);
                    if (idx >= symoffset) {
                        for (uint32_t steps = 0; steps < 65536U; ++steps, ++idx) {
                            const uintptr_t chain_entry = chains_addr
                                + static_cast<uintptr_t>(idx - symoffset) * sizeof(uint32_t);
                            std::byte cword[4]{};
                            if (!view.addr_in_segment(chain_entry, 4U, nhk::elf::kFlagRead)
                                || !read_bytes(chain_entry, cword)) {
                                break;
                            }
                            const uint32_t ch = nhk::load_le32(cword);
                            if ((ch | 1U) == (h | 1U)) {
                                if (auto hit = check_sym(idx)) return hit;
                            }
                            if ((ch & 1U) != 0U) break;
                        }
                    }
                }
            }
        }
    }

    // Fallback via DT_HASH (SYSV).
    if (view.sysv_hash_addr != 0
        && view.addr_in_segment(view.sysv_hash_addr, 8U, nhk::elf::kFlagRead)) {
        std::byte hdr[8]{};
        if (read_bytes(view.sysv_hash_addr, hdr)) {
            const uint32_t nbuckets = nhk::load_le32(hdr);
            const uint32_t nchain = nhk::load_le32(hdr + 4);
            if (nbuckets > 0 && nbuckets <= 262144U && nchain > 0 && nchain <= 262144U) {
                uint32_t h = 0;
                for (char c : name) {
                    h = (h << 4) + static_cast<uint8_t>(c);
                    const uint32_t g = h & 0xf0000000U;
                    if (g != 0U) h ^= g >> 24;
                    h &= ~g;
                }
                const uintptr_t buckets_addr = view.sysv_hash_addr + 8U;
                const uintptr_t chains_addr = buckets_addr
                    + static_cast<uintptr_t>(nbuckets) * sizeof(uint32_t);
                const uintptr_t bucket_entry = buckets_addr
                    + static_cast<uintptr_t>(h % nbuckets) * sizeof(uint32_t);
                std::byte bword[4]{};
                if (view.addr_in_segment(bucket_entry, 4U, nhk::elf::kFlagRead)
                    && read_bytes(bucket_entry, bword)) {
                    uint32_t idx = nhk::load_le32(bword);
                    for (uint32_t steps = 0; idx != 0U && idx < nchain && steps < nchain; ++steps) {
                        if (auto hit = check_sym(idx)) return hit;
                        const uintptr_t chain_entry = chains_addr
                            + static_cast<uintptr_t>(idx) * sizeof(uint32_t);
                        std::byte cword[4]{};
                        if (!view.addr_in_segment(chain_entry, 4U, nhk::elf::kFlagRead)
                            || !read_bytes(chain_entry, cword)) {
                            break;
                        }
                        idx = nhk::load_le32(cword);
                    }
                }
            }
        }
    }

    return {};
}

// Extracts the FRB v2 `func_id` and `pdeCallFfi` target from a Dart FRB wrapper:
//   wrapper -> `bl RustLibApiImpl.<method>; mov x15, x29; ldp; ret`
//   and its nearby closure calling:
//     ldr  x16, [x29, #0x10]
//     str  x16, [x15]
//     mov  x1, x0
//     ldur x2, [x29, #slot]
//     movz x3, #func_id
//     <pp load to x4>
//     bl   pdeCallFfi
inline bool extract_frb_func_id(
    std::span<const uint32_t> code,
    size_t wrapper_entry,
    int32_t &out_func_id,
    size_t &out_pde_call_ffi) {
    if (wrapper_entry + 32 >= code.size()) return false;
    if (code[wrapper_entry] != 0xa9bf79fdU || code[wrapper_entry + 1] != 0xaa0f03fdU) return false;

    std::optional<size_t> api_entry;
    const size_t wrap_end = (wrapper_entry + 44 < code.size() - 3) ? (wrapper_entry + 44) : (code.size() - 3);
    for (size_t i = wrapper_entry + 4; i < wrap_end; ++i) {
        if (code[i] == 0xa9bf79fdU && code[i + 1] == 0xaa0f03fdU) break;
        const auto tgt = branch_target_word(code, i, 0x25U);
        if (tgt &&
            code[i + 1] == 0xaa1d03efU && // mov x15, x29
            code[i + 2] == 0xa8c179fdU && // ldp x29, x30, [x15], #0x10
            code[i + 3] == 0xd65f03c0U) { // ret
            api_entry = tgt;
            break;
        }
    }
    if (!api_entry) return false;

    // Scan only the closure immediately following `api_entry` (Dart AOT emits the closure
    // right after its enclosing method: allow crossing at most 1 prologue into that closure
    // and stop on the 2nd prologue so adjacent unrelated FRB methods can never be scanned).
    const size_t scan_begin = *api_entry + 16;
    const size_t scan_end = (*api_entry + 200 < code.size() - 8) ? (*api_entry + 200) : (code.size() - 8);
    size_t prologues_seen = 0;
    for (size_t k = scan_begin; k < scan_end; ++k) {
        if (code[k] == 0xa9bf79fdU && code[k + 1] == 0xaa0f03fdU) {
            if (++prologues_seen > 1) break;
        }
        if (code[k] != 0xf9400bb0U) continue; // ldr x16, [x29, #0x10]
        if (code[k + 1] != 0xf90001f0U) continue; // str x16, [x15]
        if (code[k + 2] != 0xaa0003e1U) continue; // mov x1, x0
        if ((code[k + 3] & 0xffe00fffU) != 0xf84003a2U) continue; // ldur x2, [x29, #slot]
        const uint32_t w_mov = code[k + 4];
        if ((w_mov & 0xffe0001fU) != 0xd2800003U) continue; // movz x3, #imm16
        const int32_t fid = static_cast<int32_t>((w_mov >> 5) & 0xffffU);
        if (fid <= 0) continue;

        uint32_t dummy_pp = 0;
        size_t after_pp = 0;
        if (!night_icon::decode_pp_load(code, k + 5, 4, dummy_pp, after_pp)) continue;
        const auto pde_tgt = branch_target_word(code, after_pp, 0x25U);
        if (!pde_tgt) continue;
        if (after_pp + 4 >= code.size()) continue;
        if (code[after_pp + 1] != 0xaa1603e0U || // mov x0, x22
            code[after_pp + 2] != 0xaa1d03efU || // mov x15, x29
            code[after_pp + 3] != 0xa8c179fdU || // ldp
            code[after_pp + 4] != 0xd65f03c0U) { // ret
            continue;
        }
        out_func_id = fid;
        out_pde_call_ffi = *pde_tgt;
        return true;
    }
    return false;
}

// Discovers `ctrl_model_off` and `shortcut_model_cid` from
// `ShortcutIconGetxController._loadPinIconIfNeeded`:
//   movz x17, #ctrl_model_off; ldr w5, [x3, x17]; add x5, x5, x28, lsl #32; stur x5, [x29, #slot];
//   ldur x0, [x5, #item_type_off]; cmp x0, #0xa; b.eq +5; mov x0, x22; mov x15, x29; ldp; ret;
//   ldur x0, [x5, #-0x1]; ubfx x0, x0, #12, #20; cmp x0, #cid; b.eq +5
inline bool find_pin_model_layout(
    std::span<const uint32_t> code,
    int32_t &out_ctrl_model_off,
    uint32_t &out_model_cid) {
    size_t matches = 0;
    int32_t best_off = 0;
    uint32_t best_cid = 0;
    for (size_t i = 0; i + 18 < code.size(); ++i) {
        const uint32_t w0 = code[i];
        int32_t cand_off = 0;
        size_t p = i;
        if ((w0 & 0xffe0001fU) == 0xd2800011U && code[i + 1] == 0xb8716865U) {
            cand_off = static_cast<int32_t>((w0 >> 5) & 0xffffU);
            p = i + 2;
        } else if ((w0 & 0xffe00fffU) == 0xb8400065U) {
            cand_off = sign_extend((w0 >> 12) & 0x1ffU, 9);
            p = i + 1;
        } else {
            continue;
        }
        if (cand_off < 7 || cand_off > 4096) continue;
        if (code[p] != 0x8b1c80a5U) continue;                 // add x5, x5, x28, lsl #32
        if ((code[p + 1] & 0xffe00fffU) != 0xf80003a5U) continue; // stur x5, [x29, #slot]
        if ((code[p + 2] & 0xffe00fffU) != 0xf84000a0U) continue; // ldur x0, [x5, #item_type_off]
        if (code[p + 3] != 0xf100281fU) continue;             // cmp x0, #0xa
        if (code[p + 4] != 0x540000a0U) continue;             // b.eq +5
        if (code[p + 5] != 0xaa1603e0U) continue;             // mov x0, x22
        if (code[p + 6] != 0xaa1d03efU) continue;             // mov x15, x29
        if (code[p + 7] != 0xa8c179fdU) continue;             // ldp x29, x30, [x15], #0x10
        if (code[p + 8] != 0xd65f03c0U) continue;             // ret
        if (code[p + 9] != 0xf85ff0a0U) continue;             // ldur x0, [x5, #-0x1]
        if (code[p + 10] != 0xd34c7c00U) continue;            // ubfx x0, x0, #12, #20

        uint32_t cid = 0;
        size_t after_cmp = 0;
        if ((code[p + 11] & 0xffc003ffU) == 0xf100001fU) {
            cid = (code[p + 11] >> 10) & 0xfffU;
            after_cmp = p + 12;
        } else if ((code[p + 11] & 0xffe0001fU) == 0xd2800011U && code[p + 12] == 0xeb11001fU) {
            cid = (code[p + 11] >> 5) & 0xffffU;
            after_cmp = p + 13;
        } else {
            continue;
        }
        if (cid == 0 || after_cmp >= code.size() || code[after_cmp] != 0x540000a0U) continue;

        best_off = cand_off;
        best_cid = cid;
        ++matches;
    }
    if (matches != 1) return false;
    out_ctrl_model_off = best_off;
    out_model_cid = best_cid;
    return true;
}

// Conservative AArch64 check: returns true if `insn` can write general-purpose register x1/w1.
inline bool insn_writes_x1(uint32_t insn) {
    const uint32_t op0 = (insn >> 25) & 0xfU;
    const uint32_t rd = insn & 0x1fU;
    const uint32_t rn = (insn >> 5) & 0x1fU;
    // Data Processing - Immediate (100x) and Data Processing - Register (x101).
    if ((op0 & 0xeU) == 0x8U || (op0 & 0x7U) == 0x5U) {
        return rd == 1U;
    }
    // Branches / System: only `mrs x1, ...` writes x1 (`bl`/`blr` are handled separately).
    if ((op0 & 0xeU) == 0xaU) {
        return (insn & 0xfff00000U) == 0xd5300000U && rd == 1U;
    }
    // Loads and Stores (x1x0).
    if ((op0 & 0x5U) == 0x4U) {
        const bool is_simd = ((insn >> 26) & 1U) != 0U;
        // Load/store register pair (ldp/stp/ldnp/stnp/ldpsw).
        if ((insn & 0x3a000000U) == 0x28000000U) {
            const bool is_load = ((insn >> 22) & 1U) != 0U;
            const bool writeback = ((insn >> 23) & 1U) != 0U;
            if (writeback && rn == 1U) return true;
            if (!is_simd && is_load && (rd == 1U || ((insn >> 10) & 0x1fU) == 1U)) return true;
            return false;
        }
        // Load register (literal; excludes PRFM literal with opc == 3).
        if ((insn & 0x3b000000U) == 0x18000000U) {
            return !is_simd && (insn >> 30) != 3U && rd == 1U;
        }
        // Load/store register (unsigned immediate).
        if ((insn & 0x3b000000U) == 0x39000000U) {
            const uint32_t opc = (insn >> 22) & 3U;
            const bool is_prfm = ((insn >> 30) == 3U && opc == 2U);
            return !is_simd && !is_prfm && opc != 0U && rd == 1U;
        }
        // Load/store register (unscaled / pre-index / post-index / reg-offset / LSE atomics / PAC ldraa/ldrab).
        if ((insn & 0x3b000000U) == 0x38000000U) {
            const uint32_t opc = (insn >> 22) & 3U;
            const bool bit21 = ((insn >> 21) & 1U) != 0U;
            const uint32_t idx_bits = (insn >> 10) & 3U;
            if (!bit21) {
                if ((idx_bits == 1U || idx_bits == 3U) && rn == 1U) return true;
                const bool is_prfum = ((insn >> 30) == 3U && opc == 2U && idx_bits == 0U);
                return !is_simd && !is_prfum && opc != 0U && rd == 1U;
            }
            if (idx_bits == 2U) { // register-offset load/store
                const bool is_prfm = ((insn >> 30) == 3U && opc == 2U);
                return !is_simd && !is_prfm && opc != 0U && rd == 1U;
            }
            if (idx_bits == 3U && rn == 1U) return true; // LDRAA/LDRAB pre-index writeback
            // LSE atomics (bit21 == 1, idx_bits == 0) and LDRAA/LDRAB (idx_bits == 1/3) write Rt.
            return !is_simd && rd == 1U;
        }
        // RCPC2 LDAPUR / STLUR (unscaled ordered load/store).
        if ((insn & 0x3f200c00U) == 0x19000000U) {
            const uint32_t opc = (insn >> 22) & 3U;
            return opc != 0U && rd == 1U;
        }
        // Load/store exclusive / ordered / CAS / CASP.
        if ((insn & 0x3f000000U) == 0x08000000U) {
            const bool o2 = ((insn >> 23) & 1U) != 0U;
            const bool is_load = ((insn >> 22) & 1U) != 0U;
            const bool o1 = ((insn >> 21) & 1U) != 0U;
            const uint32_t rs = (insn >> 16) & 0x1fU;
            const uint32_t rt2 = (insn >> 10) & 0x1fU;
            if (o2 && o1) return rs == 1U; // CAS / CASA / CASL / CASAL
            if (!o2 && o1 && ((insn >> 31) & 1U) == 0U) return rs == 0U || rs == 1U; // CASP*
            if (is_load) return rd == 1U || (!o2 && o1 && rt2 == 1U); // LDXR/LDAR/LDXP/LDAXP
            return !o2 && rs == 1U; // STXR/STLXR/STXP/STLXP
        }
        // SIMD LD1..4 / ST1..4 post-index base register writeback.
        if ((insn & 0xbe800000U) == 0x0c800000U && rn == 1U) {
            return true;
        }
        return false;
    }
    // FP/SIMD-to-GP conversions/moves that write x1/w1.
    if ((op0 & 0x7U) == 0x7U) {
        if ((insn & 0x7f20fc00U) == 0x1e200000U && rd == 1U) {
            const uint32_t fop = (insn >> 16) & 7U;
            if (fop != 2U && fop != 3U && fop != 7U) return true; // FP->GP convert/fmov/fjcvtzs
        }
        if ((insn & 0x7f3e0000U) == 0x1e180000U && rd == 1U) return true; // fixed-point fcvtzs/fcvtzu
        if ((insn & 0xbfe0ec00U) == 0x0e002c00U && rd == 1U) return true; // UMOV / SMOV
    }
    return false;
}

// Resolves the Dart FP-relative spill slot of `this` (`x1`) in a UriIconMixin method prologue.
// Scans from `entry + 2` up to the first `bl`/`blr` or `x1` clobber (max +24 words) for
// `stur x1, [x29, #slot]` with `slot <= -16` (excluding `-8` async `:suspend_state`) and
// `slot != model_off`, and confirms the slot is reloaded before `call_idx`.
inline int32_t find_prologue_this_slot(
    std::span<const uint32_t> code,
    size_t entry,
    int32_t model_off,
    size_t call_idx) {
    const size_t scan_end = (entry + 24 < call_idx) ? (entry + 24) : call_idx;
    int32_t found_off = 0;
    for (size_t p = entry + 2; p < scan_end; ++p) {
        if (p + 1 < scan_end && code[p] == 0xa9bf79fdU && code[p + 1] == 0xaa0f03fdU) break;
        if (branch_target_word(code, p, 0x25U).has_value()) break; // stop at first `bl`
        if ((code[p] & 0xfffffc1fU) == 0xd63f0000U) break;         // stop at first `blr`
        if ((code[p] & 0xffe00fffU) == 0xf80003a1U) { // stur x1, [x29, #imm9]
            const int32_t slot = sign_extend((code[p] >> 12) & 0x1ffU, 9);
            if (slot <= -16 && slot >= -256 && (slot & 7) == 0 && slot != model_off) {
                found_off = slot;
                break;
            }
        }
        if (insn_writes_x1(code[p])) break;
    }
    if (found_off == 0) return 0;
    // Confirm `found_off` is reloaded before `call_idx` (e.g. to pass `this` to `setUriIconImage`).
    for (size_t k = entry + 2; k < call_idx; ++k) {
        if ((code[k] & 0xffe00fe0U) == 0xf84003a0U) { // ldur x<rt>, [x29, #imm9]
            if (sign_extend((code[k] >> 12) & 0x1ffU, 9) == found_off) {
                return found_off;
            }
        }
    }
    return 0;
}

// Structurally resolves all in-launcher shortcut icon override sites in com.miui.home's libapp.so.
// Zero hardcoded RVAs, struct offsets, Dart pool indices, or FRB func_ids.
inline std::optional<GateSites> resolve_sites(std::span<const uint32_t> code, uintptr_t base) {
    if (code.size() < 256) return {};

    // 1. Anchor on the unique `UriIconMixin.setUriIconImage` gate already verified by shortcut_nomask.
    std::vector<shortcut_nomask::GateSite> nomask_sites;
    shortcut_nomask::scan_sites(code, base, nomask_sites);
    if (nomask_sites.size() != 1) return {};
    const auto &anchor = nomask_sites[0];
    const size_t gate_idx = (anchor.gate_addr - base) / sizeof(uint32_t);
    const auto set_uri_img_entry = find_dart_prologue(code, gate_idx, 256);
    if (!set_uri_img_entry) return {};

    GateSites out{};
    out.pkg_off = anchor.pkg_off;
    out.id_off = anchor.id_off;

    // 2. Locate `UriIconMixin._persistUriIconToDb` from `setUriIconImage` tail.
    {
        size_t persist_matches = 0;
        const size_t tail_end = (gate_idx + 96 < code.size()) ? (gate_idx + 96) : code.size();
        for (size_t k = gate_idx + 12; k < tail_end; ++k) {
            if (k + 1 < tail_end && code[k] == 0xa9bf79fdU && code[k + 1] == 0xaa0f03fdU) break;
            const auto callee = branch_target_word(code, k, 0x25U);
            if (!callee || *callee + 32 >= code.size()) continue;
            if (code[*callee] != 0xa9bf79fdU || code[*callee + 1] != 0xaa0f03fdU) continue;
            // Inside `_persistUriIconToDb`:
            //   ldur w1, [x0, #icon_off]; add x1, x1, x28, lsl #32; cmp w1, w22; b.ne skip_return
            // where skip_return is `mov x0, x22; mov x15, x29; ldp; ret`.
            const size_t c_end = (*callee + 32 < code.size() - 4) ? (*callee + 32) : (code.size() - 4);
            for (size_t j = *callee + 6; j + 3 < c_end; ++j) {
                if (code[j] == 0xa9bf79fdU && code[j + 1] == 0xaa0f03fdU) break;
                if ((code[j] & 0xffe00fffU) != 0xb8400001U) continue;
                if (code[j + 1] != 0x8b1c8021U) continue;
                if (code[j + 2] != 0x6b16003fU) continue;
                const uint32_t w_bne = code[j + 3];
                if ((w_bne & 0xff00001fU) != 0x54000001U) continue; // b.ne +imm19
                const int32_t rel = sign_extend((w_bne >> 5) & 0x7ffffU, 19);
                if (rel < 4 || rel > 16) continue;
                const size_t skip = (j + 3) + static_cast<size_t>(rel);
                if (skip + 3 >= code.size()) continue;
                if (code[skip] == 0xaa1603e0U &&
                    code[skip + 1] == 0xaa1d03efU &&
                    code[skip + 2] == 0xa8c179fdU &&
                    code[skip + 3] == 0xd65f03c0U) {
                    out.persist_gate_addr = base + (j + 3) * sizeof(uint32_t);
                    out.persist_orig_insn = w_bne;
                    out.persist_skip_delta = (rel - 1) * 4;
                    ++persist_matches;
                    break;
                }
            }
        }
        if (persist_matches != 1) return {};
    }

    // 3. Find all 3 UriIconMixin callers of `setUriIconImage` and extract their FRB call sites.
    size_t sc_matches = 0;
    size_t bytes_matches = 0;
    size_t uri_matches = 0;
    size_t pde_sc = 0, pde_bytes = 0, pde_uri = 0;

    for (size_t i = 24; i < code.size(); ++i) {
        const auto tgt = branch_target_word(code, i, 0x25U);
        if (!tgt || *tgt != *set_uri_img_entry) continue;
        const auto caller_entry = find_dart_prologue(code, i, 96);
        if (!caller_entry) continue;

        // Classify caller A: `UriIconMixin.setUriDrawableWithShortcutId`
        // Has `ldur x0, [x29, #sc_model_off]`, `[x0, #id_off]`, `[x0, #pkg_off]`, `[x0, #comp_off]`,
        // late sentinel check `[x27, #late_sentinel_off]`, and `bl getShortcutIconDrawable`.
        bool matched_this_caller = false;
        for (size_t j = *caller_entry + 4; j + 16 < i; ++j) {
            int32_t cand_id = 0;
            size_t after_id = 0;
            if (!shortcut_nomask::decode_compressed_x0_field(code, j, 3, cand_id, after_id)) continue;
            if (cand_id != out.id_off || after_id + 1 >= i) continue;
            if (code[after_id] != 0xb8407061U) continue; // ldur w1, [x3, #7]
            if ((code[after_id + 1] & 0xff00001fU) != 0x34000001U) continue; // cbz w1, ...
            if (j < 1 || (code[j - 1] & 0xffe00fffU) != 0xf84003a0U) continue; // ldur x0, [x29, #sc_model_off]
            const int32_t sc_model_off = sign_extend((code[j - 1] >> 12) & 0x1ffU, 9);
            if (sc_model_off >= 0 || sc_model_off < -256) continue;

            int32_t cand_comp = 0;
            uint32_t cand_sentinel = 0;
            std::optional<size_t> sc_call;
            std::optional<size_t> sc_target;
            for (size_t m = after_id + 2; m + 5 < i; ++m) {
                int32_t tmp_comp = 0;
                size_t after_comp = 0;
                if (cand_comp == 0 &&
                    shortcut_nomask::decode_compressed_x0_field(code, m, 1, tmp_comp, after_comp) &&
                    after_comp + 2 < i) {
                    uint32_t sent_off = 0;
                    size_t after_sent = 0;
                    if (night_icon::decode_pp_load(code, after_comp, 16, sent_off, after_sent) &&
                        after_sent + 1 < i &&
                        code[after_sent] == 0x6b10003fU &&                 // cmp w1, w16
                        (code[after_sent + 1] & 0xff00001fU) == 0x54000000U) { // b.eq
                        cand_comp = tmp_comp;
                        cand_sentinel = sent_off;
                    }
                }
                if (cand_comp != 0 && code[m] == 0xaa0503e1U) { // mov x1, x5
                    if (const auto call_tgt = branch_target_word(code, m + 1, 0x25U)) {
                        sc_call = m + 1;
                        sc_target = call_tgt;
                        break;
                    }
                }
            }
            if (cand_comp != 0 && sc_call && sc_target) {
                int32_t fid = 0;
                size_t pde = 0;
                if (extract_frb_func_id(code, *sc_target, fid, pde)) {
                    out.set_sc_fn_addr = base + (*caller_entry) * sizeof(uint32_t);
                    out.sc_call_addr = base + (*sc_call) * sizeof(uint32_t);
                    out.sc_call_orig_insn = code[*sc_call];
                    out.sc_target_addr = base + (*sc_target) * sizeof(uint32_t);
                    out.sc_model_off = sc_model_off;
                    out.sc_this_off = find_prologue_this_slot(code, *caller_entry, sc_model_off, i);
                    out.comp_off = cand_comp;
                    out.late_sentinel_off = cand_sentinel;
                    out.func_id_sc = fid;
                    pde_sc = pde;
                    ++sc_matches;
                    matched_this_caller = true;
                }
            }
            break;
        }
        if (matched_this_caller) continue;

        // Classify caller B: `UriIconMixin.setUriDrawableWithIcon`
        // Preceding `bl setUriIconImage` by ~6..10 words:
        //   ldur x1, [x29, #bytes_model_off]; bl iconNeedApplyStyle; eor x1, x0, #0x10; str x1, [x15]
        if (i >= *caller_entry + 16) {
            int32_t bytes_model_off = 0;
            size_t need_style_idx = 0;
            for (size_t k = i - 10; k + 3 < i; ++k) {
                if ((code[k] & 0xffe00fffU) == 0xf84003a1U &&
                    branch_target_word(code, k + 1, 0x25U) &&
                    code[k + 2] == 0xd27c0001U && // eor x1, x0, #0x10
                    code[k + 3] == 0xf90001e1U) { // str x1, [x15]
                    bytes_model_off = sign_extend((code[k] >> 12) & 0x1ffU, 9);
                    need_style_idx = k;
                    break;
                }
            }
            if (need_style_idx != 0 && bytes_model_off < 0 && bytes_model_off >= -256) {
                // Find `blr x30; mov x1, x0; bl getDrawableFromBytes; mov x1, x0; stur x1, [x29, ...]; bl _await`.
                for (size_t m = *caller_entry + 6; m + 5 < need_style_idx; ++m) {
                    if (code[m] == 0xd63f03c0U &&     // blr x30
                        code[m + 1] == 0xaa0003e1U && // mov x1, x0
                        code[m + 3] == 0xaa0003e1U && // mov x1, x0
                        (code[m + 4] & 0xffe00fffU) == 0xf80003a1U &&
                        branch_target_word(code, m + 5, 0x25U)) {
                        const auto call_tgt = branch_target_word(code, m + 2, 0x25U);
                        int32_t fid = 0;
                        size_t pde = 0;
                        if (call_tgt && extract_frb_func_id(code, *call_tgt, fid, pde)) {
                            out.bytes_call_addr = base + (m + 2) * sizeof(uint32_t);
                            out.bytes_call_orig_insn = code[m + 2];
                            out.bytes_target_addr = base + (*call_tgt) * sizeof(uint32_t);
                            out.bytes_model_off = bytes_model_off;
                            out.bytes_this_off = find_prologue_this_slot(code, *caller_entry, bytes_model_off, i);
                            out.func_id_bytes = fid;
                            pde_bytes = pde;
                            ++bytes_matches;
                            matched_this_caller = true;
                            break;
                        }
                    }
                }
            }
        }
        if (matched_this_caller) continue;

        // Classify caller C: `UriIconMixin.setUriDrawableWithIconUri`
        // Has `bl Uri.parse; mov x1, x0; stur x0, [x29, ...]; bl getDrawableFromUri; mov x1, x0; stur x1, ...; bl _await`
        // and `ldur x2, [x29, #uri_model_off]` right before `bl setUriIconImage`.
        if (i >= *caller_entry + 16 && i >= 3) {
            int32_t uri_model_off = 0;
            for (size_t k = i - 4; k < i; ++k) {
                if ((code[k] & 0xffe00fffU) == 0xf84003a2U) {
                    uri_model_off = sign_extend((code[k] >> 12) & 0x1ffU, 9);
                    break;
                }
            }
            if (uri_model_off < 0 && uri_model_off >= -256) {
                for (size_t m = *caller_entry + 6; m + 6 < i; ++m) {
                    if (branch_target_word(code, m, 0x25U) &&
                        code[m + 1] == 0xaa0003e1U && // mov x1, x0
                        (code[m + 2] & 0xffe00fffU) == 0xf80003a0U && // stur x0, [x29, #uri_slot]
                        code[m + 4] == 0xaa0003e1U && // mov x1, x0
                        (code[m + 5] & 0xffe00fffU) == 0xf80003a1U && // stur x1, [x29, #fut_slot]
                        branch_target_word(code, m + 6, 0x25U)) {
                        const auto call_tgt = branch_target_word(code, m + 3, 0x25U);
                        int32_t fid = 0;
                        size_t pde = 0;
                        if (call_tgt && extract_frb_func_id(code, *call_tgt, fid, pde)) {
                            out.uri_call_addr = base + (m + 3) * sizeof(uint32_t);
                            out.uri_call_orig_insn = code[m + 3];
                            out.uri_target_addr = base + (*call_tgt) * sizeof(uint32_t);
                            out.uri_model_off = uri_model_off;
                            out.uri_this_off = find_prologue_this_slot(code, *caller_entry, uri_model_off, i);
                            out.func_id_uri = fid;
                            pde_uri = pde;
                            ++uri_matches;
                            break;
                        }
                    }
                }
            }
        }
    }

    if (sc_matches != 1 || bytes_matches != 1 || uri_matches != 1) return {};
    if (pde_sc == 0 || pde_sc != pde_bytes || pde_sc != pde_uri) return {};
    if (out.func_id_sc == out.func_id_bytes ||
        out.func_id_sc == out.func_id_uri ||
        out.func_id_bytes == out.func_id_uri) {
        return {};
    }

    // 4. Resolve global `_nightModeEnable` location & optional live Dark Mode hot-refresh site
    //    directly via `find_apply_site` + `find_refresh_sites` (decoupled from `find_prefix_site`
    //    so a prefix-site mismatch never disables shortcut Dark Mode switching).
    night_icon::GateSites night_sites{};
    if (night_icon::find_apply_site(code, base, night_sites)) {
        out.thr_globals_off = night_sites.thr_globals_off;
        out.night_global_off = night_sites.night_global_off;
        night_icon::find_refresh_sites(code, base, night_sites);

        if (night_sites.refresh_fn_addr != 0 && night_sites.refresh_fn_addr >= base) {
            const size_t ref_entry = (night_sites.refresh_fn_addr - base) / sizeof(uint32_t);
            const size_t ref_end = (ref_entry + 512 < code.size() - 6) ? (ref_entry + 512) : (code.size() - 6);
            size_t notify_matches = 0;
            size_t found_call = 0;
            size_t found_notify = 0;
            for (size_t k = ref_entry + 16; k < ref_end; ++k) {
                if (code[k] == 0xa9bf79fdU && code[k + 1] == 0xaa0f03fdU) break;
                if ((code[k] & 0xffe00fffU) != 0xf84003a1U) continue;     // ldur x1, [x29, #ctrl]
                if ((code[k + 1] & 0xffe00fffU) != 0xf84003a2U) continue; // ldur x2, [x29, #id]
                const auto notify_tgt = branch_target_word(code, k + 2, 0x25U);
                if (!notify_tgt) continue;
                if ((code[k + 3] & 0xffe00fffU) != 0xf84003a3U) continue; // ldur x3, [x29, #iter]
                if (code[k + 4] != 0xd2800020U) continue;                 // mov x0, #1
                if (code[k + 5] != 0xd2800024U) continue;                 // mov x4, #1
                const auto back_b = branch_target_word(code, k + 6, 0x05U);
                if (!back_b || *back_b < ref_entry || *back_b >= k) continue;
                found_call = k + 2;
                found_notify = *notify_tgt;
                ++notify_matches;
            }
            int32_t ctrl_model_off = 0;
            uint32_t model_cid = 0;
            if (notify_matches == 1 && find_pin_model_layout(code, ctrl_model_off, model_cid)) {
                out.refresh_call_addr = base + found_call * sizeof(uint32_t);
                out.refresh_call_orig_insn = code[found_call];
                out.notify_fn_addr = base + found_notify * sizeof(uint32_t);
                out.ctrl_model_off = ctrl_model_off;
                out.shortcut_model_cid = model_cid;
            }
        }
    }

    return out;
}

inline bool is_safe_png_basename(std::string_view name) {
    if (name.size() < 5 || name.size() > 128) return false;
    if (!name.ends_with(".png")) return false;
    for (char c : name) {
        const bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                        (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
        if (!ok) return false;
    }
    if (name.find("..") != std::string_view::npos) return false;
    return true;
}

// Encodes `<packageName>\t<shortcutId>\t<dayFile>\t<nightFile>\n` lines into a flat
// 2-byte-aligned binary table with NUL-terminated relative filenames consumed lock-free by ARM64 gates
// (directory prefix is prepended in C++ to double slot capacity and validate filenames safely):
//   Header (12 bytes):
//     +0:  u16 entry_size   (total even byte length; 0 = end of table)
//     +2:  u16 pkg_len      (1..255)
//     +4:  u16 id_u16_len   (1..512)
//     +6:  u16 id_off       (even offset to UTF-16LE shortcutId)
//     +8:  u16 day_off      (offset to NUL-terminated relative day PNG filename)
//     +10: u16 night_off    (offset to NUL-terminated relative night PNG filename, or 0 if none)
//   Body:
//     [pkg ASCII + 0..1 pad][id UTF-16LE u16s][day_file + '\0'][optional night_file + '\0'][0..1 pad]
inline EncodedTable encode_table(
    std::string_view tsv_text,
    uint8_t *dst,
    size_t cap) {
    EncodedTable result{};
    if (dst == nullptr || cap < 4) return result;
    size_t pos = 0;
    std::vector<uint16_t> id_units;

    const auto put_u16 = [&](uint16_t v) {
        dst[pos++] = static_cast<uint8_t>(v & 0xffU);
        dst[pos++] = static_cast<uint8_t>((v >> 8) & 0xffU);
    };

    const auto is_ascii = [](std::string_view s) {
        for (char c : s) {
            if (static_cast<unsigned char>(c) >= 0x80U) return false;
        }
        return true;
    };

    size_t line_start = 0;
    while (line_start < tsv_text.size()) {
        size_t line_end = tsv_text.find('\n', line_start);
        if (line_end == std::string_view::npos) line_end = tsv_text.size();
        std::string_view line = tsv_text.substr(line_start, line_end - line_start);
        line_start = line_end + 1;
        while (!line.empty() && line.back() == '\r') line.remove_suffix(1);
        if (line.empty() || line.front() == '#') continue;

        const size_t t1 = line.find('\t');
        if (t1 == std::string_view::npos) continue;
        const size_t t2 = line.find('\t', t1 + 1);
        if (t2 == std::string_view::npos) continue;
        const size_t t3 = line.find('\t', t2 + 1);

        const std::string_view pkg = line.substr(0, t1);
        const std::string_view id = line.substr(t1 + 1, t2 - (t1 + 1));
        const std::string_view day_file = (t3 == std::string_view::npos)
            ? line.substr(t2 + 1)
            : line.substr(t2 + 1, t3 - (t2 + 1));
        const std::string_view night_file = (t3 == std::string_view::npos)
            ? std::string_view{}
            : line.substr(t3 + 1);

        if (pkg.empty() || pkg.size() > 255 || !is_ascii(pkg) || id.empty()) continue;
        if (!is_safe_png_basename(day_file)) continue;
        const bool has_night = !night_file.empty() && is_safe_png_basename(night_file);

        shortcut_nomask::utf8_to_utf16le(id, id_units);
        if (id_units.empty() || id_units.size() > 512) continue;

        const size_t padded_pkg = (pkg.size() + 1U) & ~size_t{1U};
        const size_t id_off = 12U + padded_pkg;
        const size_t day_off = id_off + id_units.size() * 2U;
        const size_t night_off = has_night ? (day_off + day_file.size() + 1U) : 0U;
        const size_t raw_size = has_night
            ? (night_off + night_file.size() + 1U)
            : (day_off + day_file.size() + 1U);
        const size_t entry_size = (raw_size + 1U) & ~size_t{1U};
        if (entry_size > 65534U || pos + entry_size + 3U > cap) {
            result.truncated = true;
            ++result.skipped;
            continue;
        }

        put_u16(static_cast<uint16_t>(entry_size));
        put_u16(static_cast<uint16_t>(pkg.size()));
        put_u16(static_cast<uint16_t>(id_units.size()));
        put_u16(static_cast<uint16_t>(id_off));
        put_u16(static_cast<uint16_t>(day_off));
        put_u16(static_cast<uint16_t>(night_off));

        for (char c : pkg) dst[pos++] = static_cast<uint8_t>(c);
        if (pkg.size() & 1U) dst[pos++] = 0;
        for (uint16_t u : id_units) put_u16(u);

        for (char c : day_file) dst[pos++] = static_cast<uint8_t>(c);
        dst[pos++] = 0;

        if (has_night) {
            for (char c : night_file) dst[pos++] = static_cast<uint8_t>(c);
            dst[pos++] = 0;
            ++result.night_count;
        }
        if (raw_size & 1U) dst[pos++] = 0;
        ++result.count;
    }

    dst[pos++] = 0;
    dst[pos++] = 0;
    dst[cap - 1] = 0; // Guaranteed NUL sentinel at end of slot.
    return result;
}

} // namespace shortcut_icon
