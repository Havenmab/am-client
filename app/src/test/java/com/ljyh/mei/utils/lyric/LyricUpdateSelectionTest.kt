package com.ljyh.mei.utils.lyric

import com.ljyh.mei.ui.component.player.component.karaokeLiftOffset
import com.ljyh.mei.ui.model.LyricData
import com.ljyh.mei.ui.model.LyricSource
import com.mocharealm.accompanist.lyrics.core.model.Artist
import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeAlignment
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeSyllable
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import com.mocharealm.accompanist.lyrics.core.model.synced.UncheckedSyncedLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class LyricUpdateSelectionTest {
    @Test
    fun syllableLiftSpringAcceleratesThenSettles() {
        val start = karaokeLiftOffset(0f)
        val early = karaokeLiftOffset(0.05f)
        val rising = karaokeLiftOffset(0.1f)
        val middle = karaokeLiftOffset(0.5f)
        val tail = karaokeLiftOffset(0.9f)
        val end = karaokeLiftOffset(1f)

        assertEquals(0f, start, 0f)
        assertTrue(start > early && early > rising && rising > middle && middle > tail)
        assertTrue(start - early < early - rising)
        assertTrue(middle - karaokeLiftOffset(0.6f) > kotlin.math.abs(tail - end))
        assertEquals(-4f, end, 0f)
        assertEquals(end, karaokeLiftOffset(0.999f), 0.003f)
        assertEquals(end, karaokeLiftOffset(1.5f), 0f)
        assertEquals(start, karaokeLiftOffset(-0.5f), 0f)
    }

    @Test
    fun timestampedPhoneticsKeepTranslationsAndUseEachLineOnlyOnce() {
        val source = SyncedLyrics(lines = listOf(
            SyncedLine("First", "Translation", 1_000, 1_500),
            SyncedLine("Second", null, 1_600, 2_000),
            SyncedLine("Distant", null, 5_000, 6_000),
        ))
        val parsed = attachPhonetics(source, "[00:01.20]pronunciation\n[00:08.00]too far")
        val first = parsed.lines.first() as KaraokeLine
        assertEquals("pronunciation", first.phonetic)
        assertEquals("Translation", first.translation)
        assertEquals("First", first.syllables.single().content)
        assertTrue(parsed.lines[1] is SyncedLine)
        assertTrue(parsed.lines[2] is SyncedLine)
        assertTrue(source.lines.first() is SyncedLine)
    }

    @Test
    fun existingTtmlPhoneticsAndDuetRolesSurvivePronunciationAttachment() {
        val existing = renderLine(1_000, 2_000)
        val next = SyncedLine("Next", null, 1_500, 2_500)
        val result = attachPhonetics(SyncedLyrics(lines = listOf(existing, next)), "[00:01.00]replacement")
        assertSame(existing, result.lines.first())
        assertSame(next, result.lines[1])

        val words = LyricData(
            isVerbatim = true, source = LyricSource.QQMusic,
            lyricLine = attachPhonetics(
                QRCParser.parse("[1000,1000]First(1000,1000)\n[3000,1000]Second(3000,1000)", null),
                "[1000,1000]first(1000,1000)\n[3000,1000]second(3000,1000)",
            ),
        )
        val aligned = DuetDetector().alignExisting(words, "[00:01.00]Alice: First\n[00:03.00]Bob: Second")
        assertTrue(aligned.isVerbatim)
        assertEquals(listOf("first", "second"), aligned.lyricLine.lines.map { (it as KaraokeLine).phonetic })
        assertEquals(
            listOf(KaraokeAlignment.Start, KaraokeAlignment.End),
            aligned.lyricLine.lines.map { (it as KaraokeLine).alignment },
        )
    }

    @Test
    fun ttmlRestoresTimedRubyBasesInAccompaniment() {
        val lyrics = TTMLParser().parse(
            """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:tts="http://www.w3.org/ns/ttml#styling" xmlns:itunes="http://music.apple.com/lyric-ttml-internal">
                <head><metadata>
                    <translation><text for="L88">Earlier main <span ttm:role="x-bg">(Earlier background)</span></text></translation>
                    <translation>
                        <text for="L82">Main at 2:16 <span ttm:role="x-bg">(Background at 2:16)</span></text>
                        <text for="L88">Main at 2:57 <span ttm:role="x-bg">(Background at 2:57)</span></text>
                    </translation>
                    <transliterations><transliteration>
                        <text for="L82"><span>kam bi</span><span ttm:role="x-bg"><span>kyo u</span></span></text>
                        <text for="L88"><span>bu ta i</span><span ttm:role="x-bg"><span>(o do</span><span>ru)</span></span></text>
                    </transliteration></transliterations>
                </metadata></head>
                <body><div>
                    <p itunes:key="L82" begin="2:15.710" end="2:22.050">
                        <span begin="2:15.710" end="2:22.050">甘美</span>
                        <span ttm:role="x-bg">
                            <span tts:ruby="container">(<span tts:ruby="base">狂</span>
                                <span tts:ruby="textContainer">
                                    <span tts:ruby="text" begin="2:16.010" end="2:16.240">きょ</span>
                                    <span tts:ruby="text" begin="2:16.360" end="2:16.610">う</span>
                                </span>
                            </span>
                            <span tts:ruby="container"><span tts:ruby="base" begin="2:16.750" end="2:17.070">気</span><span tts:ruby="text">き</span></span> <span begin="2:17.200" end="2:21.940">なの)</span>
                        </span>
                    </p>
                    <p itunes:key="L88" begin="2:54.310" end="3:00.700">
                        <span tts:ruby="container" begin="2:54.310" end="3:00.700">
                            <span tts:ruby="base">舞台</span><span tts:ruby="text">ぶたい</span>
                        </span>
                        <span ttm:role="x-bg">
                            <span tts:ruby="container">(<span tts:ruby="base">踊</span>
                                <span tts:ruby="textContainer">
                                    <span tts:ruby="text" begin="2:59.940" end="3:00.140">お</span>
                                    <span tts:ruby="text" begin="3:00.140" end="3:00.340">ど</span>
                                </span>
                            </span>
                            <span begin="3:00.340" end="3:00.700">る)</span>
                        </span>
                    </p>
                </div></body>
            </tt>
            """.trimIndent().lines()
        )

        val (earlier, later) = lyrics.lines.map { it as KaraokeLine.MainKaraokeLine }
        val earlierBackground = earlier.accompanimentLines!!.single()
        assertEquals("Main at 2:16", earlier.translation)
        assertEquals("kam bi", earlier.syllables.single().phonetic)
        assertEquals("(Background at 2:16)", earlierBackground.translation)
        assertEquals(136_010, earlierBackground.start)
        assertEquals(141_940, earlierBackground.end)
        assertEquals(
            listOf(
                KaraokeSyllable("(狂", 136_010, 136_610, "きょう"),
                KaraokeSyllable("気 ", 136_750, 137_070, "き"),
                KaraokeSyllable("なの)", 137_200, 141_940),
            ),
            earlierBackground.syllables,
        )

        val laterBackground = later.accompanimentLines!!.single()
        assertEquals("Main at 2:57", later.translation)
        assertEquals(KaraokeSyllable("舞台", 174_310, 180_700, "bu ta i"), later.syllables.single())
        assertEquals("(Background at 2:57)", laterBackground.translation)
        assertEquals(179_940, laterBackground.start)
        assertEquals(180_700, laterBackground.end)
        assertEquals(
            listOf(
                KaraokeSyllable("(踊", 179_940, 180_340, "(o do"),
                KaraokeSyllable("る)", 180_340, 180_700, "ru)"),
            ),
            laterBackground.syllables,
        )
    }

    @Test
    fun ttmlKeepsTranslationsWithTheirVocals() {
        val lyrics = TTMLParser().parse(
            """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
                <head><metadata><translation>
                    <text for="plain">Main only</text>
                    <text for="legacy">Main lyric（Legacy background）</text>
                    <text for="independent">Independent background</text>
                    <text for="nested">Main lyric（aside）<span ttm:role="x-bg"/><span ttm:role="x-bg">Second background</span></text>
                </translation></metadata></head>
                <body><div>
                    <p key="plain" begin="1.0" end="2.0">
                        <span begin="1.0" end="2.0">Main</span>
                        <span key="plain" ttm:role="x-bg"><span begin="1.5" end="2.0">Background</span></span>
                    </p>
                    <p key="legacy" begin="2.0" end="3.0">
                        <span begin="2.0" end="3.0">Main</span>
                        <span ttm:role="x-bg"><span begin="2.5" end="3.0">First</span></span>
                        <span key="independent" ttm:role="x-bg"><span begin="2.5" end="3.0">Second</span></span>
                        <span key="independent" ttm:role="x-bg"><span begin="2.5" end="3.0">Third</span><span ttm:role="x-translation">Inline background</span></span>
                    </p>
                    <p key="nested" begin="3.0" end="4.0">
                        <span begin="3.0" end="4.0">Main</span>
                        <span ttm:role="x-bg"><span begin="3.5" end="4.0">First</span></span>
                        <span ttm:role="x-bg"><span begin="3.5" end="4.0">Second</span></span>
                    </p>
                </div></body>
            </tt>
            """.trimIndent()
        )

        val (plain, legacy, nested) = lyrics.lines.map { it as KaraokeLine.MainKaraokeLine }
        assertEquals("Main only", plain.translation)
        assertNull(plain.accompanimentLines!!.single().translation)
        assertEquals("Main lyric", legacy.translation)
        assertEquals(
            listOf("Legacy background", "Independent background", "Inline background"),
            legacy.accompanimentLines!!.map { it.translation },
        )
        assertEquals("Main lyric（aside）", nested.translation)
        assertEquals(listOf(null, "Second background"), nested.accompanimentLines!!.map { it.translation })
    }

    @Test
    fun ttmlMatchesTimedTransliterationAcrossUnannotatedSyllables() {
        val lyrics = TTMLParser().parse(
            """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:tts="http://www.w3.org/ns/ttml#styling">
                <head><metadata><transliterations><transliteration>
                    <text for="verse">
                        <span begin="2.0" end="3.0">ko i</span>
                        <span ttm:role="x-bg"><span begin="3.0" end="4.0">ka ze</span></span>
                    </text>
                </transliteration></transliterations></metadata></head>
                <body><div><p key="verse" begin="1.0" end="5.0">
                    <span begin="1.0" end="2.0">「</span>
                    <span begin="2.0" end="3.0">恋</span>
                    <span tts:ruby="container" begin="3.0" end="4.0"><span tts:ruby="base">夢</span><span tts:ruby="text">ゆめ</span></span>
                    <span begin="4.0" end="5.0">」</span>
                    <span ttm:role="x-bg">
                        <span tts:ruby="container">(<span tts:ruby="base">風</span><span tts:ruby="text" begin="3.0" end="4.0">かぜ</span></span>
                        <span begin="4.0" end="5.0">…)</span>
                    </span>
                </p></div></body>
            </tt>
            """.trimIndent().lines()
        )

        val main = lyrics.lines.single() as KaraokeLine.MainKaraokeLine
        assertEquals(listOf(null, "ko i", "ゆめ", null), main.syllables.map { it.phonetic })
        assertEquals(listOf("ka ze", null), main.accompanimentLines!!.single().syllables.map { it.phonetic })
    }

    @Test
    fun ttmlKeepsLineTimedLeadWithAWordTimedBackingVoice() {
        val lyrics = TTMLParser().parse(
            """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
                <body><div><p begin="1.0" end="5.0">Lead vocal<span ttm:role="x-bg">
                    <span begin="3.0" end="4.0">Backing vocal</span>
                </span></p></div></body>
            </tt>
            """.trimIndent().lines()
        )

        val main = lyrics.lines.single() as KaraokeLine.MainKaraokeLine
        assertEquals(KaraokeSyllable("Lead vocal", 1_000, 5_000), main.syllables.single())
        assertEquals(KaraokeSyllable("Backing vocal", 3_000, 4_000), main.accompanimentLines!!.single().syllables.single())
    }

    @Test
    fun cachedWordLyricsNeverRegressToNetEaseLineLyrics() {
        val cached = qqLyrics(translation = "Translation")
        val neteaseLines = LyricData(
            source = LyricSource.NetEaseCloudMusic,
            lyricLine = LRCParser.parse("[00:01.00]Verse", null)
        )

        assertSame(cached, selectLyricUpdate(cached, neteaseLines, false, false))
        assertSame(cached, selectLyricUpdate(cached, neteaseLines, true, true))
    }

    @Test
    fun roomRestoreDoesNotRemoveCachedDuetAlignment() {
        val roomLyrics = qqLyrics(translation = "Translation")
        val memoryLyrics = roomLyrics.withAlignment(KaraokeAlignment.End)

        val selected = selectLyricUpdate(memoryLyrics, roomLyrics, false, false)

        assertSame(memoryLyrics, selected)
        assertEquals(
            KaraokeAlignment.End,
            (selected.lyricLine.lines.single() as KaraokeLine).alignment
        )
    }

    @Test
    fun higherPriorityVerbatimSourcesCanUpgradeWhileOtherSourcesLoad() {
        val cached = qqLyrics()
        val netease = LyricData(
            isVerbatim = true,
            source = LyricSource.NetEaseCloudMusic,
            lyricLine = YRCParser.parse("[1000,1000](1000,1000,0)Verse", null)
        )
        val appleMusic = LyricData(
            isVerbatim = true,
            source = LyricSource.AM,
            lyricLine = TTMLParser().parse(
                """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:01.000" end="00:02.000"><span begin="00:01.000" end="00:02.000">Verse</span></p></div></body></tt>"""
            )
        )

        assertEquals(1, netease.lyricLine.lines.size)
        assertEquals(1, appleMusic.lyricLine.lines.size)
        val upgraded = selectLyricUpdate(cached, netease, false, false)
        assertSame(netease, upgraded)
        assertSame(appleMusic, selectLyricUpdate(upgraded, appleMusic, false, false))
    }

    @Test
    fun firstUsableLyricsReplaceTheLoadingPlaceholderImmediately() {
        val loading = createDefaultLyricData("Loading", source = LyricSource.Loading)
        val candidate = qqLyrics()

        assertSame(candidate, selectLyricUpdate(loading, candidate, false, false))
    }

    @Test
    fun pureMusicPlaceholderDoesNotBlockRealQqLineLyrics() {
        val placeholder = mergeLyrics(emptyList(), isPureMusic = true)
        val loading = createDefaultLyricData("Loading", source = LyricSource.Loading)
        assertEquals(LyricSource.Empty, placeholder.source)
        assertTrue(placeholder.isPureMusic)
        assertEquals(
            createDefaultLyricData("纯音乐，请欣赏", isPureMusic = true, source = LyricSource.Empty),
            selectLyricUpdate(loading, placeholder, true, true)
        )

        for (pureMusic in listOf(false, true)) {
            val lyrics = LyricData(
                isPureMusic = pureMusic,
                source = LyricSource.QQMusic,
                lyricLine = LRCParser.parse("[00:01.00]Verse", null)
            )
            assertSame(lyrics, selectLyricUpdate(placeholder, lyrics, false, false))
        }
    }

    @Test
    fun identicalReparsedLyricsKeepTheDisplayedObject() {
        val current = qqLyrics(translation = "Translation")
        val reparsed = qqLyrics(translation = "Translation")
        assertNotSame(current, reparsed)
        assertNotSame(current.lyricLine, reparsed.lyricLine)
        assertEquals(current, reparsed)

        assertSame(current, selectLyricUpdate(current, reparsed, true, true))
    }

    @Test
    fun sameQualityContentChangesWaitForAlignmentAndThenUpdate() {
        val current = qqLyrics(translation = "Old translation")
        val candidates = listOf(
            qqLyrics(translation = "New translation"),
            qqLyrics(start = 2_000, translation = "Old translation"),
            qqLyrics(text = "Revised verse", translation = "Old translation"),
            current.withAlignment(KaraokeAlignment.End)
        )

        for (candidate in candidates) {
            assertNotEquals(current, candidate)
            assertSame(current, selectLyricUpdate(current, candidate, false, false))
            assertSame(current, selectLyricUpdate(current, candidate, true, false))
            assertSame(candidate, selectLyricUpdate(current, candidate, false, true))
        }
    }

    @Test
    fun pendingEmptyResultKeepsLoadingUntilAllSourcesFinish() {
        val loading = createDefaultLyricData("Loading", source = LyricSource.Loading)
        val noLyrics = createDefaultLyricData("No lyrics", source = LyricSource.Empty)

        // Placeholders contain a display line, so line count alone cannot establish validity.
        assertEquals(1, noLyrics.lyricLine.lines.size)
        assertSame(loading, selectLyricUpdate(loading, noLyrics, false, true))
        assertSame(noLyrics, selectLyricUpdate(loading, noLyrics, true, false))
    }

    @Test
    fun identicalFinalEmptyResultAlsoKeepsTheDisplayedObject() {
        val current = createDefaultLyricData("No lyrics", source = LyricSource.Empty)
        val reparsed = createDefaultLyricData("No lyrics", source = LyricSource.Empty)
        assertNotSame(current, reparsed)
        assertEquals(current, reparsed)

        assertSame(current, selectLyricUpdate(current, reparsed, true, true))
    }

    @Test
    fun emptyTtmlKeepsLoadingUntilFinishedThenShowsTheEmptyPlaceholder() {
        val loading = createDefaultLyricData("Loading", source = LyricSource.Loading)
        val emptyTtml = LyricData(
            isVerbatim = true,
            source = LyricSource.AM,
            lyricLine = TTMLParser().parse(
                """<tt xmlns="http://www.w3.org/ns/ttml"><body><div/></body></tt>"""
            )
        )
        assertEquals(0, emptyTtml.lyricLine.lines.size)

        assertSame(loading, selectLyricUpdate(loading, emptyTtml, false, true))
        val finished = selectLyricUpdate(loading, emptyTtml, true, true)
        assertEquals(LyricSource.Empty, finished.source)
        assertEquals(1, finished.lyricLine.lines.size)
        assertEquals(createDefaultLyricData("没有歌词", source = LyricSource.Empty), finished)
    }

    @Test
    fun emptyResultsNeverReplaceUsableLyricsEvenAfterAllSourcesFinish() {
        val current = qqLyrics()
        val emptyParsedLines = LyricData(
            isVerbatim = true,
            source = LyricSource.AM,
            lyricLine = TTMLParser().parse(
                """<tt xmlns="http://www.w3.org/ns/ttml"><body><div/></body></tt>"""
            )
        )
        val candidates = listOf(
            createDefaultLyricData("No lyrics", source = LyricSource.Empty),
            createDefaultLyricData("Loading", source = LyricSource.Loading),
            emptyParsedLines
        )
        assertEquals(0, emptyParsedLines.lyricLine.lines.size)

        for (candidate in candidates) {
            assertSame(current, selectLyricUpdate(current, candidate, true, true))
        }
    }

    @Test
    fun timingOffsetsShiftMainAndBackgroundVocalsWithoutChangingMetadata() {
        val original = timingLyrics()
        val originalMain = original.lyricLine.lines[0] as KaraokeLine.MainKaraokeLine
        val originalBackground = originalMain.accompanimentLines!!.single()
        val originalStandalone = original.lyricLine.lines[1] as KaraokeLine.AccompanimentKaraokeLine
        val originalSynced = original.lyricLine.lines[2] as SyncedLine
        val originalUnchecked = original.lyricLine.lines[3] as UncheckedSyncedLine

        for (offset in listOf(-500, 500)) {
            val shifted = original.withTimingOffset(offset)
            val main = shifted.lyricLine.lines[0] as KaraokeLine.MainKaraokeLine
            val background = main.accompanimentLines!!.single()
            val standalone = shifted.lyricLine.lines[1] as KaraokeLine.AccompanimentKaraokeLine
            val synced = shifted.lyricLine.lines[2] as SyncedLine
            val unchecked = shifted.lyricLine.lines[3] as UncheckedSyncedLine

            assertEquals(original.copy(lyricLine = shifted.lyricLine), shifted)
            assertEquals(original.lyricLine.copy(lines = shifted.lyricLine.lines), shifted.lyricLine)
            assertEquals(originalMain.copy(
                start = main.start, end = main.end,
                syllables = main.syllables, accompanimentLines = main.accompanimentLines,
            ), main)
            assertEquals(originalBackground.copy(
                start = background.start, end = background.end, syllables = background.syllables,
            ), background)
            assertEquals(originalStandalone.copy(
                start = standalone.start, end = standalone.end, syllables = standalone.syllables,
            ), standalone)
            assertEquals(originalSynced.copy(start = synced.start, end = synced.end), synced)

            assertEquals(listOf(250 + offset, 1_250 + offset), listOf(main.start, main.end))
            assertEquals(listOf(400 + offset, 900 + offset), listOf(background.start, background.end))
            assertEquals(listOf(1_400 + offset, 1_800 + offset), listOf(standalone.start, standalone.end))
            assertEquals(listOf(1_800 + offset, 2_400 + offset), listOf(synced.start, synced.end))
            for ((before, after) in listOf(
                originalMain to main, originalBackground to background, originalStandalone to standalone,
            )) {
                assertEquals(before.duration, after.duration)
                assertEquals(before.syllables.map {
                    it.copy(start = it.start + offset, end = it.end + offset)
                }, after.syllables)
            }
            assertEquals(originalSynced.duration, synced.duration)
            assertEquals(originalUnchecked.copy(start = 2_400 + offset, end = 2_300 + offset), unchecked)
            assertEquals(originalUnchecked.duration, unchecked.duration)
        }
    }

    @Test
    fun zeroTimingOffsetKeepsTheOriginalObject() {
        val original = timingLyrics()
        assertSame(original, original.withTimingOffset(0))
    }

    @Test
    fun timingAdjustmentsLeaveTheOriginalSnapshotAvailableForEverySelection() {
        val original = timingLyrics()
        val unchangedSnapshot = timingLyrics()

        val delayed = original.withTimingOffset(500)
        val advanced = original.withTimingOffset(-500)

        assertEquals(unchangedSnapshot, original)
        assertEquals(delayed, original.withTimingOffset(500))
        assertEquals(advanced, original.withTimingOffset(-500))
        assertEquals(original, delayed.withTimingOffset(-500))
        assertSame(original, original.withTimingOffset(0))
        assertNotSame(original.lyricLine, delayed.lyricLine)
    }

    @Test
    fun timingOffsetsRejectOverflowInsteadOfClippingDurations() {
        val original = timingLyrics()
        val main = original.lyricLine.lines[0] as KaraokeLine.MainKaraokeLine
        val background = main.accompanimentLines!!.single()
        val overflowingBackground = background.copy(syllables = listOf(
            KaraokeSyllable("Background", Int.MAX_VALUE - 100, Int.MAX_VALUE),
        ))
        val cases = listOf(
            SyncedLine("End", null, Int.MAX_VALUE - 100, Int.MAX_VALUE) to 500,
            SyncedLine("Start", null, Int.MIN_VALUE, Int.MIN_VALUE + 100) to -500,
            main.copy(accompanimentLines = listOf(overflowingBackground)) to 500,
        )

        for ((line, offset) in cases) {
            val source = original.copy(lyricLine = original.lyricLine.copy(lines = listOf(line)))
            assertThrows(IllegalArgumentException::class.java) { source.withTimingOffset(offset) }
        }
        assertEquals(timingLyrics(), original)
    }

    @Test
    fun renderTimeWindowKeepsShortSyllableAnimationAndSeeksLive() {
        val line = renderLine(1_000, 1_050, "字")
        val window = requireNotNull(karaokeRenderTimeWindow(line))

        assertEquals(984, window.first)
        assertEquals(3_410, window.last)
        assertFalse(window.canChangeAt(window.first - 1))
        assertTrue(window.canChangeAt(window.first))
        assertTrue(window.canChangeAt(window.last - 1))
        assertFalse(window.canChangeAt(window.last))
        // Re-entering after a forward or backward seek must immediately return raw time.
        for (time in listOf(5_000, 1_400, 1_000, 0, 3_343, 3_344, 3_345, 1_050)) {
            val sampled = window.sample(time)
            assertEquals(time.coerceIn(window.first, window.last), sampled)
            assertEquals(line.syllables.single().progress(time), line.syllables.single().progress(sampled), 0f)
            assertEquals(
                karaokeLiftOffset((time - line.start).toFloat() / KaraokeSyllableLiftSettleMs),
                karaokeLiftOffset((sampled - line.start).toFloat() / KaraokeSyllableLiftSettleMs),
                0f,
            )
        }
    }

    @Test
    fun renderTimeWindowIncludesEarlyAndLateBackgroundVocals() {
        val early = KaraokeLine.AccompanimentKaraokeLine(
            listOf(KaraokeSyllable("Early", 200, 900, phonetic = "early")),
            "Early translation", KaraokeAlignment.Start, 200, 900,
        )
        val late = early.copy(
            syllables = listOf(KaraokeSyllable("Late", 2_600, 4_000)),
            start = 2_600, end = 4_000,
        )
        val original = renderLine(1_000, 2_000).copy(accompanimentLines = listOf(early, late))
        val window = requireNotNull(karaokeRenderTimeWindow(original))

        assertEquals(-416, window.first)
        assertEquals(6_360, window.last)
        val times = listOf(-5_000, 10_000) + listOf(early, late).flatMap {
            listOf(it.start - 601, it.start - 600, it.start - 599, it.end + 599, it.end + 600, it.end + 601)
        }
        for (time in times) {
            val sampled = window.sample(time)
            for (background in listOf(early, late)) {
                assertEquals(
                    time in (background.start - 600)..(background.end + 600),
                    sampled in (background.start - 600)..(background.end + 600),
                )
            }
        }
        assertEquals(listOf(early, late), original.accompanimentLines)
    }

    @Test
    fun renderTimeWindowSupportsNegativeOffsetsAndPreservesUnsafeRawArithmetic() {
        val shifted = renderLine(-500, 1_000).copy(syllables = listOf(
            KaraokeSyllable(" lead", -500, -400, phonetic = "lead"),
            KaraokeSyllable("back ", 300, 1_000, phonetic = "back"),
        ))
        val window = requireNotNull(karaokeRenderTimeWindow(shifted))
        assertEquals(-516, window.first)
        assertEquals(3_360, window.last)
        assertEquals(window.first, window.sample(-10_000))
        assertEquals(window.last, window.sample(10_000))
        assertEquals(Int.MIN_VALUE, window.sample(Int.MIN_VALUE))
        assertEquals(Int.MAX_VALUE, window.sample(Int.MAX_VALUE))
        assertTrue(window.canChangeAt(Int.MIN_VALUE))
        assertTrue(window.canChangeAt(Int.MAX_VALUE))
        for (time in listOf(-500, -401, -400, 0, 300, 999, 1_000)) {
            assertEquals(time, window.sample(time))
        }
        // Token order and whitespace affect layout, but do not narrow the timing envelope.
        val reversed = shifted.copy(syllables = shifted.syllables.reversed())
        val reversedWindow = requireNotNull(karaokeRenderTimeWindow(reversed))
        assertEquals(window.first, reversedWindow.first)
        assertEquals(window.last, reversedWindow.last)
    }

    @Test
    fun unsupportedRenderTimingsKeepTheUnboundedClock() {
        val valid = renderLine(1_000, 2_000)
        val emptyBackground = KaraokeLine.AccompanimentKaraokeLine(
            emptyList(), null, KaraokeAlignment.Start, 1_000, 2_000,
        )
        val cases = listOf(
            valid.copy(syllables = emptyList()),
            valid.copy(syllables = listOf(KaraokeSyllable("", 1_000, 2_000))),
            renderLine(1_000, 1_000),
            valid.copy(syllables = listOf(KaraokeSyllable("Zero", 1_000, 1_000))),
            valid.copy(accompanimentLines = listOf(emptyBackground)),
            renderLine(Int.MAX_VALUE - 1_000, Int.MAX_VALUE),
            renderLine(Int.MIN_VALUE, Int.MIN_VALUE + 1_000),
            renderLine(-(1 shl 24) + 1_000, (1 shl 24) - 1_000),
            renderLine((1 shl 24) - 700, (1 shl 24) - 16),
        )
        for (line in cases) assertNull(karaokeRenderTimeWindow(line))
    }

    private fun renderLine(start: Int, end: Int, text: String = "Verse") =
        KaraokeLine.MainKaraokeLine(
            listOf(KaraokeSyllable(text, start, end, phonetic = "verse")),
            "Translation", KaraokeAlignment.Start, start, end,
            phonetic = "Line phonetic",
        )

    private fun timingLyrics(): LyricData {
        val background = KaraokeLine.AccompanimentKaraokeLine(
            syllables = listOf(KaraokeSyllable("Harmony", 400, 900, phonetic = "harmony")),
            translation = "Background translation",
            alignment = KaraokeAlignment.End,
            start = 400,
            end = 900,
            phonetic = "Background phonetic",
        )
        val main = KaraokeLine.MainKaraokeLine(
            syllables = listOf(
                KaraokeSyllable("Main", 250, 700, phonetic = "main"),
                KaraokeSyllable(" vocal", 700, 1_250, phonetic = "vocal"),
            ),
            translation = "Main translation",
            alignment = KaraokeAlignment.Start,
            start = 250,
            end = 1_250,
            phonetic = "Main phonetic",
            accompanimentLines = listOf(background),
        )
        return LyricData(
            isVerbatim = true,
            source = LyricSource.AM,
            lyricLine = SyncedLyrics(
                lines = listOf(
                    main,
                    background.copy(
                        syllables = listOf(KaraokeSyllable("Echo", 1_400, 1_800, phonetic = "echo")),
                        start = 1_400,
                        end = 1_800,
                    ),
                    SyncedLine("Plain line", "Line translation", 1_800, 2_400),
                    UncheckedSyncedLine("Unchecked line", null, 2_400, 2_300),
                ),
                title = "Title",
                id = "lyrics-id",
                artists = listOf(Artist(type = "person", name = "Singer")),
            ),
        )
    }

    private fun qqLyrics(
        start: Int = 1_000,
        text: String = "Verse",
        translation: String? = null
    ): LyricData {
        val translatedLrc = translation?.let { "[00:0${start / 1000}.00]$it" }
        return LyricData(
            isVerbatim = true,
            source = LyricSource.QQMusic,
            lyricLine = QRCParser.parse("[$start,1000]$text($start,1000)", translatedLrc)
        )
    }

    private fun LyricData.withAlignment(alignment: KaraokeAlignment) = copy(
        lyricLine = lyricLine.copy(lines = lyricLine.lines.map {
            (it as KaraokeLine.MainKaraokeLine).copy(alignment = alignment)
        })
    )
}
