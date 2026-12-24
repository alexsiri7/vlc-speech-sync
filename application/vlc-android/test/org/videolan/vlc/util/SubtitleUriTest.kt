package org.videolan.vlc.util

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.videolan.resources.AppContextProvider

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SubtitleUriTest {
    @Before
    fun setUp() = AppContextProvider.init(ApplicationProvider.getApplicationContext())

    @Test
    fun uri_isKept_andPathBecomesAFileUri() {
        for (uri in listOf("http://bob:pw@host/a%20b.srt?t=1", "file:///sdcard/a.srt", "content://other.app/1")) assertEquals(Uri.parse(uri), FileUtils.getSubtitleUri(uri))
        assertEquals(Uri.parse("file:///sdcard/a%3A%20b%23.srt"), FileUtils.getSubtitleUri("/sdcard/a: b#.srt"))
    }
}
