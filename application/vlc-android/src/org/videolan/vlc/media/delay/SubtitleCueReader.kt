/*
 * ************************************************************************
 *  SubtitleCueReader.kt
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

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.videolan.libvlc.FactoryManager
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMediaFactory
import org.videolan.resources.VLCInstance
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

private const val MAX_SUBTITLE_BYTES = 10 * 1024 * 1024
private const val FETCH_TIMEOUT_MS = 15_000L
private const val COPY_POLL_MS = 50L

/**
 * Read the cues of the subtitle file at [uri].
 *
 * A file on a network share (SMB, FTP, NFS...) can come back cut short: libvlc reports a connection lost midway as the end of the file.
 *
 * @param preferredCharset the user's subtitle encoding, see [decodeSubtitles]
 * @param httpUserAgent the user agent set for playback, if any
 * @return null when the format is not supported or the file cannot be read
 */
internal suspend fun readSubtitleCues(context: Context, uri: Uri, preferredCharset: String?, httpUserAgent: String?): List<SubtitleCue>? = withContext(Dispatchers.IO) {
    try {
        val bytes = when (uri.scheme?.lowercase()) {
            "file" -> uri.path?.let { readFile(File(it)) }
            "fd" -> uri.host?.toIntOrNull()?.let { readDescriptor(it) }
            "http", "https" -> download(uri, httpUserAgent)
            else -> readWithLibVlc(context, uri)
        }
        bytes?.let { parseSubtitleCues(decodeSubtitles(it, preferredCharset)) }?.takeIf { it.isNotEmpty() }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        // OkHttp refuses the address or the user agent
        null
    }
}

private fun readFile(file: File) = file.inputStream().use { stream ->
    readCapped { chunk, _ -> stream.read(chunk) }
}

/** A duplicate descriptor shares its file offset with libvlc's, so only positional reads are safe. */
private fun readDescriptor(fd: Int) = ParcelFileDescriptor.fromFd(fd).use { duplicate ->
    val channel = FileInputStream(duplicate.fileDescriptor).channel
    readCapped { chunk, position -> channel.read(ByteBuffer.wrap(chunk), position) }
}

/**
 * Unlike libvlc, OkHttp fails when the connection is lost before the end of the file.
 *
 * The only login it can send is the one in the address, not one that libvlc saved.
 */
private fun download(uri: Uri, userAgent: String?): ByteArray? {
    val request = Request.Builder().url(uri.toString()).apply { userAgent?.let { header("User-Agent", it) } }.build()
    val url = request.url
    val authorized = if (url.username.isEmpty()) request
    else request.newBuilder().header("Authorization", Credentials.basic(url.username, url.password, Charsets.UTF_8)).build()
    val client = OkHttpClient.Builder().callTimeout(FETCH_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
    return client.newCall(authorized).execute().use { response ->
        val stream = response.body?.byteStream()
        if (response.isSuccessful && stream != null) readCapped { chunk, _ -> stream.read(chunk) } else null
    }
}

/** Copy the file with libvlc, so that every share playback can open is read, with the same credentials. */
private suspend fun readWithLibVlc(context: Context, uri: Uri): ByteArray? {
    val copy = File.createTempFile("subtitles", null, context.cacheDir)
    val media = (FactoryManager.getFactory(IMediaFactory.factoryId) as IMediaFactory).getFromUri(VLCInstance.getInstance(context), uri)
    media.addOption(":demux=dump")
    media.addOption(":demuxdump-file=${copy.path}")
    media.addOption(":no-sub-autodetect-file")
    val player = MediaPlayer(media)
    media.release()
    try {
        val lastEvent = CompletableDeferred<Int>()
        player.setEventListener {
            if (it.type == MediaPlayer.Event.EndReached || it.type == MediaPlayer.Event.EncounteredError) lastEvent.complete(it.type)
        }
        player.play()
        return readFinishedCopy(copy, lastEvent)
    } finally {
        player.setEventListener(null)
        player.release()
        copy.delete()
    }
}

/**
 * Wait for the player's [lastEvent], then read the [copy] it made.
 *
 * @return null when the copy failed, takes too long or is over [MAX_SUBTITLE_BYTES]
 */
internal suspend fun readFinishedCopy(copy: File, lastEvent: Deferred<Int>): ByteArray? {
    withTimeoutOrNull(FETCH_TIMEOUT_MS) {
        while (!lastEvent.isCompleted && copy.length() <= MAX_SUBTITLE_BYTES) delay(COPY_POLL_MS)
    }
    return if (lastEvent.isCompleted && lastEvent.await() == MediaPlayer.Event.EndReached) readFile(copy) else null
}

/**
 * Collect what [read] puts in the chunk, given the position reached so far, until it returns a negative count.
 *
 * @return null when there are more than [MAX_SUBTITLE_BYTES]
 */
private inline fun readCapped(read: (chunk: ByteArray, position: Long) -> Int): ByteArray? {
    val bytes = ByteArrayOutputStream()
    val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
    while (bytes.size() <= MAX_SUBTITLE_BYTES) {
        val count = read(chunk, bytes.size().toLong())
        if (count < 0) return bytes.toByteArray()
        bytes.write(chunk, 0, count)
    }
    return null
}
