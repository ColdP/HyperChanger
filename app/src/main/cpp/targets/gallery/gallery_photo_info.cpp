// SPDX-License-Identifier: AGPL-3.0-or-later
#include "targets/gallery/gallery_photo_info.h"
#include "targets/gallery/gallery_config.h"

#include <android/log.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <string_view>

extern "C" {
extern hc::gallery::GalleryConfig g_gallery_config;
}

hc::gallery::GalleryPhotoInfoSnapshot g_gallery_photo_info{};

namespace hc::gallery {
namespace {

constexpr const char* kLogTag = "HyperChangerGalleryInfo";

void write_utf8_to_line(Utf16Line& dst, std::string_view utf8) {
    uint32_t out_len = 0;
    size_t i = 0;
    while (i < utf8.size() && out_len < kInfoLineMaxChars) {
        const uint8_t c = static_cast<uint8_t>(utf8[i]);
        uint32_t cp = 0;
        if (c < 0x80u) {
            cp = c;
            i += 1;
        } else if ((c & 0xe0u) == 0xc0u && i + 1 < utf8.size()) {
            cp = ((c & 0x1fu) << 6) | (static_cast<uint8_t>(utf8[i + 1]) & 0x3fu);
            i += 2;
        } else if ((c & 0xf0u) == 0xe0u && i + 2 < utf8.size()) {
            cp = ((c & 0x0fu) << 12) |
                 ((static_cast<uint8_t>(utf8[i + 1]) & 0x3fu) << 6) |
                 (static_cast<uint8_t>(utf8[i + 2]) & 0x3fu);
            i += 3;
        } else if ((c & 0xf8u) == 0xf0u && i + 3 < utf8.size()) {
            cp = ((c & 0x07u) << 18) |
                 ((static_cast<uint8_t>(utf8[i + 1]) & 0x3fu) << 12) |
                 ((static_cast<uint8_t>(utf8[i + 2]) & 0x3fu) << 6) |
                 (static_cast<uint8_t>(utf8[i + 3]) & 0x3fu);
            i += 4;
        } else {
            i += 1;
            continue;
        }
        if (cp <= 0xFFFFu) {
            dst.chars[out_len++] = static_cast<uint16_t>(cp);
        } else if (out_len + 1 < kInfoLineMaxChars) {
            cp -= 0x10000u;
            dst.chars[out_len++] = static_cast<uint16_t>(0xD800u | (cp >> 10));
            dst.chars[out_len++] = static_cast<uint16_t>(0xDC00u | (cp & 0x3FFu));
        }
    }
    dst.length = out_len;
    dst.reserved = 0;
}

void append_utf8_cp(std::string& out, uint32_t cp) {
    if (cp < 0x80u) {
        out.push_back(static_cast<char>(cp));
    } else if (cp < 0x800u) {
        out.push_back(static_cast<char>(0xC0u | (cp >> 6)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else if (cp < 0x10000u) {
        out.push_back(static_cast<char>(0xE0u | (cp >> 12)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else {
        out.push_back(static_cast<char>(0xF0u | (cp >> 18)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    }
}

bool read_dart_string_utf8(uint64_t tagged, std::string& out) {
    out.clear();
    if ((tagged & 1u) == 0 || tagged < 0x10000u) return false;
    const auto* obj = reinterpret_cast<const uint8_t*>(tagged - 1u);
    uint64_t hdr = 0;
    std::memcpy(&hdr, obj, sizeof(hdr));
    const uint32_t cid = static_cast<uint32_t>((hdr >> 12) & 0xFFFFFu);
    if (cid != 94u && cid != 95u) return false;  // _OneByteString=94, _TwoByteString=95

    uint32_t len_smi = 0;
    std::memcpy(&len_smi, obj + 8, sizeof(len_smi));
    const uint32_t len = len_smi >> 1;
    if (len == 0 || len > 65536u) return false;

    if (cid == 94u) {
        const auto* chars = obj + 16;
        out.reserve(len);
        for (uint32_t i = 0; i < len; ++i) {
            append_utf8_cp(out, chars[i]);
        }
        return true;
    }

    const auto* u16 = reinterpret_cast<const uint16_t*>(obj + 16);
    out.reserve(len * 2u);
    for (uint32_t i = 0; i < len; ++i) {
        uint32_t cp = u16[i];
        if (cp >= 0xD800u && cp <= 0xDBFFu && i + 1 < len) {
            const uint32_t lo = u16[i + 1];
            if (lo >= 0xDC00u && lo <= 0xDFFFu) {
                cp = 0x10000u + (((cp - 0xD800u) << 10) | (lo - 0xDC00u));
                ++i;
            }
        }
        append_utf8_cp(out, cp);
    }
    return true;
}

uint32_t hex4(std::string_view s) {
    uint32_t v = 0;
    for (size_t i = 0; i < 4 && i < s.size(); ++i) {
        char c = s[i];
        v <<= 4;
        if (c >= '0' && c <= '9') v |= static_cast<uint32_t>(c - '0');
        else if (c >= 'a' && c <= 'f') v |= static_cast<uint32_t>(c - 'a' + 10);
        else if (c >= 'A' && c <= 'F') v |= static_cast<uint32_t>(c - 'A' + 10);
    }
    return v;
}

bool find_json_value_start(std::string_view json, std::string_view key, size_t& pos_out) {
    std::string needle;
    needle.reserve(key.size() + 3);
    needle.push_back('"');
    needle.append(key);
    needle.push_back('"');
    size_t search = 0;
    while (search < json.size()) {
        size_t p = json.find(needle, search);
        if (p == std::string_view::npos) return false;
        size_t cur = p + needle.size();
        while (cur < json.size() && (json[cur] == ' ' || json[cur] == '\t' || json[cur] == '\r' || json[cur] == '\n')) {
            ++cur;
        }
        if (cur < json.size() && json[cur] == ':') {
            ++cur;
            while (cur < json.size() && (json[cur] == ' ' || json[cur] == '\t' || json[cur] == '\r' || json[cur] == '\n')) {
                ++cur;
            }
            pos_out = cur;
            return true;
        }
        search = p + 1;
    }
    return false;
}

std::string json_get_string(std::string_view json, std::string_view key) {
    size_t pos = 0;
    if (!find_json_value_start(json, key, pos) || pos >= json.size() || json[pos] != '"') {
        return {};
    }
    ++pos;
    std::string out;
    while (pos < json.size()) {
        char c = json[pos++];
        if (c == '"') break;
        if (c == '\\' && pos < json.size()) {
            char e = json[pos++];
            switch (e) {
                case '"': out.push_back('"'); break;
                case '\\': out.push_back('\\'); break;
                case '/': out.push_back('/'); break;
                case 'n': out.push_back(' '); break;
                case 'r': break;
                case 't': out.push_back(' '); break;
                case 'u':
                    if (pos + 4 <= json.size()) {
                        uint32_t cp = hex4(json.substr(pos, 4));
                        pos += 4;
                        append_utf8_cp(out, cp);
                    }
                    break;
                default: out.push_back(e); break;
            }
        } else {
            out.push_back(c);
        }
    }
    return out;
}

double json_get_double(std::string_view json, std::string_view key, double fallback = 0.0) {
    size_t pos = 0;
    if (!find_json_value_start(json, key, pos) || pos >= json.size()) return fallback;
    if (json[pos] == '"' || json[pos] == 'n') return fallback;
    char buf[64]{};
    size_t n = 0;
    while (pos + n < json.size() && n + 1 < sizeof(buf)) {
        char c = json[pos + n];
        if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
            buf[n++] = c;
        } else {
            break;
        }
    }
    if (n == 0) return fallback;
    return std::strtod(buf, nullptr);
}

int64_t json_get_int64(std::string_view json, std::string_view key, int64_t fallback = 0) {
    size_t pos = 0;
    if (!find_json_value_start(json, key, pos) || pos >= json.size()) return fallback;
    if (json[pos] == '"' || json[pos] == 'n') return fallback;
    char buf[64]{};
    size_t n = 0;
    while (pos + n < json.size() && n + 1 < sizeof(buf)) {
        char c = json[pos + n];
        if ((c >= '0' && c <= '9') || c == '-') {
            buf[n++] = c;
        } else {
            break;
        }
    }
    if (n == 0) return fallback;
    return std::strtoll(buf, nullptr, 10);
}

bool json_get_bool(std::string_view json, std::string_view key, bool fallback = false) {
    size_t pos = 0;
    if (!find_json_value_start(json, key, pos) || pos >= json.size()) return fallback;
    if (json.substr(pos).starts_with("true")) return true;
    if (json.substr(pos).starts_with("false")) return false;
    return fallback;
}

std::string trim_str(std::string_view s) {
    size_t a = 0;
    while (a < s.size() && (s[a] == ' ' || s[a] == '\t' || s[a] == '\r' || s[a] == '\n')) ++a;
    size_t b = s.size();
    while (b > a && (s[b - 1] == ' ' || s[b - 1] == '\t' || s[b - 1] == '\r' || s[b - 1] == '\n')) --b;
    return std::string(s.substr(a, b - a));
}

void append_sep(std::string& dst, std::string_view part, std::string_view sep = " · ") {
    if (part.empty()) return;
    if (!dst.empty()) dst.append(sep);
    dst.append(part);
}

void populate_snapshot_from_json(std::string_view json) {
    const uint64_t flags = g_gallery_config.flags;
    const int64_t pid = json_get_int64(json, "id", 0);

    // Toggle closed if the user tapped (i) again for the same photo.
    if (g_gallery_photo_info.visible != 0u && g_gallery_photo_info.photo_id == pid && pid != 0) {
        g_gallery_photo_info.visible = 0u;
        return;
    }

    g_gallery_photo_info.photo_id = pid;
    g_gallery_photo_info.visible = 1u;
    g_gallery_photo_info.has_badges = 0u;

    // 1. Date & time line
    const std::string date_text = trim_str(json_get_string(json, "dateText"));
    const std::string time_text = trim_str(json_get_string(json, "timeText"));
    std::string date_line = date_text;
    append_sep(date_line, time_text);
    if (date_line.empty()) date_line = "照片信息";
    write_utf8_to_line(g_gallery_photo_info.date_line, date_line);

    // 2. Filename + optional cloud sync indicator
    const std::string file_name = trim_str(json_get_string(json, "fileName"));
    const bool is_backup = json_get_bool(json, "isAutoBackup", false);
    const int64_t sync_status = json_get_int64(json, "syncStatus", 0);
    std::string fname_line;
    if ((flags & kFlagInfoSheetShowSyncBadge) != 0 && (is_backup || sync_status > 0)) {
        fname_line = "☁ ";
    }
    fname_line.append(file_name.empty() ? trim_str(json_get_string(json, "title")) : file_name);
    write_utf8_to_line(g_gallery_photo_info.filename_line, fname_line);

    // 3. Adjust label (right side of header)
    if ((flags & kFlagInfoSheetShowAdjust) != 0) {
        write_utf8_to_line(g_gallery_photo_info.adjust_label, "调整");
    } else {
        g_gallery_photo_info.adjust_label.length = 0;
    }

    // 4. Device / Camera model
    std::string device = trim_str(json_get_string(json, "phoneModel"));
    const std::string leica = trim_str(json_get_string(json, "leiCaStyle"));
    if (device.empty() && !leica.empty()) device = leica;
    write_utf8_to_line(g_gallery_photo_info.device_line, device);

    // 5. Format badges (HEIF / JPEG / RAW / HDR / Dolby / 4K / 8K / Leica)
    std::string badges;
    if ((flags & kFlagInfoSheetShowBadges) != 0) {
        const std::string mime = json_get_string(json, "mimeType");
        const std::string effect = trim_str(json_get_string(json, "effectType"));
        const std::string vres = trim_str(json_get_string(json, "videoResolution"));
        const bool dolby = json_get_bool(json, "isDolbyVisionMedia", false);
        if (mime.find("heif") != std::string::npos || mime.find("heic") != std::string::npos) {
            append_sep(badges, "HEIF", "  ");
        } else if (mime.find("dng") != std::string::npos || mime.find("raw") != std::string::npos) {
            append_sep(badges, "RAW", "  ");
        } else if (mime.find("png") != std::string::npos) {
            append_sep(badges, "PNG", "  ");
        } else if (mime.find("webp") != std::string::npos) {
            append_sep(badges, "WEBP", "  ");
        } else if (mime.find("jpeg") != std::string::npos || mime.find("jpg") != std::string::npos) {
            append_sep(badges, "JPEG", "  ");
        } else if (mime.find("video/") != std::string::npos) {
            append_sep(badges, "VIDEO", "  ");
        }
        if (dolby) append_sep(badges, "DOLBY", "  ");
        if (!effect.empty() && effect != "0" && effect != "none") {
            append_sep(badges, effect, "  ");
        }
        if (!vres.empty()) append_sep(badges, vres, "  ");
        if (!leica.empty()) append_sep(badges, "LEICA", "  ");
    }
    write_utf8_to_line(g_gallery_photo_info.badge_line, badges);
    g_gallery_photo_info.has_badges = badges.empty() ? 0u : 1u;

    // 6. Lens & EXIF lines
    if ((flags & kFlagInfoSheetShowExif) != 0) {
        const std::string fl35 = trim_str(json_get_string(json, "focalLengthIn35MmFilm"));
        const std::string fl = trim_str(json_get_string(json, "focalLength"));
        const std::string aperture = trim_str(json_get_string(json, "aperture"));
        const std::string taken = trim_str(json_get_string(json, "takenParam"));

        std::string lens_line;
        if (!fl35.empty() && fl35 != "0") {
            lens_line = fl35;
            if (lens_line.find("mm") == std::string::npos) lens_line.append(" mm");
        } else if (!fl.empty() && fl != "0") {
            lens_line = fl;
            if (lens_line.find("mm") == std::string::npos) lens_line.append(" mm");
        }
        if (!aperture.empty() && aperture != "0") {
            std::string ap = aperture;
            if (ap.find("f") == std::string::npos && ap.find("F") == std::string::npos &&
                ap.find("\xC6\x92") == std::string::npos) {
                ap = "ƒ/" + ap;
            }
            append_sep(lens_line, ap, "  ");
        }
        if (lens_line.empty() && !taken.empty()) {
            lens_line = taken;
        }
        write_utf8_to_line(g_gallery_photo_info.lens_line, lens_line);

        // Resolution, megapixels & file size
        const double w = json_get_double(json, "width", 0.0);
        const double h = json_get_double(json, "height", 0.0);
        const std::string fsize = trim_str(json_get_string(json, "fileSizeText"));
        const std::string duration = trim_str(json_get_string(json, "duration"));
        std::string res_line;
        if (w > 1.0 && h > 1.0) {
            const double mp = (w * h) / 1000000.0;
            char buf[96]{};
            if (mp >= 0.5) {
                std::snprintf(buf, sizeof(buf), "%.0f MP · %.0f × %.0f", std::round(mp), w, h);
            } else {
                std::snprintf(buf, sizeof(buf), "%.0f × %.0f", w, h);
            }
            res_line = buf;
        }
        append_sep(res_line, fsize);
        if (!duration.empty() && duration != "0" && duration != "00:00") {
            append_sep(res_line, duration);
        }
        write_utf8_to_line(g_gallery_photo_info.resolution_line, res_line);

        // ISO & shutter speed
        const std::string iso = trim_str(json_get_string(json, "iso"));
        const std::string exp = trim_str(json_get_string(json, "exposureTime"));
        std::string exif_line;
        if (!iso.empty() && iso != "0") {
            if (iso.find("ISO") == std::string::npos) exif_line = "ISO " + iso;
            else exif_line = iso;
        }
        if (!exp.empty() && exp != "0") {
            std::string sh = exp;
            if (sh.back() != 's' && sh.back() != 'S') sh.append(" s");
            append_sep(exif_line, sh);
        }
        write_utf8_to_line(g_gallery_photo_info.exif_line, exif_line);
    } else {
        g_gallery_photo_info.lens_line.length = 0;
        g_gallery_photo_info.resolution_line.length = 0;
        g_gallery_photo_info.exif_line.length = 0;
    }

    // 7. Location line
    if ((flags & kFlagInfoSheetShowLocation) != 0) {
        const std::string loc = trim_str(json_get_string(json, "cacheLocation"));
        const std::string lat = trim_str(json_get_string(json, "latitude"));
        const std::string lng = trim_str(json_get_string(json, "longitude"));
        std::string loc_line;
        if (!loc.empty()) {
            loc_line = "📍 " + loc;
        } else if (!lat.empty() && !lng.empty() && lat != "0" && lng != "0") {
            loc_line = "📍 " + lat + ", " + lng;
        }
        write_utf8_to_line(g_gallery_photo_info.location_line, loc_line);
    } else {
        g_gallery_photo_info.location_line.length = 0;
    }

    // 8. File path line
    if ((flags & kFlagInfoSheetShowFilePath) != 0) {
        std::string path = trim_str(json_get_string(json, "displayFilePath"));
        if (path.empty()) path = trim_str(json_get_string(json, "path"));
        write_utf8_to_line(g_gallery_photo_info.path_line, path);
    } else {
        g_gallery_photo_info.path_line.length = 0;
    }
}

}  // namespace
}  // namespace hc::gallery

extern "C" uint64_t gallery_on_detail_jump_dart_str(uint64_t tagged_dart_str) {
    if ((g_gallery_config.flags & hc::gallery::kFlagEnabled) == 0 ||
        (g_gallery_config.flags & hc::gallery::kFlagInfoSheetEnabled) == 0) {
        return 0u;
    }
    std::string json;
    if (!hc::gallery::read_dart_string_utf8(tagged_dart_str, json) || json.empty()) {
        __android_log_print(ANDROID_LOG_WARN, hc::gallery::kLogTag,
                            "detail_jump: could not decode Dart JSON string, falling back");
        return 0u;
    }
    hc::gallery::populate_snapshot_from_json(json);
    return 1u;
}

extern "C" void gallery_photo_info_sync_photo_id(int64_t current_photo_id) {
    if (g_gallery_photo_info.visible != 0u &&
        g_gallery_photo_info.photo_id != 0 &&
        current_photo_id != 0 &&
        g_gallery_photo_info.photo_id != current_photo_id) {
        g_gallery_photo_info.visible = 0u;
    }
}
