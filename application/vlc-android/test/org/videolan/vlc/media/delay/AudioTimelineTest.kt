/*
 * ************************************************************************
 *  AudioTimelineTest.kt
 * *************************************************************************
 * Copyright © 2026 VLC authors and VideoLAN
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 * **************************************************************************
 *
 *
 */

package org.videolan.vlc.media.delay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val START_US = 60_000_000L
/** libvlc's clock when the media is at [START_US]. */
private const val CLOCK_US = 5_000_000L
private const val LENGTH_US = 120_000_000L

class AudioTimelineTest {
    private val timeline = AudioTimeline(START_US)

    @Test
    fun steadyClock_releasesHeldBlocksInMediaTime() {
        assertTrue(block(0).isEmpty())
        assertTrue(block(100).isEmpty())
        for ((atMs, jitterMs) in listOf(0 to 20, 250 to 0, 500 to -20, 750 to 10)) assertTrue(time(atMs, jitterMs).isEmpty())
        assertEquals(listOf(60_000_000L, 60_100_000L), time(1000, -10).map { it.timeUs })
        assertEquals(listOf(60_200_000L), block(200).map { it.timeUs })
    }

    @Test
    fun jumpingClock_isRefusedBeforeAnyFrame() {
        block(0)
        assertTrue(time(0).isEmpty())
        assertThrows(AudioUnreadableException::class.java) { time(250, -300) }
    }

    @Test
    fun jumpAfterRelease_isRefused() {
        for (atMs in 0..1000 step 250) time(atMs)
        assertThrows(AudioUnreadableException::class.java) { time(1250, 300) }
    }

    @Test
    fun steadyClock_isReadFarPastTheStart() {
        for (atMs in 0..30_000 step 250) time(atMs)
        assertEquals(listOf(90_000_000L), block(30_000).map { it.timeUs })
    }

    @Test
    fun audioFromBeforeTheStart_isDroppedUntilTheSeek() {
        timeline.onBlock(AudioBlock(1_000_000L, 48_000, ShortArray(1)))
        timeline.onTime(1_000_000L, 0L)
        assertTrue(timeline.isBeforeStart)
        assertFalse(timeline.hasReachedStart)
        timeline.onBlock(AudioBlock(1_100_000L, 48_000, ShortArray(1)))
        timeline.onFlush()
        block(0)
        val frames = (0..1000 step 250).flatMap { time(it) }
        assertTrue(timeline.hasReachedStart)
        assertEquals(listOf(START_US), frames.map { it.timeUs })
    }

    @Test
    fun audioFromFarAfterTheStart_isRefused() {
        assertThrows(AudioUnreadableException::class.java) { timeline.onTime(CLOCK_US, START_US + 11_000_000L) }
    }

    @Test
    fun mediaEndingEarly_releasesWhatWasHeld() {
        block(0)
        time(0)
        time(250)
        assertEquals(listOf(START_US), timeline.finish(START_US + 2_000_000L, isLocal = false).map { it.timeUs })
    }

    @Test
    fun streamCutBeforeItsEnd_isRefused() {
        for (atMs in 0..30_000 step 250) time(atMs)
        block(30_000)
        assertThrows(AudioUnreadableException::class.java) { timeline.finish(LENGTH_US, isLocal = false) }
    }

    @Test
    fun localFileWithAudioShorterThanItsVideo_isAccepted() {
        for (atMs in 0..30_000 step 250) time(atMs)
        block(30_000)
        assertTrue(timeline.finish(LENGTH_US, isLocal = true).isEmpty())
    }

    @Test
    fun streamReadToItsEnd_isAccepted() {
        block(0)
        for (atMs in 0..58_000 step 250) time(atMs)
        assertTrue(timeline.finish(LENGTH_US, isLocal = false).isEmpty())
    }

    @Test
    fun mediaOfUnknownLength_endsWhereLibVlcSaysSo() {
        block(0)
        time(0)
        assertEquals(1, timeline.finish(0L, isLocal = false).size)
    }

    @Test
    fun mediaWithoutAudio_isRefusedHoweverLongItPlays() {
        for (atMs in 0..30_000 step 250) time(atMs)
        assertThrows(AudioUnreadableException::class.java) { timeline.finish(LENGTH_US, isLocal = true) }
    }

    @Test
    fun mediaEndingBeforeTheStart_isRefused() {
        timeline.onTime(CLOCK_US, 0L)
        assertThrows(AudioUnreadableException::class.java) { timeline.finish(LENGTH_US, isLocal = false) }
    }

    private fun block(atMs: Int) = timeline.onBlock(AudioBlock(CLOCK_US + atMs * 1000L, 48_000, ShortArray(1)))

    /** A time event sent [atMs] after the start, whose media time is off by [errorMs]. */
    private fun time(atMs: Int, errorMs: Int = 0) = timeline.onTime(CLOCK_US + atMs * 1000L, START_US + (atMs + errorMs) * 1000L)
}
