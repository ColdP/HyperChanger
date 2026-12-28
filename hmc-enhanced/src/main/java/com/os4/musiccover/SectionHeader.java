// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 puhboo
package com.os4.musiccover;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Structural labels some LRC files put between verses: "(VERSE1)", "[Chorus]", "{Verse 1 }",
 * "（前奏）" and the like. They are not sung, so they must not take a lyric row or be exported.
 *
 * Only whole-line labels from a known vocabulary are recognised, and only in brackets or before a
 * colon: a bare "Music" or "Silence" is a sung line. Parenthesised backing vocals such as
 * "(We've heard all about you baby)" remain lyrics.
 */
final class SectionHeader {
    private SectionHeader() {
    }

    private static final Pattern EDGE_BRACKETS = Pattern.compile(
            "^[\\s\\(\\[\\{（【「『]+|[\\s\\)\\]\\}）】」』]+$");
    private static final Pattern TRAIL_COLON = Pattern.compile("[:：]+$");
    private static final Pattern LETTER_DIGIT = Pattern.compile("(?<=\\p{L})(?=\\d)|(?<=\\d)(?=\\p{L})");
    private static final Pattern SEPARATORS = Pattern.compile("[\\s_\\-–—/|]+");

    private static final Pattern ENGLISH = Pattern.compile(
            "^(?:(?:pre|post)[\\s-]?)?(?:intro|verse|chorus|hook|bridge|interlude|"
                    + "instrumental|outro|breakdown|refrain|drop|solo|ending|tag|repeat|"
                    + "pause|silence|applause|spoken(?: word)?|whisper(?:ing)?|laughs?(?:ing)?|"
                    + "humming|ad[\\s-]?lib|music|guitar solo|piano solo|drum solo|bass solo)"
                    + "(?:\\s+(?:part\\s+\\d+|\\d+|[ivx]+|[a-d]|x\\s*\\d+|\\d+\\s*x))?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern CJK = Pattern.compile(
            "^(?:前奏|间奏|間奏|尾奏|主歌|副歌|桥段|橋段|高潮|伴奏|纯音乐|純音樂|"
                    + "独白|獨白|念白|笑声|笑聲|哼唱|过门|過門)(?:\\s*\\d+)?$");

    static boolean isHeader(String text) {
        if (text == null) return false;
        String s = Normalizer.normalize(text, Normalizer.Form.NFKC).trim();
        if (s.length() < 3 || s.length() > 60) return false;
        if ("([{【「『".indexOf(s.charAt(0)) < 0 && !s.endsWith(":")) return false;
        s = EDGE_BRACKETS.matcher(s).replaceAll("");
        if (s.isEmpty()) return false;
        s = TRAIL_COLON.matcher(s).replaceAll("").trim();
        if (s.isEmpty() || s.length() > 48) return false;
        String key = s.toLowerCase(Locale.ROOT);
        key = LETTER_DIGIT.matcher(key).replaceAll(" ");
        key = SEPARATORS.matcher(key).replaceAll(" ").trim();
        return ENGLISH.matcher(key).matches() || CJK.matcher(s).matches();
    }
}
