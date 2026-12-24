/*
 * ************************************************************************
 *  LibVlcAudio.kt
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

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer

/** The part of libvlc's public C API that hands over decoded audio, which its Java API leaves out. */
internal interface LibVlcAudio : Library {
    /** Chooses the output format. The arguments hold the media's own format, and can be changed. Returns 0 on success. */
    fun interface SetupCallback : Callback {
        fun invoke(data: Pointer?, format: Pointer, rate: Pointer, channels: Pointer): Int
    }

    fun interface PlayCallback : Callback {
        fun invoke(data: Pointer?, samples: Pointer, count: Int, ptsUs: Long)
    }

    fun interface FlushCallback : Callback {
        fun invoke(data: Pointer?, ptsUs: Long)
    }

    /** The clock that audio blocks are dated on, in microseconds. */
    fun libvlc_clock(): Long

    fun libvlc_audio_set_format_callbacks(player: Pointer, setup: SetupCallback, cleanup: Callback?)

    fun libvlc_audio_set_callbacks(player: Pointer, play: PlayCallback, pause: Callback?, resume: Callback?, flush: FlushCallback, drain: Callback?, data: Pointer?)

    companion object {
        /** Load this after libvlc's Java API, which loads the library itself. */
        val instance: LibVlcAudio by lazy { Native.load("vlc", LibVlcAudio::class.java) }
    }
}
