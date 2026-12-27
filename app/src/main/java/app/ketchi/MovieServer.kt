package app.ketchi

import android.net.Uri
import android.util.Log
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Hands the partner's movie to VLC, which reads files and web addresses but no Kotlin code. Only
 * this phone can reach it, and only with the secret address. (A file made with Android's
 * openProxyFileDescriptor looks simpler, but if the app is killed during a read, the phone can't
 * start it again until it is restarted.)
 */
class MovieServer(private val size: Long, private val read: (Long) -> ByteArray?) {
    private val socket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    private val secret = UUID.randomUUID().toString()
    val address: Uri = Uri.parse("http://127.0.0.1:${socket.localPort}/$secret")

    @Volatile
    private var client: Socket? = null

    init {
        thread(name = "movie server") {
            try {
                while (true) {
                    val new = socket.accept()
                    new.soTimeout = 10_000 // for a visitor who never asks anything
                    thread(name = "movie to VLC") { new.use(::answer) }
                }
            } catch (_: IOException) {
                // closed
            }
        }
    }

    fun close() {
        socket.close()
        client?.close()
    }

    private fun answer(client: Socket) = try {
        val request = client.getInputStream().bufferedReader()
        val asked = request.readLine().orEmpty().split(" ")
        val headers = generateSequence { request.readLine()?.ifEmpty { null } }.toList()
        val out = client.getOutputStream()
        val from = headers.firstNotNullOfOrNull { RANGE.find(it) }?.groupValues?.get(1)?.toLongOrNull()
        val fromVlc = asked.getOrNull(1) == "/$secret"
        if (fromVlc) {
            this.client?.close() // VLC has jumped to another place
            this.client = client
        }
        if (!fromVlc) {
            out.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n".toByteArray())
        } else if (from != null && from >= size) {
            out.write("HTTP/1.1 416 Too Far\r\nContent-Range: bytes */$size\r\nConnection: close\r\n\r\n".toByteArray())
        } else {
            var at = from ?: 0
            val status = if (from == null) "200 OK" else "206 Partial Content\r\nContent-Range: bytes $at-${size - 1}/$size"
            out.write(
                ("HTTP/1.1 $status\r\nContent-Length: ${size - at}\r\nAccept-Ranges: bytes\r\n" +
                    "Content-Type: application/octet-stream\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            if (BuildConfig.DEBUG) Log.i("KetChiMovie", "VLC reads from $at of $size")
            while (asked[0] == "GET" && at < size && !client.isClosed) {
                val part = read(at) ?: continue
                out.write(part)
                at += part.size
            }
        }
        out.flush()
    } catch (_: IOException) {
        // VLC hung up, or the movie is over.
    }

    private companion object {
        val RANGE = Regex("^range: *bytes=(\\d+)-", RegexOption.IGNORE_CASE)
    }
}
