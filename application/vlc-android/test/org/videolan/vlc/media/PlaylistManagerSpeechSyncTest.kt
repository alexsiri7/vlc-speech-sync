/*
 * ************************************************************************
 *  PlaylistManagerSpeechSyncTest.kt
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

import android.net.Uri
import androidx.core.net.toUri
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.videolan.libvlc.FactoryManager
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.ILibVLC
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.interfaces.IMediaFactory
import org.videolan.libvlc.interfaces.IVLCVout
import org.videolan.libvlc.stubs.StubMediaFactory
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.VLCInstance
import org.videolan.vlc.BaseTest
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.getSpuFourccs
import org.videolan.vlc.gui.dialogs.VideoTracksDialog
import org.videolan.vlc.media.control.SpeechSyncState
import org.videolan.vlc.media.delay.AudioFrame
import org.videolan.vlc.media.delay.AudioSource
import org.videolan.vlc.media.delay.SubtitleCue
import org.videolan.vlc.media.delay.activeSubtitleFile
import org.videolan.vlc.media.delay.readMediaAudio
import org.videolan.vlc.media.delay.readSubtitleCues
import org.videolan.vlc.unselectTrackType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** libvlc's player without its native part: a video at 10 s, on title [title]. */
@Implements(MediaPlayer::class)
class ShadowMediaPlayer {
    @Implementation fun __constructor__(libVlc: ILibVLC) = Unit
    @Implementation fun hasMedia() = true
    @Implementation fun getVLCVout(): IVLCVout = mockk(relaxed = true)
    @Implementation fun getMedia(): IMedia? = media
    @Implementation fun getTime() = 10_000L
    @Implementation fun setEventListener(listener: MediaPlayer.EventListener?) = Unit
    @Implementation fun setMedia(media: IMedia?) = Unit
    @Implementation fun setEqualizer(equalizer: MediaPlayer.Equalizer?) = true
    @Implementation fun setVideoTitleDisplay(position: Int, timeout: Int) = Unit
    @Implementation fun play() = Unit
    @Implementation fun stop() = Unit
    @Implementation fun setPosition(position: Float) = Unit
    @Implementation fun setTime(time: Long, fast: Boolean) = time
    @Implementation fun getTitle() = title
    @Implementation fun setTitle(title: Int) = Unit
    @Implementation fun setChapter(chapter: Int) = Unit
    @Implementation fun getAudioDelay() = audioDelayUs
    @Implementation fun setAudioDelay(delay: Long) = true
    @Implementation fun getSpuDelay() = 0L
    @Implementation fun setSpuDelay(delay: Long) = true
    @Implementation fun setSpuTrack(index: Int) = true
    @Implementation fun addSlave(type: Int, path: String, select: Boolean) = true
    @Implementation fun addSlave(type: Int, uri: Uri, select: Boolean) = true

    companion object {
        var media: IMedia? = null
        var title = 0
        var audioDelayUs = 0L
    }
}

@Config(shadows = [ShadowMediaPlayer::class], instrumentedPackages = ["org.videolan.libvlc"])
class PlaylistManagerSpeechSyncTest : BaseTest() {
    private val service: PlaybackService = mockk(relaxed = true)
    private lateinit var manager: PlaylistManager

    /** Opens when the audio is no longer read. */
    private val stopped = CountDownLatch(1)
    private val sync get() = manager.speechSyncController

    @Before
    fun setUp() {
        ShadowMediaPlayer.media = null
        ShadowMediaPlayer.title = 0
        ShadowMediaPlayer.audioDelayUs = 0L
        every { service.applicationContext } returns context
        mockkObject(VLCInstance)
        every { VLCInstance.getInstance(any()) } returns mockk(relaxed = true)
        manager = PlaylistManager(service)
    }

    @After
    fun tearDown() = unmockkAll()

    /** Starts a sync of audio that never ends. */
    private fun listen() {
        mockkStatic(
                "org.videolan.vlc.VersionDependantKt",
                "org.videolan.vlc.media.delay.MediaAudioKt",
                "org.videolan.vlc.media.delay.ActiveSubtitleFileKt",
                "org.videolan.vlc.media.delay.SubtitleCueReaderKt"
        )
        every { any<MediaPlayer>().getSpuFourccs() } returns emptyMap()
        every { any<MediaPlayer>().unselectTrackType(any()) } returns Unit
        ShadowMediaPlayer.media = mockk(relaxed = true)
        every { activeSubtitleFile(any(), any(), any()) } returns "file:///a.srt"
        coEvery { readSubtitleCues(any(), any(), any(), any()) } returns listOf(SubtitleCue(1L, "First"))
        val reading = CountDownLatch(1)
        val media: MediaWrapper = mockk(relaxed = true) { every { uri } returns "file:///a.mkv".toUri() }
        every { readMediaAudio(any(), any()) } returns flow {
            reading.countDown()
            try { awaitCancellation() } finally { stopped.countDown() }
        }
        manager.playQueue.replaceWith(listOf(media))
        manager.currentIndex = 0
        sync.offer()
        assertEquals(SpeechSyncState.Ready, sync.state.value)
        sync.start()
        assertTrue(reading.await(10, TimeUnit.SECONDS))
        assertEquals(SpeechSyncState.Listening, sync.state.value)
    }

    private fun assertEnded(state: SpeechSyncState) {
        assertEquals(state, sync.state.value)
        assertTrue(stopped.await(10, TimeUnit.SECONDS))
    }

    @Test
    fun seek_endsTheSync() {
        manager.player.seekable = true
        listen()
        manager.player.setTime(20_000L)
        assertEnded(SpeechSyncState.Ready)
    }

    @Test
    fun subtitleTrackChange_endsTheSync() {
        listen()
        manager.player.setSpuTrack("2")
        assertEnded(SpeechSyncState.Unavailable)
    }

    @Test
    fun positionChange_endsTheSync() {
        manager.player.seekable = true
        listen()
        manager.player.setPosition(0.5F)
        assertEnded(SpeechSyncState.Ready)
    }

    @Test
    fun chapterChange_endsTheSync() {
        listen()
        manager.player.setChapterIdx(2)
        assertEnded(SpeechSyncState.Ready)
    }

    @Test
    fun discTitleChange_endsTheSync() {
        listen()
        manager.player.setTitleIdx(2)
        assertEnded(SpeechSyncState.Unavailable)
    }

    @Test
    fun nextMedia_endsTheSync() {
        listen()
        runBlocking { manager.player.startPlayback(mockk(relaxed = true), mockk(relaxed = true), 0L) }
        assertEnded(SpeechSyncState.Unavailable)
    }

    @Test
    fun stop_endsTheSync() {
        listen()
        manager.player.stop()
        assertEnded(SpeechSyncState.Unavailable)
    }

    @Test
    fun subtitlesTurnedOff_endsTheSync() {
        listen()
        manager.player.unselectTrackType(VideoTracksDialog.TrackType.SPU)
        assertEnded(SpeechSyncState.Unavailable)
    }

    @Test
    fun subtitleFileAddedByPath_endsTheSync() {
        listen()
        manager.player.addSubtitleTrack("/b.srt", true)
        assertEnded(SpeechSyncState.Unavailable)
    }

    @Test
    fun subtitleFileAddedByAddress_endsTheSync() {
        listen()
        manager.player.addSubtitleTrack("file:///b.srt".toUri(), true)
        assertEnded(SpeechSyncState.Unavailable)
    }

    @Test
    fun audioDelayChange_endsTheSync() {
        listen()
        manager.setAudioDelay(50_000L)
        assertEnded(SpeechSyncState.Ready)
    }

    @Test
    fun manualDelayChange_endsTheSync() {
        listen()
        manager.setSpuDelay(50_000L)
        assertEnded(SpeechSyncState.Ready)
    }

    @Test
    fun audioDelay_isAddedToTheTimeOfTheAudio() {
        ShadowMediaPlayer.audioDelayUs = 500_000L
        mockkStatic("org.videolan.vlc.media.delay.MediaAudioKt")
        val sources = mutableListOf<AudioSource>()
        every { readMediaAudio(any(), capture(sources)) } returns flowOf(9_400_000L, 9_600_000L).map { AudioFrame(it, 16_000, ShortArray(1)) }
        val frames = runBlocking { manager.player.readAudioFromNow("file:///a.mkv".toUri()).toList() }
        assertEquals(9_500L, sources.single().timeMs)
        assertEquals(listOf(10_100_000L), frames.map { it.timeUs })
    }

    @Test
    fun discTitle_isTheOneTheAudioIsReadFrom() {
        ShadowMediaPlayer.title = 3
        val opened = mutableListOf<Uri>()
        FactoryManager.registerFactory(IMediaFactory.factoryId, mockk<IMediaFactory> {
            every { getFromUri(any(), capture(opened)) } throws IllegalStateException("opened")
        })
        try {
            runBlocking { runCatching { manager.player.readAudioFromNow("file:///disc.iso".toUri()).first() } }
        } finally {
            FactoryManager.registerFactory(IMediaFactory.factoryId, StubMediaFactory())
        }
        assertEquals(listOf("file:///disc.iso#3".toUri()), opened)
    }
}
