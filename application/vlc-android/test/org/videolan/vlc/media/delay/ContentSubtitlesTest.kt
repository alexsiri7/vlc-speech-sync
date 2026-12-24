package org.videolan.vlc.media.delay

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment
import org.videolan.resources.AppContextProvider
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ContentSubtitlesTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun setUp() {
        AppContextProvider.init(ApplicationProvider.getApplicationContext())
        // The storage permission check needs one
        ShadowEnvironment.addExternalDir("sdcard")
    }

    @Test
    fun contentUri_becomesItsDescriptor_openUntilClosed() {
        SubtitleProvider.file = folder.newFile("a.srt")
        Robolectric.buildContentProvider(SubtitleProvider::class.java).create(ProviderInfo().apply { authority = "other.app" })
        val subtitles = ContentSubtitles()
        val location = subtitles.open(Uri.parse("content://other.app/1"))
        assertEquals("fd://${SubtitleProvider.opened.fd}", location.toString())
        assertTrue(SubtitleProvider.opened.fileDescriptor.valid())
        subtitles.close()
        assertFalse(SubtitleProvider.opened.fileDescriptor.valid())
    }

    class SubtitleProvider : ContentProvider() {
        override fun openFile(uri: Uri, mode: String) = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also { opened = it }

        override fun onCreate() = true
        override fun getType(uri: Uri) = null
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?) = null
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0

        companion object {
            lateinit var file: File
            lateinit var opened: ParcelFileDescriptor
        }
    }
}
