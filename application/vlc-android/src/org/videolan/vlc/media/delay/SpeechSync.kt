/*
 * ************************************************************************
 *  SpeechSync.kt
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

import kotlin.math.abs

/**
 * A subtitle line matched to a speech onset, and the delay that makes the line start there.
 *
 * To cancel the sync, apply [previousDelayUs]: every step carries it unchanged.
 */
class SpeechSync private constructor(
        private val lines: List<SubtitleCue>,
        private val index: Int,
        private val onsetUs: Long,
        /** Subtitle delay from before the sync, in microseconds. */
        val previousDelayUs: Long
) {
    val line: SubtitleCue get() = lines[index]

    /** Subtitle delay, in microseconds, that makes [line] start at the onset. */
    val delayUs: Long get() = onsetUs - line.startUs

    /** Match the line before this one to the same onset, or stay on the first line. */
    fun previousLine() = moveTo(index - 1)

    /** Match the line after this one to the same onset, or stay on the last line. */
    fun nextLine() = moveTo(index + 1)

    private fun moveTo(target: Int) = if (target in lines.indices) SpeechSync(lines, target, onsetUs, previousDelayUs) else this

    companion object {
        /**
         * Match the line displayed nearest to [onsetUs] (media time), the later one on a tie.
         *
         * Nearest rather than first after the onset: when subtitles are early, the matching line has already been displayed.
         *
         * @return null when there are no [cues]
         */
        fun match(cues: List<SubtitleCue>, onsetUs: Long, currentDelayUs: Long): SpeechSync? {
            val lines = mergeSimultaneous(cues)
            val index = lines.indices.minWithOrNull(
                    compareBy<Int> { abs(lines[it].startUs + currentDelayUs - onsetUs) }.thenByDescending { it }
            ) ?: return null
            return SpeechSync(lines, index, onsetUs, currentDelayUs)
        }

        /** Stepping between cues that start together would not change the delay, so they count as one line. */
        private fun mergeSimultaneous(cues: List<SubtitleCue>) = cues.groupBy { it.startUs }.toSortedMap().map { (startUs, simultaneous) ->
            SubtitleCue(startUs, simultaneous.map { it.text }.distinct().joinToString("\n"))
        }
    }
}
