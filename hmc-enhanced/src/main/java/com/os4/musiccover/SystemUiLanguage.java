// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.content.res.Resources;

/** System UI follows the device language, independently of the module app's language. */
final class SystemUiLanguage {
    private SystemUiLanguage() {}

    private static String language() {
        return Resources.getSystem().getConfiguration().getLocales().get(0).getLanguage();
    }

    static boolean isChinese() {
        return "zh".equals(language());
    }

    static String text(String chinese, String english, String vietnamese) {
        return forLanguage(language(), chinese, english, vietnamese);
    }

    /** Views with a configuration context (including app previews) can pass its language. */
    static String forLanguage(String language, String chinese, String english, String vietnamese) {
        if ("zh".equals(language)) return chinese;
        if ("vi".equals(language)) return vietnamese;
        return english;
    }
}
