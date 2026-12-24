/*
 * ************************************************************************
 *  StreamServer.kt
 * *************************************************************************
 * Copyright © 2026 VLC authors and VideoLAN
 *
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
 */

package org.videolan.vlc.sync

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import kotlin.concurrent.thread

/** Serves [files] by path over HTTP on the device, without support for ranges. */
class StreamServer(private val files: Map<String, ByteArray>) : Closeable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

    /** Path of which every new request is refused. Responses already under way continue. */
    @Volatile
    var refusedPath: String? = null

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    return@thread
                }
                thread(isDaemon = true) { runCatching { client.use(::answer) } }
            }
        }
    }

    fun url(path: String) = "http://127.0.0.1:${socket.localPort}$path"

    override fun close() = socket.close()

    private fun answer(client: Socket) {
        val request = client.getInputStream().bufferedReader()
        val (method, path) = request.readLine().split(" ")
        while (!request.readLine().isNullOrEmpty()) Unit
        val out = client.getOutputStream()
        val body = files[path]
        if (body == null || path == refusedPath) {
            val status = if (body == null) "404 Not Found" else "410 Gone"
            out.write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nAccept-Ranges: none\r\nConnection: close\r\n\r\n".toByteArray())
        if (method != "HEAD") out.write(body)
    }
}
