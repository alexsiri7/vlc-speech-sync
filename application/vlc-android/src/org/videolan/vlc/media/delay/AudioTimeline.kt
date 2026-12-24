/*
 * ************************************************************************
 *  AudioTimeline.kt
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

import java.io.IOException
import kotlin.math.abs

/** Time events to hear before trusting their offset. */
private const val EVENTS_TO_SETTLE = 5
/** How far two time events may disagree about the offset between the clock and media time. */
private const val MAX_DRIFT_US = 100_000L
/** How far from the requested start the audio may begin. */
private const val MAX_EARLY_US = 2_000_000L
private const val MAX_LATE_US = 10_000_000L
/** How far from the end of a stream the last time event may be. At a normal end it is up to 2 s before. */
private const val MAX_MISSING_US = 5_000_000L

/** Mono 16-bit [samples] at [sampleRate] Hz, the first of which is heard at [timeUs] of media time. */
class AudioFrame(val timeUs: Long, val sampleRate: Int, val samples: ShortArray)

/** The audio of this media cannot be read, or cannot be related to media time. */
class AudioUnreadableException(message: String) : IOException(message)

/** Mono 16-bit [samples] at [sampleRate] Hz, dated on libvlc's clock. */
internal class AudioBlock(val ptsUs: Long, val sampleRate: Int, val samples: ShortArray) {
    fun toFrame(offsetUs: Long) = AudioFrame(ptsUs + offsetUs, sampleRate, samples)
}

/**
 * Turns audio blocks dated on libvlc's clock into frames dated in media time.
 *
 * Time events tell which media time the clock stands for. When they disagree, as they do on HLS, no offset can be
 * trusted, and [AudioUnreadableException] is thrown. Blocks are held until enough events agree.
 */
internal class AudioTimeline(private val startUs: Long) {
    private val offsetsUs = mutableListOf<Long>()
    private val held = mutableListOf<AudioBlock>()
    private var settledOffsetUs: Long? = null
    private var lastTimeUs = 0L

    /** Some audio was released. */
    var hasFrames = false
        private set

    /** The media was seen playing from well before the requested start: libvlc could not seek there by time. */
    var isBeforeStart = false
        private set

    /** The media was seen playing from the requested start. */
    val hasReachedStart get() = offsetsUs.isNotEmpty()

    /** The media was at [timeUs] when the clock was at [clockUs]. */
    fun onTime(clockUs: Long, timeUs: Long): List<AudioFrame> {
        if (!hasReachedStart) {
            if (timeUs < startUs - MAX_EARLY_US) {
                isBeforeStart = true
                held.clear()
                return emptyList()
            }
            if (timeUs > startUs + MAX_LATE_US) throw AudioUnreadableException("Audio starts at $timeUs us instead of $startUs us")
        }
        lastTimeUs = timeUs
        val offsetUs = timeUs - clockUs
        val driftUs = offsetUs - (offsetsUs.firstOrNull() ?: offsetUs)
        if (abs(driftUs) > MAX_DRIFT_US) throw AudioUnreadableException("Media time jumped by $driftUs us")
        if (settledOffsetUs != null) return emptyList()
        offsetsUs += offsetUs
        return if (offsetsUs.size < EVENTS_TO_SETTLE) emptyList() else settle()
    }

    fun onBlock(block: AudioBlock): List<AudioFrame> {
        held += block
        return settledOffsetUs?.let { release(it) } ?: emptyList()
    }

    /** libvlc discarded the audio it had, because it is seeking. */
    fun onFlush() = held.clear()

    /**
     * libvlc reported the end of the media, perhaps before the offset settled. It does the same when a connection is lost.
     *
     * @param lengthUs the length of the media, or 0 when it is not known
     * @param isLocal no connection can be lost, so the audio may well end long before the media, as when the video is longer
     */
    fun finish(lengthUs: Long, isLocal: Boolean): List<AudioFrame> {
        if (!hasReachedStart) throw AudioUnreadableException("The media ended before $startUs us")
        if (!hasFrames && held.isEmpty()) throw AudioUnreadableException("The media ended without any audio")
        if (!isLocal && lengthUs > 0 && lastTimeUs < lengthUs - MAX_MISSING_US) throw AudioUnreadableException("The media was cut at $lastTimeUs of $lengthUs us")
        return settle()
    }

    private fun settle(): List<AudioFrame> {
        val offsetUs = offsetsUs.sorted()[offsetsUs.size / 2]
        settledOffsetUs = offsetUs
        return release(offsetUs)
    }

    private fun release(offsetUs: Long): List<AudioFrame> {
        hasFrames = hasFrames || held.isNotEmpty()
        return held.map { it.toFrame(offsetUs) }.also { held.clear() }
    }
}
