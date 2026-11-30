// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m

#include <jni.h>
#include <hb-ot.h>
#include <hb-subset.h>

#include <memory>

namespace {
using Blob = std::unique_ptr<hb_blob_t, decltype(&hb_blob_destroy)>;
using Face = std::unique_ptr<hb_face_t, decltype(&hb_face_destroy)>;
using Font = std::unique_ptr<hb_font_t, decltype(&hb_font_destroy)>;
using Set = std::unique_ptr<hb_set_t, decltype(&hb_set_destroy)>;
using Input = std::unique_ptr<hb_subset_input_t, decltype(&hb_subset_input_destroy)>;

constexpr hb_codepoint_t kFirstClockCharacter = 0x30;
constexpr hb_codepoint_t kLastClockCharacter = 0x3A;
constexpr unsigned kMaxFontBytes = 32 * 1024 * 1024;

bool hasClockCharacters(hb_face_t* face) {
    Font font(hb_font_create(face), hb_font_destroy);
    for (hb_codepoint_t cp = kFirstClockCharacter; cp <= kLastClockCharacter; ++cp) {
        hb_codepoint_t glyph;
        if (!hb_font_get_nominal_glyph(font.get(), cp, &glyph) || glyph == 0) return false;
    }
    return true;
}

bool preservesAxes(hb_face_t* source, hb_face_t* subset) {
    const unsigned count = hb_ot_var_get_axis_count(source);
    if (count != hb_ot_var_get_axis_count(subset)) return false;
    for (unsigned i = 0; i < count; ++i) {
        hb_ot_var_axis_info_t a{}, b{};
        unsigned aCount = 1, bCount = 1;
        hb_ot_var_get_axis_infos(source, i, &aCount, &a);
        hb_ot_var_get_axis_infos(subset, i, &bCount, &b);
        if (aCount != 1 || bCount != 1 || a.tag != b.tag || a.flags != b.flags ||
            a.min_value != b.min_value || a.default_value != b.default_value ||
            a.max_value != b.max_value) return false;
    }
    return true;
}
} // namespace

extern "C" JNIEXPORT jbyteArray JNICALL
Java_btm_m_os4_systemuihook_ClockFontSubset_subsetNative(JNIEnv* env, jobject, jbyteArray source) {
    const jsize size = env->GetArrayLength(source);
    if (size <= 0 || static_cast<unsigned>(size) > kMaxFontBytes) return nullptr;
    jbyte* bytes = env->GetByteArrayElements(source, nullptr);
    if (!bytes) return nullptr;
    Blob blob(hb_blob_create_or_fail(reinterpret_cast<const char*>(bytes), size,
                                    HB_MEMORY_MODE_DUPLICATE, nullptr, nullptr), hb_blob_destroy);
    env->ReleaseByteArrayElements(source, bytes, JNI_ABORT);
    if (!blob) return nullptr;
    // Android uses face zero when importing an OpenType collection.
    Face face(hb_face_create(blob.get(), 0), hb_face_destroy);
    if (!hasClockCharacters(face.get())) return nullptr;

    Input input(hb_subset_input_create_or_fail(), hb_subset_input_destroy);
    if (!input) return nullptr;
    hb_set_t* unicodes = hb_subset_input_unicode_set(input.get());
    hb_set_add_range(unicodes, kFirstClockCharacter, kLastClockCharacter);
    hb_set_t* nameIds = hb_subset_input_set(input.get(), HB_SUBSET_SETS_NAME_ID);
    hb_set_t* nameLanguages = hb_subset_input_set(input.get(), HB_SUBSET_SETS_NAME_LANG_ID);
    hb_set_clear(nameIds);
    hb_set_clear(nameLanguages);
    hb_set_invert(nameIds);
    hb_set_invert(nameLanguages);
    hb_set_t* layoutFeatures = hb_subset_input_set(input.get(), HB_SUBSET_SETS_LAYOUT_FEATURE_TAG);
    hb_set_clear(layoutFeatures);
    hb_set_invert(layoutFeatures);
    hb_subset_input_set_flags(input.get(), HB_SUBSET_FLAGS_NAME_LEGACY | HB_SUBSET_FLAGS_NOTDEF_OUTLINE);

    Face subset(hb_subset_or_fail(face.get(), input.get()), hb_face_destroy);
    if (!subset || !hasClockCharacters(subset.get()) || !preservesAxes(face.get(), subset.get())) {
        return nullptr;
    }
    Set retained(hb_set_create(), hb_set_destroy);
    hb_face_collect_unicodes(subset.get(), retained.get());
    if (!hb_set_is_equal(unicodes, retained.get())) return nullptr;

    Blob result(hb_face_reference_blob(subset.get()), hb_blob_destroy);
    unsigned resultSize = 0;
    const char* resultData = hb_blob_get_data(result.get(), &resultSize);
    if (!resultData || resultSize == 0 || resultSize > kMaxFontBytes) return nullptr;
    jbyteArray output = env->NewByteArray(static_cast<jsize>(resultSize));
    if (output) {
        env->SetByteArrayRegion(output, 0, static_cast<jsize>(resultSize),
                                reinterpret_cast<const jbyte*>(resultData));
    }
    return output;
}
