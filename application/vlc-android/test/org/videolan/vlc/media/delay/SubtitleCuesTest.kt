package org.videolan.vlc.media.delay

import org.junit.Assert.assertEquals
import org.junit.Test

class SubtitleCuesTest {
    @Test
    fun parse_srt() {
        val srt = "1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>Hello</i>\r\n{\\an8}there\r\n\r\n" +
                "2\r\n00:00:04,000 --> 00:00:05,000\r\n<i></i>\r\n\r\n" +
                "3\r\n01:02:03,004 --> 01:02:05,000\r\nBye\r\n"
        assertEquals(listOf(SubtitleCue(1_500_000L, "Hello\nthere"), SubtitleCue(3_723_004_000L, "Bye")), parseSubtitleCues(srt))
    }

    @Test
    fun parse_blockText_removesOnlyMarkup() {
        fun text(line: String) = parseSubtitleCues("00:00:01,000 --> 00:00:02,000\n$line").single().text
        assertEquals("<<Bonjour>>", text("<<Bonjour>>"))
        assertEquals("<I love you> <3", text("<I love you> <3"))
        assertEquals("<Hi>", text("<<FONT color=\"#fff\">Hi</font>>"))
        assertEquals("a\nb", text("a<br/>b"))
        assertEquals("Oh my", text("<v.loud Bob Lee><c.red>Oh </c><00:00:01.500><lang en>my</lang></v>"))
    }

    @Test
    fun parse_webVtt() {
        val vtt = """
            WEBVTT

            NOTE a comment

            intro
            00:01.500 --> 00:03.000 line:0 align:start
            <v Bob>Salt &amp; pepper

            01:00:00.000 --> 01:00:01.000
            Bye
        """.trimIndent()
        assertEquals(listOf(SubtitleCue(1_500_000L, "Salt & pepper"), SubtitleCue(3_600_000_000L, "Bye")), parseSubtitleCues(vtt))
    }

    @Test
    fun parse_ass_sortsByStartAndKeepsOnlyDialogueText() {
        val ass = """
            [Script Info]
            ScriptType: v4.00+

            [V4+ Styles]
            Format: Name, Fontname, Fontsize
            Style: Default,Arial,20

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Comment: 0,0:00:00.50,0:00:03.00,Default,,0,0,0,,not shown
            Dialogue: 0,0:00:05.00,0:00:06.00,Default,,0,0,0,,Second
            Dialogue: 0,0:00:01.25,0:00:03.00,Default,,0,0,0,,{\an8}Well,\Nhello, you
            Dialogue: 0,0:00:02.00,0:00:03.00,Default,,0,0,0,,{\p1}m 0 0 l 1 1{\p0}
        """.trimIndent()
        assertEquals(listOf(SubtitleCue(1_250_000L, "Well,\nhello, you"), SubtitleCue(5_000_000L, "Second")), parseSubtitleCues(ass))
    }

    @Test
    fun parse_unrecognisedFormat_returnsNoCues() {
        assertEquals(emptyList<SubtitleCue>(), parseSubtitleCues("{1}{25}MicroDVD"))
    }

    @Test
    fun decode_byteOrderMark_winsOverThePreferredCharset() {
        assertEquals("é", decodeSubtitles(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 0xC3.toByte(), 0xA9.toByte()), "Windows-1251"))
        assertEquals("é", decodeSubtitles(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0xE9.toByte(), 0), "Windows-1251"))
    }

    @Test
    fun decode_validUtf8_winsOverThePreferredCharset() {
        assertEquals("é", decodeSubtitles(byteArrayOf(0xC3.toByte(), 0xA9.toByte()), "Windows-1251"))
    }

    @Test
    fun decode_otherBytes_useThePreferredCharsetElseWindows1252() {
        val bytes = byteArrayOf(0xE9.toByte())
        assertEquals("й", decodeSubtitles(bytes, "Windows-1251"))
        assertEquals("é", decodeSubtitles(bytes, ""))
        assertEquals("é", decodeSubtitles(bytes, "no-such-charset"))
    }
}
