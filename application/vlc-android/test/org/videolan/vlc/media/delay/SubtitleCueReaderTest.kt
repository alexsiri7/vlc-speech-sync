package org.videolan.vlc.media.delay

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.videolan.libvlc.MediaPlayer
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

private const val HELLO = "00:00:01,000 --> 00:00:02,000\nHello\n\n"

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SubtitleCueReaderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun read(uri: Uri, userAgent: String? = null) = runBlocking { readSubtitleCues(ApplicationProvider.getApplicationContext(), uri, "", userAgent) }

    private fun read(file: File) = read(Uri.fromFile(file))

    /** Read from a server that answers once, then closes the connection, and collect the headers it got. */
    private fun download(status: String, announcedLength: Int, headers: MutableList<String> = mutableListOf()) =
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                val answer = thread {
                    server.accept().use { socket ->
                        val request = socket.getInputStream().bufferedReader()
                        headers += generateSequence { request.readLine()?.ifEmpty { null } }
                        socket.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: $announcedLength\r\n\r\n$HELLO".toByteArray())
                    }
                }
                read(Uri.parse("http://bob:p%40ss@127.0.0.1:${server.localPort}/a.srt"), "MyAgent/1").also { answer.join() }
            }

    @Test
    fun localFile_givesItsCuesOnlyWhenReadWhole() {
        val file = folder.newFile("a.srt").apply { writeText(HELLO) }
        assertEquals(listOf(SubtitleCue(1_000_000L, "Hello")), read(file))
        file.appendBytes(ByteArray(10 * 1024 * 1024))
        assertNull(read(file))
        file.delete()
        assertNull(read(file))
    }

    @Test
    fun httpFile_givesItsCuesOnlyWhenReceivedWhole() {
        val headers = mutableListOf<String>()
        assertEquals(listOf(SubtitleCue(1_000_000L, "Hello")), download("200 OK", HELLO.length, headers))
        assertEquals(listOf("Authorization: Basic Ym9iOnBAc3M=", "User-Agent: MyAgent/1"), headers.filter { it.startsWith("Auth") || it.startsWith("User") }.sorted())
        assertNull(download("200 OK", HELLO.length * 2))
        assertNull(download("404 Not Found", HELLO.length))
    }

    @Test
    fun httpFile_withAnInvalidUserAgent_isNotRead() {
        assertNull(read(Uri.parse("http://127.0.0.1/a.srt"), "Agent\u00e9"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun libVlcCopy_isReadOnlyWhenFinished() = runTest {
        val copy = folder.newFile().apply { writeText(HELLO) }
        assertArrayEquals(HELLO.toByteArray(), readFinishedCopy(copy, CompletableDeferred(MediaPlayer.Event.EndReached)))
        assertNull(readFinishedCopy(copy, CompletableDeferred(MediaPlayer.Event.EncounteredError)))
        assertNull(readFinishedCopy(copy, CompletableDeferred()))
        copy.appendBytes(ByteArray(10 * 1024 * 1024))
        assertNull(readFinishedCopy(copy, CompletableDeferred()))
        assertNull(readFinishedCopy(copy, CompletableDeferred(MediaPlayer.Event.EndReached)))
    }
}
