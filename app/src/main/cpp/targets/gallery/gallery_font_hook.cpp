// SPDX-License-Identifier: AGPL-3.0-or-later
// In-memory TrueType/OpenType PUA glyph appender & AAssetManager hook for
// HyperOSSymbols*.ttf in com.miui.gallery.
#include "targets/gallery/gallery_icons_data.h"

#include <android/asset_manager.h>
#include <android/log.h>
#include <dlfcn.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <map>
#include <mutex>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

namespace hc::gallery {

namespace {

constexpr const char* kLogTag = "HyperChangerGalleryFont";

using HookFn = int (*)(void*, void*, void**);

inline uint16_t read_be16(const uint8_t* p) {
    return static_cast<uint16_t>((static_cast<uint16_t>(p[0]) << 8) | p[1]);
}

inline uint32_t read_be32(const uint8_t* p) {
    return (static_cast<uint32_t>(p[0]) << 24) |
           (static_cast<uint32_t>(p[1]) << 16) |
           (static_cast<uint32_t>(p[2]) << 8) |
           static_cast<uint32_t>(p[3]);
}

inline void write_be16(uint8_t* p, uint16_t v) {
    p[0] = static_cast<uint8_t>((v >> 8) & 0xffu);
    p[1] = static_cast<uint8_t>(v & 0xffu);
}

inline void write_be32(uint8_t* p, uint32_t v) {
    p[0] = static_cast<uint8_t>((v >> 24) & 0xffu);
    p[1] = static_cast<uint8_t>((v >> 16) & 0xffu);
    p[2] = static_cast<uint8_t>((v >> 8) & 0xffu);
    p[3] = static_cast<uint8_t>(v & 0xffu);
}

inline void append_be16(std::vector<uint8_t>& out, uint16_t v) {
    out.push_back(static_cast<uint8_t>((v >> 8) & 0xffu));
    out.push_back(static_cast<uint8_t>(v & 0xffu));
}

inline void append_be32(std::vector<uint8_t>& out, uint32_t v) {
    out.push_back(static_cast<uint8_t>((v >> 24) & 0xffu));
    out.push_back(static_cast<uint8_t>((v >> 16) & 0xffu));
    out.push_back(static_cast<uint8_t>((v >> 8) & 0xffu));
    out.push_back(static_cast<uint8_t>(v & 0xffu));
}

uint32_t ttf_table_checksum(const uint8_t* data, size_t len) {
    uint32_t sum = 0;
    size_t i = 0;
    while (i + 4 <= len) {
        sum += read_be32(data + i);
        i += 4;
    }
    if (i < len) {
        uint8_t tail[4] = {0, 0, 0, 0};
        for (size_t k = 0; i + k < len; ++k) tail[k] = data[i + k];
        sum += read_be32(tail);
    }
    return sum;
}

bool is_target_symbol_font(const char* filename) {
    if (filename == nullptr) return false;
    std::string_view sv(filename);
    if (!sv.ends_with(".ttf")) return false;
    return sv.find("HyperOSSymbols") != std::string_view::npos;
}

// Appends kGlyphsUpm1330 at U+0F8E01..U+0F8E08 to a HyperOSSymbols TTF buffer.
// Verified against HyperOSSymbols-Normal.ttf, Regular/Light/Medium/Demibold, and HyperOSSymbolsVF.ttf.
bool patch_hyper_symbols_ttf(const uint8_t* src, size_t src_len, std::vector<uint8_t>& dst) {
    if (src == nullptr || src_len < 12) return false;
    const uint32_t sfnt = read_be32(src);
    if (sfnt != 0x00010000u && sfnt != 0x74727565u) return false;

    const uint16_t num_tables = read_be16(src + 4);
    if (num_tables == 0 || 12u + static_cast<size_t>(num_tables) * 16u > src_len) return false;

    std::map<std::string, std::vector<uint8_t>> tables;
    for (uint16_t i = 0; i < num_tables; ++i) {
        const size_t rec = 12u + static_cast<size_t>(i) * 16u;
        std::string tag(reinterpret_cast<const char*>(src + rec), 4);
        const uint32_t off = read_be32(src + rec + 8);
        const uint32_t len = read_be32(src + rec + 12);
        if (static_cast<uint64_t>(off) + len > src_len) return false;
        if (tag == "DSIG") continue;  // Drop signature after modifying tables.
        tables.emplace(std::move(tag), std::vector<uint8_t>(src + off, src + off + len));
    }

    auto it_head = tables.find("head");
    auto it_hhea = tables.find("hhea");
    auto it_maxp = tables.find("maxp");
    auto it_hmtx = tables.find("hmtx");
    auto it_loca = tables.find("loca");
    auto it_glyf = tables.find("glyf");
    auto it_cmap = tables.find("cmap");
    if (it_head == tables.end() || it_hhea == tables.end() || it_maxp == tables.end() ||
        it_hmtx == tables.end() || it_loca == tables.end() || it_glyf == tables.end() ||
        it_cmap == tables.end()) {
        return false;
    }

    auto& head = it_head->second;
    auto& hhea = it_hhea->second;
    auto& maxp = it_maxp->second;
    auto& hmtx = it_hmtx->second;
    auto& loca = it_loca->second;
    auto& glyf = it_glyf->second;
    auto& cmap = it_cmap->second;

    if (head.size() < 54 || hhea.size() < 36 || maxp.size() < 6) return false;

    const uint16_t old_num_glyphs = read_be16(maxp.data() + 4);
    const uint16_t num_hmetrics = read_be16(hhea.data() + 34);
    const uint16_t old_loca_fmt = read_be16(head.data() + 50);
    constexpr size_t kAddCount = sizeof(icons::kGlyphsUpm1330) / sizeof(icons::kGlyphsUpm1330[0]);
    if (old_num_glyphs == 0 || old_num_glyphs + kAddCount > 65534u) return false;

    // 1. Parse existing loca into 32-bit offsets.
    std::vector<uint32_t> glyph_offsets(old_num_glyphs + 1, 0);
    if (old_loca_fmt == 0) {
        if (loca.size() < static_cast<size_t>(old_num_glyphs + 1) * 2u) return false;
        for (size_t i = 0; i <= old_num_glyphs; ++i) {
            glyph_offsets[i] = static_cast<uint32_t>(read_be16(loca.data() + i * 2u)) * 2u;
        }
    } else if (old_loca_fmt == 1) {
        if (loca.size() < static_cast<size_t>(old_num_glyphs + 1) * 4u) return false;
        for (size_t i = 0; i <= old_num_glyphs; ++i) {
            glyph_offsets[i] = read_be32(loca.data() + i * 4u);
        }
    } else {
        return false;
    }

    // Pad existing glyf to 4 bytes.
    while ((glyf.size() & 3u) != 0) glyf.push_back(0);
    if (glyph_offsets.back() < glyf.size()) {
        // Ensure new glyphs begin at current glyf end without overlapping.
    }

    // 2. Append our 8 simple glyphs to glyf and record offsets.
    uint16_t max_points = (maxp.size() >= 10) ? read_be16(maxp.data() + 6) : 0;
    uint16_t max_contours = (maxp.size() >= 10) ? read_be16(maxp.data() + 8) : 0;
    for (size_t i = 0; i < kAddCount; ++i) {
        const auto& g = icons::kGlyphsUpm1330[i];
        const uint32_t start_off = static_cast<uint32_t>(glyf.size());
        if (i == 0 && glyph_offsets.back() != start_off) {
            // Keep existing final glyph's exact length, insert padding before new glyphs if needed.
            if (glyph_offsets.back() < start_off) {
                glyph_offsets.back() = start_off;
            }
        }
        glyf.insert(glyf.end(), g.data, g.data + g.size);
        while ((glyf.size() & 3u) != 0) glyf.push_back(0);
        glyph_offsets.push_back(static_cast<uint32_t>(glyf.size()));
        if (g.num_points > max_points) max_points = g.num_points;
        if (g.num_contours > max_contours) max_contours = g.num_contours;
    }

    // Write new format-1 (32-bit) loca table and update head.indexToLocFormat = 1.
    loca.clear();
    loca.reserve(glyph_offsets.size() * 4u);
    for (uint32_t off : glyph_offsets) append_be32(loca, off);
    write_be16(head.data() + 50, 1u);

    // 3. Update maxp.
    const uint16_t new_num_glyphs = static_cast<uint16_t>(old_num_glyphs + kAddCount);
    write_be16(maxp.data() + 4, new_num_glyphs);
    if (maxp.size() >= 10) {
        write_be16(maxp.data() + 6, max_points);
        write_be16(maxp.data() + 8, max_contours);
    }

    // 4. Update hmtx (append lsb entries if monospace tail, or full (adv, lsb) pairs if numHMetrics == old_num_glyphs).
    if (num_hmetrics < old_num_glyphs) {
        const size_t expected_hmtx =
            static_cast<size_t>(num_hmetrics) * 4u +
            static_cast<size_t>(old_num_glyphs - num_hmetrics) * 2u;
        if (hmtx.size() < expected_hmtx) return false;
        hmtx.resize(expected_hmtx);
        for (size_t i = 0; i < kAddCount; ++i) {
            append_be16(hmtx, static_cast<uint16_t>(icons::kGlyphsUpm1330[i].lsb));
        }
    } else {
        const size_t expected_hmtx = static_cast<size_t>(old_num_glyphs) * 4u;
        if (hmtx.size() < expected_hmtx) return false;
        hmtx.resize(expected_hmtx);
        for (size_t i = 0; i < kAddCount; ++i) {
            append_be16(hmtx, icons::kGlyphsUpm1330[i].advance_width);
            append_be16(hmtx, static_cast<uint16_t>(icons::kGlyphsUpm1330[i].lsb));
        }
        write_be16(hhea.data() + 34, new_num_glyphs);
    }

    // 5. Update post format 2.0 if present (append kAddCount zero glyphNameIndex entries).
    auto it_post = tables.find("post");
    if (it_post != tables.end()) {
        auto& post = it_post->second;
        if (post.size() >= 34 && read_be32(post.data()) == 0x00020000u) {
            const uint16_t post_ng = read_be16(post.data() + 32);
            const size_t idx_end = 34u + static_cast<size_t>(post_ng) * 2u;
            if (post_ng == old_num_glyphs && idx_end <= post.size()) {
                write_be16(post.data() + 32, new_num_glyphs);
                post.insert(post.begin() + static_cast<ptrdiff_t>(idx_end), kAddCount * 2u, 0u);
            }
        }
    }

    // 6. Update gvar (variable font glyph variations) if present so FreeType/Skia accept new glyphCount.
    auto it_gvar = tables.find("gvar");
    if (it_gvar != tables.end()) {
        auto& gvar = it_gvar->second;
        if (gvar.size() >= 20) {
            const uint16_t gvar_ng = read_be16(gvar.data() + 12);
            const uint16_t gvar_flags = read_be16(gvar.data() + 14);
            const uint32_t data_array_off = read_be32(gvar.data() + 16);
            const size_t entry_sz = (gvar_flags & 1u) ? 4u : 2u;
            const size_t offsets_end = 20u + static_cast<size_t>(gvar_ng + 1u) * entry_sz;
            if (gvar_ng == old_num_glyphs && offsets_end <= gvar.size() && data_array_off >= offsets_end) {
                const uint32_t last_off_val = (entry_sz == 4u)
                    ? read_be32(gvar.data() + offsets_end - 4u)
                    : static_cast<uint32_t>(read_be16(gvar.data() + offsets_end - 2u));
                std::vector<uint8_t> extra;
                extra.reserve(kAddCount * entry_sz);
                for (size_t i = 0; i < kAddCount; ++i) {
                    if (entry_sz == 4u) append_be32(extra, last_off_val);
                    else append_be16(extra, static_cast<uint16_t>(last_off_val));
                }
                const uint32_t delta = static_cast<uint32_t>(extra.size());
                // Also adjust sharedTuplesOffset if it lies after the offsets array.
                const uint32_t shared_tuples_off = read_be32(gvar.data() + 8);
                if (shared_tuples_off >= offsets_end) {
                    write_be32(gvar.data() + 8, shared_tuples_off + delta);
                }
                write_be16(gvar.data() + 12, new_num_glyphs);
                write_be32(gvar.data() + 16, data_array_off + delta);
                gvar.insert(gvar.begin() + static_cast<ptrdiff_t>(offsets_end), extra.begin(), extra.end());
            }
        }
    }

    // 7. Update cmap Format 12 subtable: append sequential group [0x0F8E01..0x0F8E08 -> old_num_glyphs].
    if (cmap.size() < 4) return false;
    const uint16_t num_cmap_records = read_be16(cmap.data() + 2);
    if (4u + static_cast<size_t>(num_cmap_records) * 8u > cmap.size()) return false;

    // Locate unique Format 12 subtable offset(s).
    std::vector<uint32_t> fmt12_offsets;
    for (uint16_t i = 0; i < num_cmap_records; ++i) {
        const uint32_t sub_off = read_be32(cmap.data() + 4u + i * 8u + 4u);
        if (sub_off + 16u <= cmap.size() && read_be16(cmap.data() + sub_off) == 12u) {
            if (std::find(fmt12_offsets.begin(), fmt12_offsets.end(), sub_off) == fmt12_offsets.end()) {
                fmt12_offsets.push_back(sub_off);
            }
        }
    }
    if (fmt12_offsets.empty()) return false;

    // Build a fresh Format 12 subtable at the end of cmap and point all Format 12 records to it
    // (avoids shifting any other cmap subtable offsets!).
    const uint32_t orig_f12 = fmt12_offsets[0];
    const uint32_t orig_len = read_be32(cmap.data() + orig_f12 + 4u);
    const uint32_t orig_groups = read_be32(cmap.data() + orig_f12 + 12u);
    if (orig_f12 + orig_len > cmap.size() || orig_len < 16u + orig_groups * 12u) return false;

    struct CmapGroup {
        uint32_t start;
        uint32_t end;
        uint32_t gid;
    };
    std::vector<CmapGroup> groups;
    groups.reserve(orig_groups + 1u);
    for (uint32_t g = 0; g < orig_groups; ++g) {
        const size_t base = orig_f12 + 16u + g * 12u;
        groups.push_back({
            read_be32(cmap.data() + base),
            read_be32(cmap.data() + base + 4u),
            read_be32(cmap.data() + base + 8u),
        });
    }
    groups.push_back({
        icons::kGlyphsUpm1330[0].codepoint,
        icons::kGlyphsUpm1330[kAddCount - 1].codepoint,
        old_num_glyphs,
    });
    std::sort(groups.begin(), groups.end(),
              [](const CmapGroup& a, const CmapGroup& b) { return a.start < b.start; });

    while ((cmap.size() & 3u) != 0) cmap.push_back(0);
    const uint32_t new_f12_off = static_cast<uint32_t>(cmap.size());
    const uint32_t new_f12_len = 16u + static_cast<uint32_t>(groups.size()) * 12u;
    append_be16(cmap, 12u);  // format
    append_be16(cmap, 0u);   // reserved
    append_be32(cmap, new_f12_len);
    append_be32(cmap, read_be32(cmap.data() + orig_f12 + 8u));  // language
    append_be32(cmap, static_cast<uint32_t>(groups.size()));
    for (const auto& g : groups) {
        append_be32(cmap, g.start);
        append_be32(cmap, g.end);
        append_be32(cmap, g.gid);
    }
    for (uint16_t i = 0; i < num_cmap_records; ++i) {
        const size_t rec = 4u + static_cast<size_t>(i) * 8u;
        const uint32_t sub_off = read_be32(cmap.data() + rec + 4u);
        if (sub_off == orig_f12) {
            write_be32(cmap.data() + rec + 4u, new_f12_off);
        }
    }

    // 8. Reassemble SFNT container with sorted table directory and valid checksums.
    write_be32(head.data() + 8, 0u);  // Zero checkSumAdjustment before computing checksums.

    const uint16_t out_nt = static_cast<uint16_t>(tables.size());
    uint16_t search_range = 16u;
    uint16_t entry_selector = 0u;
    while (search_range * 2u <= out_nt * 16u) {
        search_range *= 2u;
        entry_selector++;
    }
    const uint16_t range_shift = static_cast<uint16_t>(out_nt * 16u - search_range);

    dst.clear();
    const size_t dir_size = 12u + static_cast<size_t>(out_nt) * 16u;
    size_t total_est = dir_size;
    for (const auto& kv : tables) total_est += (kv.second.size() + 3u) & ~size_t(3u);
    dst.reserve(total_est);

    append_be32(dst, sfnt);
    append_be16(dst, out_nt);
    append_be16(dst, search_range);
    append_be16(dst, entry_selector);
    append_be16(dst, range_shift);
    dst.resize(dir_size, 0u);

    size_t head_offset_in_file = 0;
    size_t idx = 0;
    for (const auto& kv : tables) {
        while ((dst.size() & 3u) != 0) dst.push_back(0u);
        const uint32_t off = static_cast<uint32_t>(dst.size());
        const uint32_t len = static_cast<uint32_t>(kv.second.size());
        const uint32_t csum = ttf_table_checksum(kv.second.data(), kv.second.size());
        if (kv.first == "head") head_offset_in_file = off;

        const size_t rec = 12u + idx * 16u;
        std::memcpy(dst.data() + rec, kv.first.data(), 4u);
        write_be32(dst.data() + rec + 4u, csum);
        write_be32(dst.data() + rec + 8u, off);
        write_be32(dst.data() + rec + 12u, len);

        dst.insert(dst.end(), kv.second.begin(), kv.second.end());
        while ((dst.size() & 3u) != 0) dst.push_back(0u);
        ++idx;
    }

    if (head_offset_in_file != 0 && head_offset_in_file + 12u <= dst.size()) {
        const uint32_t font_csum = ttf_table_checksum(dst.data(), dst.size());
        write_be32(dst.data() + head_offset_in_file + 8u, 0xB1B0AFBAu - font_csum);
    }
    return true;
}

struct VirtualAsset {
    std::vector<uint8_t> data;
    size_t pos = 0;
};

std::mutex g_asset_mutex;
std::unordered_map<const AAsset*, VirtualAsset*> g_virtual_assets;

AAsset* (*orig_open)(AAssetManager*, const char*, int) = nullptr;
const void* (*orig_getBuffer)(AAsset*) = nullptr;
off_t (*orig_getLength)(AAsset*) = nullptr;
off64_t (*orig_getLength64)(AAsset*) = nullptr;
int (*orig_read)(AAsset*, void*, size_t) = nullptr;
off_t (*orig_seek)(AAsset*, off_t, int) = nullptr;
off64_t (*orig_seek64)(AAsset*, off64_t, int) = nullptr;
off_t (*orig_getRemainingLength)(AAsset*) = nullptr;
off64_t (*orig_getRemainingLength64)(AAsset*) = nullptr;
int (*orig_isAllocated)(AAsset*) = nullptr;
void (*orig_close)(AAsset*) = nullptr;

VirtualAsset* lookup_virtual(const AAsset* asset) {
    if (asset == nullptr) return nullptr;
    std::lock_guard<std::mutex> lock(g_asset_mutex);
    auto it = g_virtual_assets.find(asset);
    return (it != g_virtual_assets.end()) ? it->second : nullptr;
}

AAsset* hooked_open(AAssetManager* mgr, const char* filename, int mode) {
    AAsset* raw = orig_open ? orig_open(mgr, filename, mode) : nullptr;
    if (raw == nullptr || !is_target_symbol_font(filename)) return raw;

    const off64_t raw_len = orig_getLength64 ? orig_getLength64(raw)
                                             : (orig_getLength ? static_cast<off64_t>(orig_getLength(raw)) : 0);
    const void* raw_buf = orig_getBuffer ? orig_getBuffer(raw) : nullptr;
    if (raw_buf == nullptr || raw_len <= 12 || raw_len > 16 * 1024 * 1024) {
        return raw;
    }

    auto* va = new VirtualAsset();
    if (!patch_hyper_symbols_ttf(static_cast<const uint8_t*>(raw_buf),
                                 static_cast<size_t>(raw_len), va->data)) {
        delete va;
        __android_log_print(ANDROID_LOG_WARN, kLogTag,
                            "Skipped patching font %s (len=%lld)", filename, static_cast<long long>(raw_len));
        return raw;
    }

    if (orig_close) orig_close(raw);
    auto* fake_handle = reinterpret_cast<AAsset*>(va);
    {
        std::lock_guard<std::mutex> lock(g_asset_mutex);
        g_virtual_assets.emplace(fake_handle, va);
    }
    __android_log_print(ANDROID_LOG_INFO, kLogTag,
                        "Injected 8 custom vector glyphs into %s (%lld -> %zu bytes)",
                        filename, static_cast<long long>(raw_len), va->data.size());
    return fake_handle;
}

const void* hooked_getBuffer(AAsset* asset) {
    if (auto* va = lookup_virtual(asset)) return va->data.data();
    return orig_getBuffer ? orig_getBuffer(asset) : nullptr;
}

off_t hooked_getLength(AAsset* asset) {
    if (auto* va = lookup_virtual(asset)) return static_cast<off_t>(va->data.size());
    return orig_getLength ? orig_getLength(asset) : 0;
}

off64_t hooked_getLength64(AAsset* asset) {
    if (auto* va = lookup_virtual(asset)) return static_cast<off64_t>(va->data.size());
    return orig_getLength64 ? orig_getLength64(asset) : 0;
}

int hooked_read(AAsset* asset, void* buf, size_t count) {
    if (auto* va = lookup_virtual(asset)) {
        if (va->pos >= va->data.size()) return 0;
        const size_t avail = va->data.size() - va->pos;
        const size_t to_copy = std::min(count, avail);
        std::memcpy(buf, va->data.data() + va->pos, to_copy);
        va->pos += to_copy;
        return static_cast<int>(to_copy);
    }
    return orig_read ? orig_read(asset, buf, count) : -1;
}

off64_t virtual_seek_impl(VirtualAsset* va, off64_t offset, int whence) {
    int64_t target = 0;
    const int64_t sz = static_cast<int64_t>(va->data.size());
    if (whence == SEEK_SET) target = offset;
    else if (whence == SEEK_CUR) target = static_cast<int64_t>(va->pos) + offset;
    else if (whence == SEEK_END) target = sz + offset;
    else return -1;
    if (target < 0) target = 0;
    if (target > sz) target = sz;
    va->pos = static_cast<size_t>(target);
    return static_cast<off64_t>(va->pos);
}

off_t hooked_seek(AAsset* asset, off_t offset, int whence) {
    if (auto* va = lookup_virtual(asset)) {
        return static_cast<off_t>(virtual_seek_impl(va, static_cast<off64_t>(offset), whence));
    }
    return orig_seek ? orig_seek(asset, offset, whence) : -1;
}

off64_t hooked_seek64(AAsset* asset, off64_t offset, int whence) {
    if (auto* va = lookup_virtual(asset)) {
        return virtual_seek_impl(va, offset, whence);
    }
    return orig_seek64 ? orig_seek64(asset, offset, whence) : -1;
}

off_t hooked_getRemainingLength(AAsset* asset) {
    if (auto* va = lookup_virtual(asset)) {
        return static_cast<off_t>(va->data.size() - va->pos);
    }
    return orig_getRemainingLength ? orig_getRemainingLength(asset) : 0;
}

off64_t hooked_getRemainingLength64(AAsset* asset) {
    if (auto* va = lookup_virtual(asset)) {
        return static_cast<off64_t>(va->data.size() - va->pos);
    }
    return orig_getRemainingLength64 ? orig_getRemainingLength64(asset) : 0;
}

int hooked_isAllocated(AAsset* asset) {
    if (lookup_virtual(asset) != nullptr) {
        return 1;
    }
    return orig_isAllocated ? orig_isAllocated(asset) : 0;
}

void hooked_close(AAsset* asset) {
    VirtualAsset* owned = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_asset_mutex);
        auto it = g_virtual_assets.find(asset);
        if (it != g_virtual_assets.end()) {
            owned = it->second;
            g_virtual_assets.erase(it);
        }
    }
    if (owned != nullptr) {
        delete owned;
        return;
    }
    if (orig_close) orig_close(asset);
}

std::atomic<bool> g_font_hook_installed{false};

}  // namespace

void install_gallery_font_hooks(HookFn hook_func) {
    if (hook_func == nullptr) return;
    if (g_font_hook_installed.exchange(true)) return;

    void* libandroid = dlopen("libandroid.so", RTLD_NOW | RTLD_NOLOAD);
    if (libandroid == nullptr) libandroid = dlopen("libandroid.so", RTLD_NOW);
    if (libandroid == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "dlopen(libandroid.so) failed");
        g_font_hook_installed.store(false);
        return;
    }

    auto hook_sym = [&](const char* name, void* repl, void** orig) {
        void* sym = dlsym(libandroid, name);
        if (sym != nullptr) {
            hook_func(sym, repl, orig);
        }
    };

    hook_sym("AAssetManager_open", reinterpret_cast<void*>(hooked_open), reinterpret_cast<void**>(&orig_open));
    hook_sym("AAsset_getBuffer", reinterpret_cast<void*>(hooked_getBuffer), reinterpret_cast<void**>(&orig_getBuffer));
    hook_sym("AAsset_getLength", reinterpret_cast<void*>(hooked_getLength), reinterpret_cast<void**>(&orig_getLength));
    hook_sym("AAsset_getLength64", reinterpret_cast<void*>(hooked_getLength64), reinterpret_cast<void**>(&orig_getLength64));
    hook_sym("AAsset_read", reinterpret_cast<void*>(hooked_read), reinterpret_cast<void**>(&orig_read));
    hook_sym("AAsset_seek", reinterpret_cast<void*>(hooked_seek), reinterpret_cast<void**>(&orig_seek));
    hook_sym("AAsset_seek64", reinterpret_cast<void*>(hooked_seek64), reinterpret_cast<void**>(&orig_seek64));
    hook_sym("AAsset_getRemainingLength", reinterpret_cast<void*>(hooked_getRemainingLength), reinterpret_cast<void**>(&orig_getRemainingLength));
    hook_sym("AAsset_getRemainingLength64", reinterpret_cast<void*>(hooked_getRemainingLength64), reinterpret_cast<void**>(&orig_getRemainingLength64));
    hook_sym("AAsset_isAllocated", reinterpret_cast<void*>(hooked_isAllocated), reinterpret_cast<void**>(&orig_isAllocated));
    hook_sym("AAsset_close", reinterpret_cast<void*>(hooked_close), reinterpret_cast<void**>(&orig_close));

    __android_log_print(ANDROID_LOG_INFO, kLogTag, "AAssetManager vector font hooks armed");
}

}  // namespace hc::gallery
