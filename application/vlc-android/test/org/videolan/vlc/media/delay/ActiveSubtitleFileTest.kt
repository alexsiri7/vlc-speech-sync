package org.videolan.vlc.media.delay

import org.junit.Assert.assertEquals
import org.junit.Test

class ActiveSubtitleFileTest {
    /** Text tracks with the given names after libvlc's "Disable" entry, with their position as id. */
    private fun tracks(vararg names: String) = listOf(SubtitleTrack("-1", "Disable", null)) + names.mapIndexed { index, name -> SubtitleTrack("${index + 1}", name, "subt") }

    /** Undescribed tracks with the given codecs after libvlc's "Disable" entry. */
    private fun codecs(vararg codecs: String?) = tracks(*codecs.indices.map { "Track ${it + 1}" }.toTypedArray()).mapIndexed { index, track -> track.copy(codec = codecs.getOrNull(index - 1)) }

    private fun assertFiles(expected: List<String?>, tracks: List<SubtitleTrack>, files: List<String>) =
            assertEquals(expected, tracks.map { activeSubtitleFile(tracks, it.id, files) })

    @Test
    fun embeddedTracksComeBeforeTheFiles() {
        assertFiles(listOf(null, null, null, "a.srt", "b.ass"), tracks("Track 1", "Signs - [English]", "Track 3 - [English]", "Track 4"), listOf("a.srt", "b.ass"))
    }

    @Test
    fun closedCaptions_areNotTheFiles() {
        assertFiles(listOf(null, null, "a.srt", null, null, "b.srt"),
                tracks("Track 1", "Track 2 - [French]", "Closed captions 1", "Closed captions 2", "Track 5"), listOf("a.srt", "b.srt"))
    }

    @Test
    fun hlsSubtitlesListedAfterTheFile_areNotTheFile() {
        assertFiles(listOf(null, "a.srt", null), tracks("Track 1", "subs subtitle_0"), listOf("a.srt"))
    }

    @Test
    fun moreFilesThanTracks_isAmbiguous() {
        assertFiles(listOf(null, null), tracks("Track 1"), listOf("a.srt", "b.srt"))
    }

    @Test
    fun fileThatMayHaveSeveralTracks_makesEarlierFilesAmbiguous() {
        for (file in listOf("http://host/b.MKS?t=1", "http://host/b", "fd://57")) {
            assertFiles(listOf(null, null, null, file, "c.srt"), tracks("Track 1", "Track 2", "Track 3", "Track 4"), listOf("a.srt", file, "c.srt"))
        }
    }

    @Test
    fun pictureTracksListedAfterTheFile_areNotTheFile() {
        assertFiles(listOf(null, "a.ass", null, null), codecs("ssa ", "spu ", "bdpg"), listOf("a.ass"))
        assertFiles(listOf(null, null, null, "a.vtt"), codecs("ssa ", "spu ", "wvtt"), listOf("a.vtt"))
    }

    @Test
    fun fourcc_startsAtTheLowestByte() = assertEquals("ssa ", fourccToString(0x20617373))

    @Test
    fun trackWithoutCodec_isEmbedded() {
        assertFiles(listOf(null, "a.srt", null, null), codecs("subt", null, null), listOf("a.srt"))
        assertFiles(listOf(null, null, null, "a.srt"), codecs("subt", null, "subt"), listOf("a.srt"))
    }

    @Test
    fun vobSubFile_doesNotHideTheTextFiles() {
        assertFiles(listOf(null, null, "a.srt", null, null, "b.srt"), codecs("subt", "subt", "spu ", "spu ", "subt"), listOf("a.srt", "m.idx", "b.srt"))
    }

    @Test
    fun fileWithAnotherCodec_doesNotHideTheTextFiles() {
        for ((other, codec) in listOf("m.ttml" to "TTML", "m.tt" to "TTML", "m.dfxp" to "TTML", "m.scc" to "c608")) {
            assertFiles(listOf(null, "a.srt", null, "b.vtt"), codecs("subt", codec, "wvtt"), listOf("a.srt", other, "b.vtt"))
            assertFiles(listOf(null, null, "a.ass"), codecs(codec, "ssa "), listOf(other, "a.ass"))
            assertFiles(listOf(null, "a.srt", null), codecs("subt", codec), listOf("a.srt", other))
        }
    }

    @Test
    fun stlFile_isMatchedWhetherEbuOrText() {
        for (codec in listOf("STL ", "subt")) {
            assertFiles(listOf(null, "a.srt", "m.stl", "b.vtt"), codecs("subt", codec, "wvtt"), listOf("a.srt", "m.stl", "b.vtt"))
            assertFiles(listOf(null, null, "m.stl", "a.ass"), codecs("subt", codec, "ssa "), listOf("m.stl", "a.ass"))
        }
        assertFiles(listOf(null, null, "a.srt", "ebu.stl", "text.stl"), codecs("subt", "subt", "STL ", "subt"), listOf("a.srt", "ebu.stl", "text.stl"))
    }
}
