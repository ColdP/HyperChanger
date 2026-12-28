// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Modifications Copyright (C) 2026 dagu
package com.os4.musiccover

import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeAlignment
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import com.mocharealm.accompanist.lyrics.core.parser.AutoParser

/**
 * Whatever a lyric source handed us, turned into lines the renderer can draw.
 *
 * The formats are not ours to choose - the AMLL database alone ships TTML, LRC, YRC, QRC and
 * Lyricify for the same song - so AutoParser sniffs the format and this is the only place that
 * knows there was ever more than one. Kotlin only because AutoParser's constructor is all default
 * arguments, which Java cannot call.
 */
object LyricParse {
    private val WHITESPACE = Regex("\\s+")

    /**
     * The same thing for a source that ships its translation separately.
     *
     * NetEase does: the timed lyric comes back under "yrc" (or "lrc") and the translated lines
     * under "tlyric", as a second plain LRC with no link to the first beyond its timestamps. So
     * the two are joined here by time rather than by index - the counts do not match, because
     * the translation has no entries for the instrumental breaks or the credits, and pairing
     * them off in order would slide every translation one line up partway through the song.
     */
    @JvmStatic
    fun parse(body: String, translation: String?): List<LyricLine> {
        if (LockLyrics.sSearchMode == LockLyrics.SEARCH_ORIGINAL) return OriginalLyricParse.parse(body, translation)
        val lines = parse(body)
        if (translation.isNullOrBlank() || lines.isEmpty()) return lines
        val tr = lrc(translation)
        if (tr.isEmpty()) return lines
        val texts = assign(lines, tr, ::translatable)
        val out = ArrayList<LyricLine>(lines.size)
        for ((i, line) in lines.withIndex()) {
            val text = texts[i]
            out.add(if (text == null || text in line.translation.orEmpty().split('\n')) line
                else withTranslation(line, if (line.translation == null) text
                    else line.translation + "\n" + text))
        }
        return out
    }

    /**
     * A line a translation can belong to: not a singer's name standing alone ("应采儿:"), which
     * NetEase gives a line of its own just before the voice changes and which, being the nearer,
     * took the translation of the line it introduces.
     */
    private fun translatable(line: LyricLine): Boolean {
        val m = LABEL.find(line.text) ?: return true
        return m.range.last + 1 < line.text.length
    }

    /**
     * A line a romanisation can belong to: one with letters in a script other than Latin. An
     * English line in a Japanese song has nothing to romanise, and the nearest one took the
     * romanisation of the Japanese line beside it - shown under the English and missing under
     * its own line (KillKiss, One Last Kiss, 2026-10-07).
     */
    private fun romanisableLine(line: LyricLine): Boolean = nonLatin(line.text)

    private fun nonLatin(s: String): Boolean = s.any { it.isLetter() && it.code > 0x024F }

    /**
     * The same again with a romanisation beside the translation - QQ Music, NetEase and Kuwo
     * ship one for Japanese and Korean songs, as a third timed text joined by time like the
     * translation. Kept on the line as its own field, drawn above the translation under a
     * switch of its own (LockLyrics.sRoma).
     */
    @JvmStatic
    fun parse(body: String, translation: String?, roma: String?): List<LyricLine> {
        if (LockLyrics.sSearchMode == LockLyrics.SEARCH_ORIGINAL) return OriginalLyricParse.parse(body, translation, roma)
        val lines = parse(body, translation)
        if (roma.isNullOrBlank() || lines.isEmpty()) return lines
        val ro = lrc(roma)
        if (ro.isEmpty()) return lines
        val best = assign(lines, ro, ::romanisableLine)
        val out = ArrayList<LyricLine>(lines.size)
        for ((i, line) in lines.withIndex()) {
            val r = romaOf(best[i], line.text)
            out.add(if (r == null || line.roma != null) line else withRoma(line, r))
        }
        return out
    }

    /**
     * Each timed entry of a translation or romanisation, given to the ONE line nearest it - not
     * each line taking the nearest entry. A catalogue leaves its credit lines untranslated, and
     * asked the other way round the credits 500ms before the first verse took the verse's
     * translation as their own (QQ's Lemon, 2026-09-24). One entry, one line; the closer of two
     * claimants keeps it. See TRANSLATION_WINDOW_MS for the window. Only lines that can carry
     * one are claimants (translatable, romanisableLine): the others are passed over, not given it.
     */
    private fun assign(lines: List<LyricLine>, entries: List<Pair<Int, String>>,
                       eligible: (LyricLine) -> Boolean = { true }): Array<String?> {
        val best = arrayOfNulls<String>(lines.size)
        val gaps = IntArray(lines.size) { Int.MAX_VALUE }
        val open = lines.indices.filter { eligible(lines[it]) }
        if (open.isEmpty()) return best
        val starts = IntArray(open.size) { lines[open[it]].start }
        // An entry that is only some line of the song again - an English line "romanised" or
        // "translated" into itself - is no entry. Kept, it was drawn under its own line twice
        // over (Everywhere We Go, 2026-10-07), and with that line passed over it would go to
        // the nearest line that can take one.
        val sung = lines.mapTo(HashSet()) { letters(it.text) }
        for ((at, text) in entries) {
            if (letters(text) in sung) continue
            var k = starts.binarySearch(at)
            if (k < 0) {
                val ins = -k - 1
                k = when {
                    ins == 0 -> 0
                    ins >= starts.size -> starts.size - 1
                    at - starts[ins - 1] <= starts[ins] - at -> ins - 1
                    else -> ins
                }
            }
            val i = open[k]
            val gap = kotlin.math.abs(starts[k] - at)
            if (gap <= TRANSLATION_WINDOW_MS && gap < gaps[i]) {
                gaps[i] = gap
                best[i] = text
            }
        }
        return best
    }

    /** What borrow() took: the lines, how many of them gained each kind, and the account of it. */
    class Lent(
        @JvmField val lines: List<LyricLine>,
        @JvmField val translations: Int,
        @JvmField val romas: Int,
        @JvmField val why: String,
        /** The other copy is this song, whether or not it had anything to lend. */
        @JvmField val matched: Boolean = false,
    )

    /**
     * Another copy's translations or romanisations, hung on our own lines.
     *
     * The lyric on screen is the best copy there is of the words and their timing - the
     * player's, the file's, the database's - and it is often one with no translation: Apple asks
     * for one in the system's language and has none for most Japanese and English songs (#62),
     * a file saved without one has none (#64), and a romanisation is rarer still. So the timing
     * and the words stay ours, and only what was asked for moves across, each entry to the one
     * line nearest it (assign), and only to a line without one of its own.
     *
     * Only from a copy of the same song: at least two lines in five of ours have to find the
     * same words, give or take punctuation and case, near them in the other copy - which also
     * says how far that copy is shifted against ours. A translation or a romanisation that only
     * repeats its line is not one.
     */
    @JvmStatic
    fun borrow(own: List<LyricLine>, other: List<LyricLine>, translations: Boolean,
               romas: Boolean): Lent {
        if (LockLyrics.sSearchMode == LockLyrics.SEARCH_ORIGINAL) {
            val lent = OriginalLyricParse.borrow(own, other, translations, romas)
            return Lent(lent.lines, lent.translations, lent.romas, lent.why, lent.matched)
        }
        if (own.isEmpty() || other.isEmpty() || !(translations || romas)) {
            return Lent(own, 0, 0, "nothing to borrow into or from")
        }
        // Where the other copy's lines sit against ours. Two releases of a song are often
        // offset by a fraction of a second or more (another master, a longer intro), and the
        // two copies split lines their own way - Apple's TTML against NetEase's LRC for Glee's
        // Just Give Me a Reason found too few lines of the same words in the same place and lent
        // nothing (2026-10-06). So each of our lines looks for the same words, or one copy's
        // line inside the other's, within OFFSET_SEARCH_MS, and the median of those gaps is how
        // far the other copy is shifted.
        val gaps = ArrayList<Int>()
        for (line in own) {
            val k = letters(line.text)
            if (k.length < 2) continue
            var best = Int.MAX_VALUE
            for (o in other) {
                val d = o.start - line.start
                if (kotlin.math.abs(d) <= OFFSET_SEARCH_MS && kotlin.math.abs(d) < kotlin.math.abs(best)
                    && sameWords(k, letters(o.text))) best = d
            }
            if (best != Int.MAX_VALUE) gaps.add(best)
        }
        if (gaps.size * 5 < own.size * 2) {
            return Lent(own, 0, 0, "only ${gaps.size} of ${own.size} lines found in the other copy")
        }
        gaps.sort()
        val shift = gaps[gaps.size / 2]
        val tr = if (!translations) null
            else assign(own, other.mapNotNull { o -> o.translation?.let { (o.start - shift) to it } },
                ::translatable)
        val ro = if (!romas) null
            else assign(own, other.mapNotNull { o -> o.roma?.let { (o.start - shift) to it } },
                ::romanisableLine)
        var nt = 0
        var nr = 0
        val out = own.mapIndexed { i, line ->
            var l = line
            val t = tr?.get(i)
            if (t != null && l.translation == null && letters(t) != letters(l.text)) {
                l = withTranslation(l, t)
                nt++
            }
            val r = romaOf(ro?.get(i), l.text)
            if (r != null && l.roma == null) {
                l = withRoma(l, r)
                nr++
            }
            l
        }
        return Lent(if (nt + nr == 0) own else out, nt, nr,
            "$nt translations, $nr romanisations into ${own.size} lines, the other copy ${shift}ms off",
            true)
    }

    /** How far apart the two copies may be for a line to count towards their offset. */
    private const val OFFSET_SEARCH_MS = 5000

    /**
     * The same line in two copies, after letters(): the same, or one inside the other where the
     * shorter is at least half the longer - a copy that splits a line in two still matches it.
     */
    private fun sameWords(a: String, b: String): Boolean {
        if (a == b) return true
        val short = if (a.length <= b.length) a else b
        val long = if (a.length <= b.length) b else a
        return short.length >= 4 && short.length * 2 >= long.length && long.contains(short)
    }

    /**
     * Whether a lyric is in a language worth translating here: more kana, hangul and Latin
     * letters than Han characters. A Chinese song has no translation anywhere, and asking the
     * catalogues for one on every Chinese track would be requests for nothing.
     */
    @JvmStatic
    fun foreign(lines: List<LyricLine>): Boolean {
        if (LockLyrics.sSearchMode == LockLyrics.SEARCH_ORIGINAL) return OriginalLyricParse.foreign(lines)
        var han = 0
        var other = 0
        for (line in lines) {
            for (ch in line.text) {
                when {
                    ch.code in 0x4E00..0x9FFF -> han++
                    ch.code in 0x3040..0x30FF || ch.code in 0xAC00..0xD7AF -> other++
                    ch in 'a'..'z' || ch in 'A'..'Z' -> other++
                }
            }
        }
        return other > han
    }

    /**
     * Whether a lyric is in a script a romanisation says anything about: a quarter or more of
     * its lines in a script other than Latin. Chinese counts - a Cantonese song's jyutping is
     * one - and an English song does not, whose "romanisation" in a catalogue is the song again;
     * its credit lines in Chinese are fewer than that.
     *
     * Counted by lines, not letters: an English word is several letters and a Japanese or Korean
     * one is one or two characters, so a song half in each read as English, and Make A Wish,
     * Life Is Like A Boat and KillKiss never asked for the romanisation of their other half
     * (2026-10-07).
     */
    @JvmStatic
    fun romanisable(lines: List<LyricLine>): Boolean {
        if (LockLyrics.sSearchMode == LockLyrics.SEARCH_ORIGINAL) return OriginalLyricParse.romanisable(lines)
        var total = 0
        var other = 0
        for (line in lines) {
            if (line.text.none { it.isLetter() }) continue
            total++
            if (nonLatin(line.text)) other++
        }
        return other > 0 && other * 4 >= total
    }

    /**
     * A romanisation fit to put under its line, or null - left out when it only repeats the
     * line, as a catalogue "romanises" an English song into itself.
     */
    internal fun romaOf(roma: String?, text: String): String? {
        val r = roma?.trim()?.replace(WHITESPACE, " ")
        if (r.isNullOrEmpty() || letters(r) == letters(text)) return null
        return r
    }

    private fun letters(s: String): String =
        s.lowercase().filter { it.isLetterOrDigit() }

    /**
     * How far a translated line's time may sit from its line's and still be its translation.
     *
     * A window rather than an equality test: yrc and tlyric are timed independently, and the
     * same line measured here starts at 4390ms in the word-timed copy and 4705ms in the LRC -
     * close enough to be obviously the same line, far enough apart that matching exactly would
     * find nothing at all. The window is wide enough for that drift and narrower than the gap
     * between two sung lines, so the nearest line inside it is the right one.
     */
    private const val TRANSLATION_WINDOW_MS = 1500

    /** Timestamped lines of a plain LRC, in time order, with the empty ones left out. */
    private fun lrc(body: String): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>()
        for (raw in body.split('\n')) {
            val m = LRC_TIME.find(raw) ?: continue
            val text = raw.substring(m.range.last + 1).trim()
            if (text.isEmpty()) continue
            out.add(Pair(ms(m) ?: continue, text))
        }
        out.sortBy { it.first }
        return out
    }

    /** An LRC time tag's minutes, seconds and fraction, in milliseconds. */
    private fun ms(m: MatchResult): Int? {
        val min = m.groupValues[1].toIntOrNull() ?: return null
        val sec = m.groupValues[2].toIntOrNull() ?: return null
        val frac = m.groupValues[3]
        // One digit is tenths, two are hundredths, three are milliseconds.
        val ms = when (frac.length) {
            0 -> 0
            1 -> (frac.toIntOrNull() ?: 0) * 100
            3 -> frac.toIntOrNull() ?: 0
            else -> (frac.toIntOrNull() ?: 0) * 10
        }
        return min * 60000 + sec * 1000 + ms
    }

    private val LRC_TIME = Regex("^\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")
    private val LRC_TAG = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")

    /** The same line carrying a translation it did not come with. */
    private fun withTranslation(line: LyricLine, text: String): LyricLine {
        val copy = LyricLine(line.text, text, line.roma, line.start, line.end, line.opposite,
            line.sylStart, line.sylEnd, line.charEnd)
        copy.bg = line.bg
        return copy
    }

    /** The same line carrying a romanisation it did not come with. */
    private fun withRoma(line: LyricLine, roma: String): LyricLine {
        val copy = LyricLine(line.text, line.translation, roma, line.start, line.end,
            line.opposite, line.sylStart, line.sylEnd, line.charEnd)
        copy.bg = line.bg
        return copy
    }

    @JvmStatic
    fun parse(body: String): List<LyricLine> {
        if (LockLyrics.sSearchMode == LockLyrics.SEARCH_ORIGINAL) return OriginalLyricParse.parse(body)
        // A malformed lyric must not let a parser exception terminate SystemUI's worker.
        val prepared = bracketWords(body)
        val lyrics = try {
            AutoParser().parse(prepared.body)
        } catch (t: Throwable) {
            runCatching { Xp.log("[MCLyric] the parser gave up on a lyric (" + body.length + " chars): " + t) }
            return emptyList()
        }
        val src = lyrics.lines
        val out = ArrayList<LyricLine>(src.size)
        // Where the tail of a line may run to when the file left it without an end of its own:
        // the arrival of the line after it. Looked up by time and not read off the list: the list
        // is sorted only at the end of this function, and a background vocal handed back as a
        // line of its own starts inside the line it echoes - taken as the next line, it would cut
        // the last word down to the few milliseconds before the echo.
        val mains = src.filter { it !is KaraokeLine.AccompanimentKaraokeLine }
            .map { it.start }.sorted().toIntArray()
        for (line in src) {
            val nextStart = nextAfter(mains, line.start, line.end)
            when (line) {
                // Background vocals overlap the main line in time, so they are not lines of their
                // own - the renderer finds the singing line by start time, and one would steal
                // the focus for the length of an echo. They hang under the main line they belong
                // to (the last one started by then), and stretch it if they outlast it.
                is KaraokeLine.AccompanimentKaraokeLine -> {
                    val b = karaoke(line, nextStart) ?: continue
                    val owner = out.lastOrNull { it.start <= b.start } ?: continue
                    if (owner.bg == null) {
                        owner.bg = b
                        if (b.end > owner.end) owner.end = b.end
                    }
                }
                is KaraokeLine -> {
                    val main = karaoke(line, nextStart)
                    if (main != null && !SectionHeader.isHeader(main.text)) {
                        out.add(main)
                        // Where the accompaniment actually arrives. The branch above is written
                        // for a parser that hands background vocals back as lines of their own,
                        // and lyrics-core 0.4.7 does not: it hangs them on the main line as a
                        // property, so that branch never fires and every background vocal was
                        // being dropped. Both are kept - which shape comes back is the library's
                        // business, and a version that goes back to separate lines still works.
                        val acc = (line as? KaraokeLine.MainKaraokeLine)
                            ?.accompanimentLines?.firstOrNull()
                        val b = acc?.let { karaoke(it, nextStart) }
                        if (b != null) {
                            main.bg = b
                            if (b.end > main.end) main.end = b.end
                        }
                    }
                }
                is SyncedLine -> {
                    // Instrumental breaks arrive as empty lines; a row of nothing would take a
                    // slot in the stack for its whole duration.
                    if (line.content.isBlank() || SectionHeader.isHeader(line.content)) continue
                    out.add(LyricLine(line.content.trim(), line.translation,
                        line.start, line.end, false, null, null, null))
                }
            }
        }
        out.sortBy { it.start }
        // Preserve native translation and accompaniment lanes before inferring backing vocals.
        return speakers(withLanes(out, prepared.lanes)).map { parenthesizedBacking(it) }
    }

    /** A body made ready for the parser, and the translations taken off it by their line's start. */
    internal class Prepared(val body: String, val lanes: List<Pair<Int, String>>)

    /**
     * Word timings written in the line's own brackets - "[00:01.000]日[00:01.100]本[00:01.200]語
     * [00:01.500]", the form LDDC and the tools like it save - rewritten into Enhanced LRC's angle
     * brackets before the parser sees them. lyrics-core does not read that form (#64): it took the
     * first word for the line's time and lost it ("本語"), left a closing time on the screen
     * ("Goodbyes[01:15.342]") and on the end of a translation, and a duet's "女：" went with the
     * first word, so the two voices were never told apart.
     *
     * The same files give a translation a line of its own, timed one of two ways: at its line's
     * start, or with the same time twice - which no sung line has - just before the next line.
     * Either way it is taken off here and handed back to its line after parsing; left in, it was
     * a line of its own. A file with no word timings only loses the closing times.
     */
    internal fun bracketWords(body: String): Prepared {
        if (!body.contains('[')) return Prepared(body, emptyList())
        val rows = body.split('\n').flatMap { sungAgain(it) }
        val cut = rows.map { pieces(it) }
        val timed = cut.any { it != null && words(it) }
        val ahead = timed && translationsAhead(cut)
        val out = ArrayList<String>(rows.size)
        val lanes = ArrayList<Pair<Int, String>>()
        // The start of the word-timed line a translation after it would belong to.
        var owner: Int? = null
        for ((i, raw) in rows.withIndex()) {
            val p = cut[i]
            // Untouched: no time, one time, or times one after another before any text - the
            // same line sung more than once ("[00:12.00][01:30.00]...").
            if (p == null || p.size < 2) {
                if (p != null) owner = null
                out.add(raw)
                continue
            }
            val start = ms(p[0].first)
            if (start == null) {
                out.add(raw)
                continue
            }
            if (words(p)) {
                out.add(angle(p))
                owner = start
                continue
            }
            // "[t]text[t2]": a translation, or a line with its closing time.
            val text = p[0].second.trim()
            val end = ms(p.last().first) ?: start
            if (ahead) {
                // A file that writes each translation above its line: it is the next line's.
                val next = nextWords(cut, i)
                if (next != null && kotlin.math.abs(next - start) <= LANE_MS) {
                    lanes.add(Pair(next, text))
                    continue
                }
            }
            val own = owner
            val lane = !ahead && timed && own != null && (kotlin.math.abs(start - own) <= LANE_MS
                    || (end == start && start >= own && start <= nextStart(cut, i)))
            if (lane) {
                lanes.add(Pair(own, text))
                continue
            }
            if (timed && end > start) {
                out.add(angle(p))
                owner = start
            } else {
                out.add(p[0].first.value + text)
                owner = null
            }
        }
        return Prepared(originalsFirst(inOrder(out)).joinToString("\n"), lanes)
    }

    /**
     * Whether a word-timed file writes its translations above their lines rather than below:
     * its first translation - a row with no word timings, at the time of the line after it -
     * comes before its first sung line. Read the usual way, every translation went to the line
     * before its own and the first one was a line of its own (#64, 正文/翻译颠倒).
     */
    private fun translationsAhead(cut: List<List<Pair<MatchResult, String>>?>): Boolean {
        for ((i, p) in cut.withIndex()) {
            if (p == null || p.size < 2) continue
            if (words(p)) return false
            val start = ms(p[0].first) ?: continue
            val next = nextWords(cut, i) ?: return false
            return kotlin.math.abs(next - start) <= LANE_MS
        }
        return false
    }

    /** When the row after row i starts, if it is a word-timed one. */
    private fun nextWords(cut: List<List<Pair<MatchResult, String>>?>, i: Int): Int? {
        for (j in i + 1 until cut.size) {
            val p = cut[j] ?: continue
            return if (words(p)) ms(p[0].first) else null
        }
        return null
    }

    /**
     * Two rows at one time - a line and its translation, as LRC writes them - with the line first,
     * since the parser takes the first for the line and the second for its translation. Some
     * files write the translation first, and the song came out in Chinese with its own words
     * under it (#64). A row with word timings is the line wherever it is; between two without,
     * a Japanese or Korean one is the line and a Chinese one its translation, when the file puts
     * the Chinese first more often than not. Not English: a Chinese song translated into English
     * is written exactly like an English song with its translation first, and is left as it is.
     */
    private fun originalsFirst(rows: List<String>): List<String> {
        val at = rows.map { r -> LRC_TIME.find(r.trimStart())?.let { ms(it) } }
        val pairs = ArrayList<Int>()
        for (i in 0 until rows.size - 1) {
            if (at[i] != null && at[i] == at[i + 1]) pairs.add(i)
        }
        if (pairs.isEmpty()) return rows
        val out = rows.toMutableList()
        var behind = 0
        var ahead = 0
        for (i in pairs) {
            val a = script(rows[i])
            val b = script(rows[i + 1])
            if (a == HAN && b == KANA) ahead++
            if (a == KANA && b == HAN) behind++
        }
        val swapChinese = ahead > behind
        var i = 0
        while (i < rows.size - 1) {
            if (at[i] == null || at[i] != at[i + 1]) {
                i++
                continue
            }
            val wa = rows[i].contains('<')
            val wb = rows[i + 1].contains('<')
            val swap = if (wa != wb) wb
                else swapChinese && script(rows[i]) == HAN && script(rows[i + 1]) == KANA
            if (swap) {
                out[i] = rows[i + 1]
                out[i + 1] = rows[i]
            }
            i += 2
        }
        return out
    }

    private const val HAN = 1
    private const val KANA = 2

    /**
     * HAN for a row in Chinese, KANA for one with any kana or hangul in it - Japanese is Han and
     * kana both - and 0 for anything else.
     */
    private fun script(row: String): Int {
        val text = row.replace(LRC_TAG, "").replace(ANGLE_TAG, "")
        var h = 0
        var other = 0
        for (ch in text) {
            when {
                ch.code in 0x3040..0x30FF || ch.code in 0xAC00..0xD7AF -> return KANA
                ch.code in 0x4E00..0x9FFF -> h++
                ch.isLetter() -> other++
            }
        }
        return if (h > 0 && h > other) HAN else 0
    }

    private val ANGLE_TAG = Regex("<[^>]*>")

    /**
     * A line sung more than once, written once with all its times - "[00:12.00][01:30.00]副歌",
     * as hand-made LRC writes a chorus - as one row per time, which inOrder then puts in its
     * place. As written, the file read as no lyric at all. The same time twice is one row. A row with word timings
     * after its times is left as it is: those are the first time's, and no other time has any.
     */
    private fun sungAgain(raw: String): List<String> {
        val tags = LRC_TAG.findAll(raw).toList()
        if (tags.size < 2 || raw.substring(0, tags[0].range.first).isNotBlank()) return listOf(raw)
        var n = 1
        while (n < tags.size && raw.substring(tags[n - 1].range.last + 1, tags[n].range.first).isBlank()) n++
        if (n < 2 || n < tags.size) return listOf(raw)
        val text = raw.substring(tags[n - 1].range.last + 1)
        return tags.map { it.value }.distinct().map { it + text }
    }

    /**
     * The timed rows in time order, the rest (the tags, blank rows) ahead of them as they were.
     * lyrics-core throws on an LRC whose rows go back in time - its rearrangeUncheckedLineTime
     * requires the next line to start later - and a lyric it throws on is no lyric at all; a
     * chorus written once with all its times always does, and hand-edited files often. Stable,
     * so a translation stays after the line it shares a start with; run once bracketWords has
     * taken off the ones timed a millisecond early, which would have gone ahead of their line.
     * Untouched when in order.
     */
    private fun inOrder(rows: List<String>): List<String> {
        val at = rows.map { r -> LRC_TIME.find(r.trimStart())?.let { ms(it) } }
        var last = Int.MIN_VALUE
        var sorted = true
        for (t in at) {
            if (t == null) continue
            if (t < last) sorted = false
            last = t
        }
        if (sorted) return rows
        val timed = rows.indices.filter { at[it] != null }.sortedBy { at[it] }
        return rows.indices.filter { at[it] == null }.map { rows[it] } + timed.map { rows[it] }
    }

    /**
     * How far a translation's time may be from its line's and still be at its start: LDDC writes
     * them a millisecond apart as often as at the same time.
     */
    private const val LANE_MS = 20

    /**
     * A row's times and the text after each - "[t0]a[t1]b[t2]" is (t0, "a"), (t1, "b"), (t2, "").
     * Null for a row that does not open with a time, or opens with times one after another.
     */
    private fun pieces(raw: String): List<Pair<MatchResult, String>>? {
        val tags = LRC_TAG.findAll(raw).toList()
        if (tags.isEmpty() || raw.substring(0, tags[0].range.first).isNotBlank()) return null
        val p = tags.mapIndexed { i, m ->
            val end = if (i + 1 < tags.size) tags[i + 1].range.first else raw.length
            Pair(m, raw.substring(m.range.last + 1, end))
        }
        return if (p[0].second.isBlank()) null else p
    }

    /** Words after the first carry times of their own. */
    private fun words(p: List<Pair<MatchResult, String>>): Boolean =
        p.size > 1 && p.drop(1).any { it.second.isNotBlank() }

    /** The row again, every time after the first in angle brackets. */
    private fun angle(p: List<Pair<MatchResult, String>>): String {
        val sb = StringBuilder(p[0].first.value)
        for ((tag, text) in p) {
            sb.append('<').append(tag.value, 1, tag.value.length - 1).append('>').append(text)
        }
        return sb.toString()
    }

    /** When the next lyric row after row i starts; a translation before it can still be the last line's. */
    private fun nextStart(cut: List<List<Pair<MatchResult, String>>?>, i: Int): Int {
        for (j in i + 1 until cut.size) {
            val p = cut[j] ?: continue
            return ms(p[0].first) ?: continue
        }
        return Int.MAX_VALUE
    }

    /** The translations bracketWords took off, back on the lines that start where they were. */
    private fun withLanes(lines: List<LyricLine>, lanes: List<Pair<Int, String>>): List<LyricLine> {
        if (lanes.isEmpty()) return lines
        val by = LinkedHashMap<Int, String>()
        for ((at, text) in lanes) {
            if (text.isEmpty()) continue
            by[at] = by[at]?.let { it + "\n" + text } ?: text
        }
        return lines.map { line ->
            val t = by.remove(line.start) ?: return@map line
            withTranslation(line, line.translation?.let { it + "\n" + t } ?: t)
        }
    }

    /**
     * The first of the sorted starts that is later than t: when the line starting at t is followed
     * by another. The last line of a song has nothing after it, and gets the fallback.
     */
    internal fun nextAfter(sorted: IntArray, t: Int, fallback: Int): Int {
        val i = sorted.binarySearch(t + 1)
        val at = if (i >= 0) i else -i - 1
        return if (at < sorted.size) sorted[at] else fallback
    }

    private fun karaoke(line: KaraokeLine, nextStart: Int): LyricLine? {
        val syl = line.syllables
        if (syl.isEmpty()) return null
        val text = StringBuilder()
        val starts = IntArray(syl.size)
        val ends = IntArray(syl.size)
        val chars = IntArray(syl.size)
        for ((k, s) in syl.withIndex()) {
            text.append(s.content)
            starts[k] = s.start
            ends[k] = s.end
            chars[k] = text.length
        }
        // Trailing spaces belong to the last word in English files and would push a wrapped
        // line's measured width past its ink. Leading ones cannot be trimmed without shifting
        // every syllable's character range, and the files do not have them.
        var n = text.length
        while (n > 0 && text[n - 1].isWhitespace()) n--
        if (n == 0) return null
        for (k in chars.indices) if (chars[k] > n) chars[k] = n
        closeUntimedTail(starts, ends, line.end, nextStart)
        // The file's own romanisation - TTML's x-roman, a KRC's language block - kept the same
        // way a separately shipped one is.
        val shown = text.substring(0, n)
        return LyricLine(shown, line.translation, romaOf(line.phonetic, shown), line.start,
            maxOf(line.end, ends.maxOrNull()!!), line.alignment == KaraokeAlignment.End,
            starts, ends, chars)
    }

    /**
     * A single, unnested parenthetical in word-timed lyrics may be an echo. When one source
     * syllable spans both voices, copy its supplied interval to each selected part; never divide
     * or invent timing. Delimiters/edge whitespace may share a sung syllable. Character selection
     * below rebases offsets but never retimes a retained syllable.
     */
    internal fun parenthesizedBacking(line: LyricLine): LyricLine {
        if (line.bg != null || line.sylStart == null) return line
        val text = line.text
        var open = -1
        var close = -1
        for (i in text.indices) {
            when (text[i]) {
                '(', '（' -> {
                    if (open >= 0) return line // Nested or multiple groups need more than one guess.
                    open = i
                }
                ')', '）' -> {
                    if (open < 0 || close >= 0 ||
                        text[i] != (if (text[open] == '(') ')' else '）')) return line
                    close = i
                }
            }
        }
        if (open < 0 || close <= open) return line
        val backing = text.substring(open + 1, close).trim()
        if (backing.none { it.isLetterOrDigit() } || STAGE_DIRECTION.matches(backing)) return line
        // Do not turn optional word endings like "sing(ing)" into a second voice.
        if ((open > 0 && text[open - 1].isLetterOrDigit() && text[open - 1].code < 128) ||
            (close + 1 < text.length && text[close + 1].isLetterOrDigit() &&
                text[close + 1].code < 128)) return line

        val mainChars = BooleanArray(text.length) { it < open || it > close }
        val bgChars = BooleanArray(text.length) { it > open && it < close }
        trimSelection(text, mainChars)
        trimSelection(text, bgChars)
        // At the cut, keep one existing separator, but not a space before punctuation.
        var left = open - 1
        while (left >= 0 && text[left].isWhitespace()) left--
        var right = close + 1
        while (right < text.length && text[right].isWhitespace()) right++
        if (left >= 0 && right < text.length) {
            for (i in left + 1 until open) mainChars[i] = false
            for (i in close + 1 until right) mainChars[i] = false
            if (text[right] !in ",.!?:;，。！？：；、…)]}）】》」』") {
                if (left + 1 < open) mainChars[left + 1] = true
                else if (close + 1 < right) mainChars[close + 1] = true
            }
        }
        if (text.indices.none { mainChars[it] && text[it].isLetterOrDigit() }) return line
        var from = 0
        for (to in line.charEnd) {
            if (to < from || to > text.length) return line
            from = to
        }
        if (from != text.length) return line
        val main = selectCharacters(line, mainChars, line.translation, false) ?: return line
        val bg = selectCharacters(line, bgChars, null, true) ?: return line
        main.bg = bg
        main.end = maxOf(main.end, bg.end)
        return main
    }

    private fun trimSelection(text: String, keep: BooleanArray) {
        for (i in text.indices) {
            if (!keep[i]) continue
            if (!text[i].isWhitespace()) break
            keep[i] = false
        }
        for (i in text.indices.reversed()) {
            if (!keep[i]) continue
            if (!text[i].isWhitespace()) break
            keep[i] = false
        }
    }

    private fun selectCharacters(line: LyricLine, keep: BooleanArray, translation: String?,
                                 background: Boolean): LyricLine? {
        val text = StringBuilder()
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        val chars = ArrayList<Int>()
        var from = 0
        for (k in line.sylStart.indices) {
            val before = text.length
            for (i in from until line.charEnd[k]) if (keep[i]) text.append(line.text[i])
            from = line.charEnd[k]
            if (text.length == before) continue
            starts.add(line.sylStart[k])
            ends.add(line.sylEnd[k])
            chars.add(text.length)
        }
        if (chars.isEmpty()) return null
        return LyricLine(text.toString(), translation, if (background) null else line.roma,
            if (background) starts.first() else line.start,
            if (background) ends.maxOrNull()!! else line.end, line.opposite,
            starts.toIntArray(), ends.toIntArray(), chars.toIntArray())
    }

    // Only recognizable notation, not arbitrary parenthetical prose, is excluded here.
    private val STAGE_DIRECTION = Regex(
        "(?:instrumental|music|intro|outro|interlude|solo|(?:guitar|piano|drum|bass) solo|" +
            "verse(?: \\d+)?|chorus|bridge|repeat|pause|silence|applause|spoken|whisper(?:ing)?|" +
            "laugh(?:s|ing)?|humming|ad[ -]?lib|伴奏|间奏|間奏|前奏|尾奏|独白|獨白|" +
            "念白|笑声|笑聲|哼唱)", RegexOption.IGNORE_CASE)

    /**
     * Missing/zero word spans must sweep rather than snap in sungChars(). Each runs to the
     * next strictly later word start in this voice, then to a usable line end. Only consecutive
     * missing words with the same start share that interval; distinct starts keep their timing.
     * Valid durations are never changed.
     *
     * A terminal word with no usable line end can reach the next lead line, but not across an
     * interlude: a wait of four seconds after its nominal span belongs to LyricView's lull dots.
     */
    internal fun closeUntimedTail(starts: IntArray, ends: IntArray, lineEnd: Int, nextStart: Int) {
        var k = 0
        while (k < starts.size) {
            if (ends[k] > starts[k]) {
                k++
                continue
            }
            var last = k
            while (last + 1 < starts.size && starts[last + 1] == starts[k] &&
                ends[last + 1] <= starts[last + 1]) last++
            val from = starts[k]
            // Tied starts cannot close a span; look past them, even if they have valid ends.
            var to = lineEnd
            for (m in last + 1 until starts.size) {
                if (starts[m] > from) {
                    to = starts[m]
                    break
                }
            }
            // A line whose own end is no later than its last word - which is what a file that
            // times lines by their words alone reports - leaves nothing to go on but the next
            // line's arrival.
            // The dots are drawn when what is left after this line's end reaches the lull, and
            // that end is the nominal one when the word does not run on - so it is the wait
            // after the nominal span that decides, or a gap just over four seconds would get
            // neither the held word nor the dots.
            if (to <= from) {
                val nominal = from + NOMINAL_WORD_MS * (last - k + 1)
                to = if (nextStart > from && nextStart - nominal < MAX_HELD_MS) nextStart
                else nominal
            }
            val count = last - k + 1
            for (m in k..last) ends[m] = from + (to - from) * (m - k + 1) / count
            k = last + 1
        }
        // A provider can clip the final syllable to a few tens of milliseconds at the line's
        // end. Give it a short sweep where the gap before the next line has room, never crossing
        // into the next line and never touching any earlier syllable.
        if (starts.isNotEmpty() && starts.size == ends.size) {
            val k = starts.lastIndex
            val dur = ends[k] - starts[k]
            // A held final word before a long pause (a gap that becomes an interlude) gets more
            // room than an ordinary clipped syllable; both stop well before the next line.
            val minDur = if (nextStart > lineEnd && nextStart - lineEnd >= 1500)
                HELD_LAST_SYLLABLE_MS else MIN_LAST_SYLLABLE_MS
            if (dur in 1 until minDur) {
                val want = starts[k] + minDur
                val limit = if (nextStart > starts[k] + 20) nextStart - 20 else lineEnd
                val to = minOf(want, maxOf(ends[k], limit))
                if (to > ends[k]) ends[k] = to
            }
        }
    }

    private const val MIN_LAST_SYLLABLE_MS = 160
    private const val HELD_LAST_SYLLABLE_MS = 300

    /**
     * What a word is given when even the line it sits in has no end left to reach. Only a file
     * that times its lines by words alone gets here; about a word's worth of room, so it sweeps
     * rather than snaps.
     */
    private const val NOMINAL_WORD_MS = 300

    /**
     * How long a wait may be left after a last word's nominal span before it stops being a note
     * held across it and becomes an interlude, which the renderer is about to draw its dots
     * through anyway (the same four seconds; see LyricView.LULL_MS).
     */
    private const val MAX_HELD_MS = 4000

    /** "筷：" or "Jay: " at the head of a line - a name, then a full- or half-width colon. */
    private val LABEL = Regex("^([^\\s\\d:：]{1,6})\\s*[:：]\\s*")

    /** Labels that mean everyone at once. Drawn on the first singer's side. */
    private val TOGETHER = setOf("合", "合唱", "全", "All", "ALL", "all")

    /**
     * Duets marked the way NetEase lyrics mark them: the singer's name as a prefix on the line
     * where the voice changes ("筷：苍茫的天涯是我的爱", "凤：变成蜡烛燃烧自己"), holding until
     * the next prefix. MeiLoX reads the same prefixes to put the two voices on either side; the
     * files carry no other trace of who sings what.
     *
     * A name only counts once it has marked two lines, which leaves out the credits at the top
     * ("作词: ...", "作曲: ...") that appear once each. It takes two such names to be a duet; the
     * first to sing is on the left, the second on the right, and the prefix is not shown. A file
     * whose lines already say which side they are on (TTML's agents) is left as it is.
     */
    private fun speakers(lines: List<LyricLine>): List<LyricLine> {
        if (lines.any { it.opposite }) return lines
        val labels = lines.map { LABEL.find(it.text)?.groupValues?.get(1) }
        val counts = labels.filterNotNull().groupingBy { it }.eachCount()
        val singers = LinkedHashSet<String>()
        for (l in labels) {
            if (l != null && l !in TOGETHER && (counts[l] ?: 0) >= 2) singers.add(l)
        }
        if (singers.size < 2) return lines
        val order = singers.toList()
        val out = ArrayList<LyricLine>(lines.size)
        var right = false
        for ((i, line) in lines.withIndex()) {
            val label = labels[i]
            val known = label != null && (label in TOGETHER || label in singers)
            if (known) right = label !in TOGETHER && order.indexOf(label) % 2 == 1
            val cut = if (known) LABEL.find(line.text)!!.range.last + 1 else 0
            out.add(relabel(line, cut, right) ?: continue)
        }
        return out
    }

    /** The same line with its first `cut` characters gone and put on the given side. */
    private fun relabel(line: LyricLine, cut: Int, opposite: Boolean): LyricLine? {
        if (cut >= line.text.length) return null
        val text = line.text.substring(cut)
        val result = if (line.sylStart == null) {
            LyricLine(text, line.translation, line.roma, line.start, line.end, opposite,
                null, null, null)
        } else {
            // Syllables that lay wholly inside the prefix go with it; the rest shift left.
            val starts = ArrayList<Int>()
            val ends = ArrayList<Int>()
            val chars = ArrayList<Int>()
            for (k in line.sylStart.indices) {
                val e = line.charEnd[k] - cut
                if (e <= 0) continue
                starts.add(line.sylStart[k])
                ends.add(line.sylEnd[k])
                chars.add(e)
            }
            if (chars.isEmpty()) return null
            LyricLine(text, line.translation, line.roma, line.start, line.end, opposite,
                starts.toIntArray(), ends.toIntArray(), chars.toIntArray())
        }
        result.bg = line.bg
        return result
    }
}
