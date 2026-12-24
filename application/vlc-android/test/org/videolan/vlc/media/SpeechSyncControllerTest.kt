/*
 * ************************************************************************
 *  SpeechSyncControllerTest.kt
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

package org.videolan.vlc.media

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.videolan.vlc.media.control.SpeechSyncController
import org.videolan.vlc.media.control.SpeechSyncState
import org.videolan.vlc.media.delay.AudioFrame
import org.videolan.vlc.media.delay.AudioUnreadableException
import org.videolan.vlc.media.delay.SubtitleCue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SpeechSyncControllerTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private var cues: List<SubtitleCue>? = listOf(SubtitleCue(3_000_000L, "First"), SubtitleCue(9_000_000L, "Second"))
    private var audio: Flow<AudioFrame> = speech()
    private var delayUs = 70_000L
    private val controller = SpeechSyncController(scope, { cues }, { audio }, { delayUs }, { delayUs = it })

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun speech_isMatchedSteppedAndCancelled() {
        controller.offer()
        controller.start()
        assertMatched("First", -2_000_000L)
        controller.nextLine()
        assertMatched("Second", -8_000_000L)
        controller.cancel()
        assertEquals(70_000L, delayUs)
        assertEquals(SpeechSyncState.Ready, controller.state.value)
    }

    @Test
    fun failedSync_leavesTheDelayAndCanBeStartedAgain() {
        controller.offer()
        audio = flow { emit(AudioFrame(0L, RATE, ShortArray(RATE * 31))) }
        controller.start()
        waitFor(SpeechSyncState.NoSpeech)
        audio = flow { throw AudioUnreadableException("refused") }
        controller.start()
        waitFor(SpeechSyncState.AudioUnreadable)
        assertEquals(70_000L, delayUs)
        audio = speech()
        controller.start()
        assertMatched("First", -2_000_000L)
    }

    @Test
    fun seekWhileListening_stopsReadingTheAudio() {
        val reading = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        audio = flow {
            reading.countDown()
            try { awaitCancellation() } finally { stopped.countDown() }
        }
        controller.offer()
        controller.start()
        assertTrue(reading.await(10, TimeUnit.SECONDS))
        assertEquals(SpeechSyncState.Listening, controller.state.value)
        controller.onSeek()
        assertEquals(SpeechSyncState.Ready, controller.state.value)
        assertTrue(stopped.await(10, TimeUnit.SECONDS))
        assertEquals(70_000L, delayUs)
    }

    @Test
    fun seekAfterAMatch_keepsTheDelay() {
        controller.offer()
        controller.start()
        assertMatched("First", -2_000_000L)
        val matched = delayUs
        controller.onSeek()
        assertEquals(SpeechSyncState.Ready, controller.state.value)
        assertEquals(matched, delayUs)
    }

    @Test
    fun trackChangeAfterAMatch_keepsTheDelayAndWithdrawsTheOffer() {
        controller.offer()
        controller.start()
        assertMatched("First", -2_000_000L)
        val matched = delayUs
        controller.onTracksOrMediaChanged()
        controller.start()
        controller.cancel()
        assertEquals(SpeechSyncState.Unavailable, controller.state.value)
        assertEquals(matched, delayUs)
    }

    @Test
    fun unreadableTrack_isNotOffered() {
        cues = null
        controller.offer()
        controller.start()
        assertEquals(SpeechSyncState.Unavailable, controller.state.value)
    }

    private fun waitFor(state: SpeechSyncState) {
        val end = System.currentTimeMillis() + 10_000
        while (controller.state.value != state && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals(state, controller.state.value)
    }

    private fun assertMatched(text: String, expectedUs: Long) {
        val end = System.currentTimeMillis() + 10_000
        while (controller.state.value !is SpeechSyncState.Matched && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals(text, (controller.state.value as SpeechSyncState.Matched).sync.line.text)
        assertEquals(expectedUs.toDouble(), delayUs.toDouble(), 200_000.0)
    }

    /** The voice of speech_a.wav, dated so that its onset is near 1 s. */
    private fun speech(): Flow<AudioFrame> = flow {
        val wav = checkNotNull(javaClass.getResourceAsStream("/audio/speech_a.wav")).readBytes().drop(44).toByteArray()
        val clip = ShortArray(wav.size / 2).also { ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
        emit(AudioFrame(100_000L, RATE, clip + ShortArray(RATE)))
    }

    private companion object {
        const val RATE = 16_000
    }
}
