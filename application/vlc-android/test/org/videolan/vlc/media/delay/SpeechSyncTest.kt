package org.videolan.vlc.media.delay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeechSyncTest {
    private val cues = listOf(
            SubtitleCue(10_000_000L, "first"),
            SubtitleCue(16_000_000L, "second"),
            SubtitleCue(22_000_000L, "third")
    )

    private fun match(onsetUs: Long, currentDelayUs: Long = 0L) = SpeechSync.match(cues, onsetUs, currentDelayUs)!!

    private fun assertMatch(text: String, delayUs: Long, sync: SpeechSync) {
        assertEquals(text, sync.line.text)
        assertEquals(delayUs, sync.delayUs)
    }

    @Test
    fun match_subtitlesTwoSecondsLate_movesTheLineEarlier() {
        assertMatch("second", -2_000_000L, match(onsetUs = 14_000_000L))
    }

    @Test
    fun match_subtitlesTwoSecondsEarly_movesTheLineLater() {
        assertMatch("second", 2_000_000L, match(onsetUs = 18_000_000L))
    }

    @Test
    fun match_withCurrentDelay_usesTheDisplayedStart() {
        assertMatch("first", 8_000_000L, match(onsetUs = 18_000_000L, currentDelayUs = 7_000_000L))
    }

    @Test
    fun match_halfwayBetweenLines_picksTheLaterOne() {
        assertMatch("second", -3_000_000L, match(onsetUs = 13_000_000L))
    }

    @Test
    fun steps_matchTheNeighbouringLineToTheSameOnset() {
        val sync = match(onsetUs = 18_000_000L)
        assertMatch("first", 8_000_000L, sync.previousLine())
        assertMatch("third", -4_000_000L, sync.nextLine())
        assertMatch("second", 2_000_000L, sync.nextLine().previousLine())
    }

    @Test
    fun steps_stopAtTheFirstAndLastLine() {
        assertMatch("first", 1_000_000L, match(onsetUs = 11_000_000L).previousLine())
        assertMatch("third", 1_000_000L, match(onsetUs = 23_000_000L).nextLine())
    }

    @Test
    fun previousDelay_survivesSteps() {
        val sync = match(onsetUs = 18_000_000L, currentDelayUs = 500_000L)
        assertEquals(500_000L, sync.previousDelayUs)
        assertEquals(500_000L, sync.nextLine().previousLine().previousLine().previousDelayUs)
    }

    @Test
    fun match_cuesStartingTogether_areOneLine() {
        val simultaneous = listOf(SubtitleCue(10_000_000L, "a"), SubtitleCue(10_000_000L, "b"), SubtitleCue(12_000_000L, "c"))
        val sync = SpeechSync.match(simultaneous, 10_000_000L, 0L)!!
        assertEquals("a\nb", sync.line.text)
        assertEquals("c", sync.nextLine().line.text)
    }

    @Test
    fun match_noCues_returnsNull() {
        assertNull(SpeechSync.match(emptyList(), 10_000_000L, 0L))
    }
}
