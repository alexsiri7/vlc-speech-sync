/*
 * ************************************************************************
 *  ContentSubtitles.kt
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

import android.net.Uri
import android.os.ParcelFileDescriptor
import org.videolan.vlc.util.FileUtils
import java.io.Closeable

/**
 * The `content` subtitles attached to the played media.
 *
 * libvlc opens them once, by descriptor number, but their cues are read later from the same number, so it has to stay open.
 */
internal class ContentSubtitles : Closeable {
    private val descriptors = mutableListOf<ParcelFileDescriptor>()

    /** @return a location of the subtitle at [uri] that libvlc can open and that stays readable until [close] */
    fun open(uri: Uri): Uri = FileUtils.getUri(uri) { descriptors.add(it) } ?: uri

    override fun close() {
        descriptors.forEach { it.close() }
        descriptors.clear()
    }
}
