/*
 * ************************************************************************
 *  SpeechSyncController.kt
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

package org.videolan.vlc.media.control

import androidx.annotation.MainThread
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.videolan.vlc.media.PlaybackDiscontinuityListener
import org.videolan.vlc.media.delay.AudioFrame
import org.videolan.vlc.media.delay.AudioUnreadableException
import org.videolan.vlc.media.delay.SpeechOnsetResult
import org.videolan.vlc.media.delay.SpeechSync
import org.videolan.vlc.media.delay.SubtitleCue
import org.videolan.vlc.media.delay.findSpeechOnset

sealed interface SpeechSyncState {
    /** Sync is not offered: the lines of the subtitle track cannot be read, or were not read yet. */
    data object Unavailable : SpeechSyncState

    data object Ready : SpeechSyncState

    data object Listening : SpeechSyncState

    /** The delay of [sync] is applied. The viewer can still step, confirm or cancel. */
    class Matched(val sync: SpeechSync) : SpeechSyncState

    /** No speech was found within the time limit. The delay is unchanged, and a new sync can start. */
    data object NoSpeech : SpeechSyncState

    /** The audio of the media cannot be read. The delay is unchanged, and a new sync can start. */
    data object AudioUnreadable : SpeechSyncState
}

/**
 * Runs a speech-snap sync of the subtitles, one at a time.
 *
 * @param readCues reads the lines of the selected subtitle track, null when they cannot be read
 * @param readAudio reads the audio of the playing media from the current playback time
 * @param setDelay applies a subtitle delay, in microseconds
 */
@MainThread
class SpeechSyncController(
        private val scope: CoroutineScope,
        private val readCues: suspend () -> List<SubtitleCue>?,
        private val readAudio: () -> Flow<AudioFrame>,
        private val getDelay: () -> Long,
        private val setDelay: (Long) -> Unit
) : PlaybackDiscontinuityListener {
    private val _state = MutableLiveData<SpeechSyncState>(SpeechSyncState.Unavailable)
    val state: LiveData<SpeechSyncState> get() = _state

    private var cues: List<SubtitleCue> = emptyList()
    private var job: Job? = null

    /** Read the lines of the selected subtitle track, and offer a sync if that works. */
    fun offer() {
        withdraw()
        job = scope.launch {
            cues = readCues().orEmpty()
            if (cues.isNotEmpty()) _state.value = SpeechSyncState.Ready
        }
    }

    /** End the sync, keep the delay, and offer no other until [offer]. */
    fun withdraw() {
        job?.cancel()
        cues = emptyList()
        if (_state.value != SpeechSyncState.Unavailable) _state.value = SpeechSyncState.Unavailable
    }

    fun start() {
        if (cues.isEmpty()) return
        job?.cancel()
        _state.value = SpeechSyncState.Listening
        job = scope.launch {
            _state.value = try {
                when (val result = findSpeechOnset(readAudio())) {
                    is SpeechOnsetResult.Onset -> SpeechSync.match(cues, result.timeUs, getDelay())?.let(::apply) ?: SpeechSyncState.Ready
                    SpeechOnsetResult.NoSpeech -> SpeechSyncState.NoSpeech
                }
            } catch (_: AudioUnreadableException) {
                SpeechSyncState.AudioUnreadable
            }
        }
    }

    fun previousLine() = step { it.previousLine() }

    fun nextLine() = step { it.nextLine() }

    /** End the sync and restore the delay from before it. */
    fun cancel() {
        (_state.value as? SpeechSyncState.Matched)?.let { setDelay(it.sync.previousDelayUs) }
        end()
    }

    /** End the sync and keep the delay as it is. */
    fun end() {
        if (_state.value == SpeechSyncState.Unavailable) return
        job?.cancel()
        _state.value = SpeechSyncState.Ready
    }

    override fun onSeek() = end()

    override fun onTracksOrMediaChanged() = withdraw()

    private fun step(move: (SpeechSync) -> SpeechSync) {
        (_state.value as? SpeechSyncState.Matched)?.let { _state.value = apply(move(it.sync)) }
    }

    private fun apply(sync: SpeechSync): SpeechSyncState {
        setDelay(sync.delayUs)
        return SpeechSyncState.Matched(sync)
    }
}
