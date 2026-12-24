package org.videolan.vlc

import android.app.Application
import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.ILibVLC
import org.videolan.libvlc.interfaces.IMedia

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, instrumentedPackages = ["org.videolan.libvlc"], shadows = [SpuFourccsTest.NativeMedia::class])
class SpuFourccsTest {
    @Test
    fun subtitleAddedAfterTheTracksWereRead_hasItsFourcc() {
        val media = Media(mockk<ILibVLC>(relaxed = true), Uri.parse("http://host/hash/0"))
        val player = mockk<MediaPlayer> { every { this@mockk.media } returns media }
        nativeTracks = arrayOf(subtitle(1, 10))
        media.getAllTracks()
        nativeTracks = arrayOf(subtitle(1, 10), subtitle(2, 20))
        assertEquals(mapOf("1" to 10, "2" to 20), player.getSpuFourccs())
    }

    private fun subtitle(id: Int, fourcc: Int) = IMedia.SubtitleTrack("", "", fourcc, id, 0, 0, 0, null, null, null)

    @Implements(Media::class)
    class NativeMedia {
        @Implementation
        fun nativeGetTracks() = nativeTracks

        @Implementation
        fun nativeGetMrl() = "http://host/hash/0"
    }

    companion object {
        private var nativeTracks = emptyArray<IMedia.Track>()
    }
}
