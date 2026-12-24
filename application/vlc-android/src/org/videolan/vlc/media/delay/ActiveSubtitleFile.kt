/*
 * ************************************************************************
 *  ActiveSubtitleFile.kt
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

/** Subtitle files with a single track. Any other address, such as `fd://57`, may lead to a container with several. */
private val SINGLE_TRACK_EXTENSIONS = setOf("srt", "ass", "ssa", "vtt", "smi", "txt", "stl")

/** Subtitle files whose tracks never have one of the [FILE_CODECS]: VobSub, TTML and SCC. */
private val OTHER_CODEC_EXTENSIONS = setOf("idx", "ttml", "tt", "dfxp", "scc")

/** The codecs libvlc gives to the tracks of SRT, ASS, WebVTT and STL files. An `.stl` file is either EBU STL (`STL `) or plain text (`subt`). */
private val FILE_CODECS = setOf("subt", "ssa ", "wvtt", "STL ")

/** The name libvlc makes up for a track without a description, followed by its language if it has one. */
private val UNDESCRIBED_TRACK = Regex("""Track \d+( - \[.*])?""")

/** @param codec see [fourccToString], null when the media lists no track with this [id] */
data class SubtitleTrack(val id: String, val name: String, val codec: String?)

/** The four characters of a codec, which libvlc packs from the lowest byte. */
fun fourccToString(fourcc: Int) = String(CharArray(4) { (fourcc shr (8 * it) and 0xFF).toChar() })

/**
 * Find which of the subtitle [files] opened by libvlc provides the track [selectedId].
 *
 * libvlc lists the embedded text tracks, then the tracks of each file in the order of [files]. The embedded tracks it can add after the
 * files are left out first: closed captions, DVB subtitles and HLS subtitles have a description, which the track of a text file never has,
 * and those of DVD, Blu-ray, program and transport streams are pictures.
 *
 * An embedded track may have no codec: libvlc can number it differently in the media than in the player, which it never does for a file.
 *
 * Known exception, which can give the wrong file: an SRT attached inside the video without a description.
 *
 * @param tracks all the subtitle tracks, in libvlc's order
 * @return null when no track is selected, when it is embedded, or when the file cannot be told for sure
 */
fun activeSubtitleFile(tracks: List<SubtitleTrack>, selectedId: String, files: List<String>): String? {
    val candidates = tracks.filter { UNDESCRIBED_TRACK.matches(it.name) && it.codec in FILE_CODECS }
    val countedFiles = files.filter { it.extension() !in OTHER_CODEC_EXTENSIONS }
    val embeddedCount = candidates.size - countedFiles.size
    val fileIndex = candidates.indexOfFirst { it.id == selectedId } - embeddedCount
    if (embeddedCount < 0 || fileIndex !in countedFiles.indices) return null
    // A file with several tracks shifts the files before it
    if (!countedFiles.drop(fileIndex + 1).all { it.extension() in SINGLE_TRACK_EXTENSIONS }) return null
    return countedFiles[fileIndex]
}

private fun String.extension() = substringBefore('?').substringBefore('#').substringAfterLast('.').lowercase()
