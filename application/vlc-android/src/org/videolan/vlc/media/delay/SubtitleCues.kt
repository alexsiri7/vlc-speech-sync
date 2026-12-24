/*
 * ************************************************************************
 *  SubtitleCues.kt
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

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/**
 * Start time, in microseconds of media time, and plain text of a subtitle line.
 */
data class SubtitleCue(val startUs: Long, val text: String)

/**
 * Decode a subtitle file from its byte order mark, else as UTF-8, else with [preferredCharset].
 *
 * Falls back to Windows-1252 when [preferredCharset] is empty or unknown to the device.
 */
fun decodeSubtitles(bytes: ByteArray, preferredCharset: String?): String = when {
    bytes.startsWith(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    bytes.startsWith(0xFF, 0xFE) || bytes.startsWith(0xFE, 0xFF) -> String(bytes, Charsets.UTF_16)
    else -> try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        String(bytes, charsetOrDefault(preferredCharset))
    }
}

private fun ByteArray.startsWith(vararg prefix: Int) = size >= prefix.size && prefix.indices.all { this[it] == prefix[it].toByte() }

private fun charsetOrDefault(name: String?) = try {
    Charset.forName(name.orEmpty())
} catch (_: IllegalArgumentException) {
    Charset.forName("windows-1252")
}

/**
 * Read the cues of an SRT, WebVTT or ASS/SSA file, sorted by start time and without the ones that show no text.
 *
 * The format is told from the content, as stream URLs often have no extension.
 *
 * @return an empty list when the format is not recognised
 */
fun parseSubtitleCues(content: String): List<SubtitleCue> {
    val lines = content.lines()
    val cues = if (lines.any { it.isAssEventsHeader() }) parseAss(lines) else parseTimedBlocks(lines)
    return cues.filter { it.text.isNotEmpty() }.sortedBy { it.startUs }
}

private val BLOCK_TIMING = Regex("""^\s*(?:(\d+):)?(\d{1,2}):(\d{1,2})(?:[,.](\d{1,3}))?\s*-->""")
private val BLOCK_LINE_BREAK = Regex("""(?i)<br\s*/?>""")

/** SRT tags, WebVTT tags and timestamps, and ASS overrides. Any other text in angle brackets belongs to the line. */
private val BLOCK_MARKUP = Regex(
        """</?(?i:b|i|u|s|font(?:\s[^<>]*)?)\s*/?>|""" +
                """</?(?:b|i|u|c|ruby|rt)(?:\.[^\s<>]*)?>|</?(?:v|lang)(?:\.[^\s<>]*)?(?:\s[^<>]*)?>|<(?:\d+:)?\d{2}:\d{2}\.\d{3}>|""" +
                """\{\\[^}]*\}"""
)

/** SRT and WebVTT: a timing line, then text up to a blank line. */
private fun parseTimedBlocks(lines: List<String>): List<SubtitleCue> {
    val cues = mutableListOf<SubtitleCue>()
    val remaining = lines.iterator()
    while (remaining.hasNext()) {
        val (hours, minutes, seconds, millis) = BLOCK_TIMING.find(remaining.next())?.destructured ?: continue
        val text = mutableListOf<String>()
        while (remaining.hasNext()) {
            val line = remaining.next()
            if (line.isBlank()) break
            text.add(line)
        }
        cues.add(SubtitleCue(timeUs(hours, minutes, seconds, millis.ifEmpty { "0" }.toLong()), plainBlockText(text.joinToString("\n"))))
    }
    return cues
}

private fun plainBlockText(text: String) = text.replace(BLOCK_LINE_BREAK, "\n").replace(BLOCK_MARKUP, "")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&amp;", "&")
        .trim()

private val ASS_TIME = Regex("""^(\d+):(\d{1,2}):(\d{1,2})[.:](\d{1,2})$""")
private val ASS_OVERRIDE = Regex("""\{[^}]*\}""")
private val ASS_DRAWING = Regex("""\{[^}]*\\p[1-9][^}]*\}""")

private fun String.isAssEventsHeader() = trim().equals("[Events]", ignoreCase = true)

private fun parseAss(lines: List<String>): List<SubtitleCue> {
    val events = lines.dropWhile { !it.isAssEventsHeader() }.drop(1).takeWhile { !it.trimStart().startsWith("[") }
    val fields = events.firstNotNullOfOrNull { it.assValue("Format:") }?.split(',')?.map { it.trim().lowercase() } ?: return emptyList()
    val startField = fields.indexOf("start")
    return events.mapNotNull { event ->
        // The text comes last and may contain commas
        val values = event.assValue("Dialogue:")?.split(",", limit = fields.size)?.takeIf { it.size == fields.size }
        val time = values?.getOrNull(startField)?.let { ASS_TIME.find(it.trim()) }
        if (time == null || ASS_DRAWING.containsMatchIn(values.last())) return@mapNotNull null
        val (hours, minutes, seconds, centis) = time.destructured
        SubtitleCue(timeUs(hours, minutes, seconds, centis.toLong() * 10), plainAssText(values.last()))
    }
}

private fun String.assValue(key: String) = trim().takeIf { it.startsWith(key, ignoreCase = true) }?.drop(key.length)

private fun plainAssText(text: String) = text.replace(ASS_OVERRIDE, "")
        .replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
        .trim()

private fun timeUs(hours: String, minutes: String, seconds: String, millis: Long): Long {
    val totalSeconds = ((hours.toLongOrNull() ?: 0L) * 60 + minutes.toLong()) * 60 + seconds.toLong()
    return totalSeconds * 1_000_000 + millis * 1_000
}
