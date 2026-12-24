/*
 * ************************************************************************
 *  MediaAudio.kt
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

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.sun.jna.CallbackThreadInitializer
import com.sun.jna.Native
import com.sun.jna.Pointer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withTimeoutOrNull
import org.videolan.libvlc.FactoryManager
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.interfaces.IMediaFactory
import org.videolan.resources.VLCInstance
import org.videolan.vlc.util.FileUtils
import org.videolan.vlc.util.isSchemeFD
import org.videolan.vlc.util.isSchemeFile
import org.videolan.vlc.util.withTitle
import java.util.Locale

/** How long to wait for the first frame, and then between two events of libvlc. */
private const val STALL_TIMEOUT_MS = 15_000L

/**
 * The playing media, and where to start reading its audio.
 *
 * @param timeMs the playback time
 * @param position the playback position between 0 and 1, for streams that cannot seek by time
 * @param audioTrackId the ID of the playing audio track, as [org.videolan.vlc.media.PlayerController.getAudioTrack] gives it.
 * null for the one libvlc picks
 * @param httpUserAgent the user agent set for playback, if any
 * @param title the playing title of a disc, as [org.videolan.vlc.media.PlayerController.getTitleIdx] gives it
 */
class AudioSource(val uri: Uri, val timeMs: Long, val position: Float, val audioTrackId: String?, val httpUserAgent: String?, val title: Int)

/**
 * Read the audio of [source] with a second, silent libvlc player. Playback is not touched, and no permission is needed.
 *
 * Frames arrive at about playback speed, after 1 to 2 s of buffering. The first may be up to 2 s before
 * [AudioSource.timeMs] or 10 s after it. Their sample rate is the media's own.
 *
 * [AudioFrame.timeUs] is the media time that subtitle delay uses, without the viewer's audio delay. It was measured
 * within 21 ms of the content on MP4 and Matroska. On MPEG-TS it was a constant 780 ms after it: media time starts at the
 * first clock reference of the file there, not at its first frame. No subtitle time could be compared with it, because
 * libvlc 3 cannot show an external subtitle on MPEG-TS.
 *
 * The media is opened a second time, so a stream uses twice the bandwidth. Cancel the collection to stop reading.
 *
 * The flow completes when the audio ends. It fails with [AudioUnreadableException] when the media cannot be opened again,
 * stops responding or has no audio, and also for:
 * - HLS, whose media time jumps while playing;
 * - streams that stall for longer than the 1 s of buffer, because media time jumps there too;
 * - streams whose audio ends more than 5 s before the media, after delivering that audio;
 * - streams that cannot seek, when the start is out of reach;
 * - `fd` addresses, which share their file offset with playback.
 *
 * libvlc reports a lost connection as the end of the media, so a stream that is cut looks like one with short audio, and
 * both fail. When libvlc does not know the length, as with MPEG-TS over HTTP, the flow completes in both cases. It also
 * completes when another app loses the connection behind a `content` address, which is read like a local file.
 */
fun readMediaAudio(context: Context, source: AudioSource): Flow<AudioFrame> = flow {
    var descriptor: ParcelFileDescriptor? = null
    try {
        val uri = (if (source.uri.scheme.isSchemeFD()) null else FileUtils.getUri(source.uri) { descriptor = it })
                ?: throw AudioUnreadableException("Cannot open the media a second time")
        val reader = AudioReader(openMedia(context, source, uri.withTitle(source.title.toLong())))
        try {
            reader.read(source, uri.scheme.isSchemeFile() || uri.scheme.isSchemeFD(), this)
        } finally {
            reader.release()
        }
    } finally {
        descriptor?.close()
    }
}.flowOn(Dispatchers.IO)

private fun openMedia(context: Context, source: AudioSource, uri: Uri): IMedia {
    val media = (FactoryManager.getFactory(IMediaFactory.factoryId) as IMediaFactory).getFromUri(VLCInstance.getInstance(context), uri)
    // Leave the hardware decoders to playback
    media.setHWDecoderEnabled(false, false)
    media.addOption(String.format(Locale.US, ":start-time=%.3f", source.timeMs / 1000.0))
    // The viewer's network caching may take longer to fill than STALL_TIMEOUT_MS
    media.addOption(":network-caching=1000")
    // With :no-video, libvlc ignores the video index of a Matroska file and downloads everything before the start.
    // Select the video to seek, but do not decode or show it.
    media.addOption(":vout=dummy")
    media.addOption(":avcodec-skip-frame=4")
    media.addOption(":no-spu")
    media.addOption(":no-sub-autodetect-file")
    source.audioTrackId?.let { media.addOption(":audio-track-id=$it") }
    source.httpUserAgent?.let { media.addOption(":http-user-agent=$it") }
    return media
}

private sealed interface ReaderEvent {
    class Time(val clockUs: Long, val timeUs: Long) : ReaderEvent
    class Block(val block: AudioBlock) : ReaderEvent
    data object Flush : ReaderEvent
    data object End : ReaderEvent
    data object Error : ReaderEvent
}

/** A player whose audio goes to [events]. libvlc forbids calling the player from its callbacks, so they only queue what they get. */
private class AudioReader(media: IMedia) {
    private val events = Channel<ReaderEvent>(Channel.UNLIMITED)
    private val libVlc = LibVlcAudio.instance

    private val player = object : MediaPlayer(media) {
        /** Called on libvlc's thread. An event listener would get the event later, from the main thread. */
        override fun onEventNative(eventType: Int, arg1: Long, arg2: Long, argf1: Float, args1: String?): Event? {
            when (eventType) {
                Event.TimeChanged -> events.trySend(ReaderEvent.Time(libVlc.libvlc_clock(), arg1 * 1000))
                Event.EndReached -> events.trySend(ReaderEvent.End)
                Event.EncounteredError -> events.trySend(ReaderEvent.Error)
            }
            return super.onEventNative(eventType, arg1, arg2, argf1, args1)
        }
    }.also { media.release() }

    @Volatile private var sampleRate = 0

    // JNA does not keep callbacks alive. These have to outlive the native player.
    private val onSetup = LibVlcAudio.SetupCallback { _, format, rate, channels ->
        // Keep the media's sample rate: soxr, the resampler that the app sets, misdates its output by up to 30 ms
        format.write(0, "S16N".toByteArray(), 0, 4)
        sampleRate = rate.getInt(0)
        channels.setInt(0, 1)
        0
    }
    private val onPlay = LibVlcAudio.PlayCallback { _, samples, count, ptsUs ->
        events.trySend(ReaderEvent.Block(AudioBlock(ptsUs, sampleRate, samples.getShortArray(0, count))))
    }
    private val onFlush = LibVlcAudio.FlushCallback { _, _ -> events.trySend(ReaderEvent.Flush) }

    suspend fun read(source: AudioSource, isLocal: Boolean, frames: FlowCollector<AudioFrame>) {
        play()
        val timeline = AudioTimeline(source.timeMs * 1000)
        var hasSoughtByPosition = false
        var isVideoEnabled = true
        var deadline = SystemClock.elapsedRealtime() + STALL_TIMEOUT_MS
        while (true) {
            val event = withTimeoutOrNull(deadline - SystemClock.elapsedRealtime()) { events.receive() }
                    ?: throw AudioUnreadableException("No audio for $STALL_TIMEOUT_MS ms")
            val ready = when (event) {
                is ReaderEvent.Time -> timeline.onTime(event.clockUs, event.timeUs)
                is ReaderEvent.Block -> timeline.onBlock(event.block)
                ReaderEvent.Flush -> emptyList<AudioFrame>().also { timeline.onFlush() }
                ReaderEvent.End -> timeline.finish(player.length * 1000, isLocal)
                ReaderEvent.Error -> throw AudioUnreadableException("libvlc cannot read the media")
            }
            ready.forEach { frames.emit(it) }
            if (event == ReaderEvent.End) return
            if (timeline.isBeforeStart && !hasSoughtByPosition) {
                player.position = source.position
                hasSoughtByPosition = true
            }
            // The seek is over, and :avcodec-skip-frame does not stop the AV1 decoder
            if (timeline.hasReachedStart && isVideoEnabled) {
                player.setVideoTrackEnabled(false)
                isVideoEnabled = false
            }
            if (timeline.hasFrames) deadline = SystemClock.elapsedRealtime() + STALL_TIMEOUT_MS
        }
    }

    private fun play() {
        // By default JNA attaches and detaches libvlc's thread around every block, which makes slow devices drop audio
        for (callback in listOf(onSetup, onPlay, onFlush)) Native.setCallbackThreadInitializer(callback, CallbackThreadInitializer(true, false))
        val handle = Pointer(player.instance)
        libVlc.libvlc_audio_set_format_callbacks(handle, onSetup, null)
        libVlc.libvlc_audio_set_callbacks(handle, onPlay, null, null, onFlush, null, null)
        player.play()
    }

    fun release() = player.release()
}
