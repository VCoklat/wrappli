package net.wzmn.wrappli.manager

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * The little of RFC 6455 a push connection needs, over TLS: text messages both ways, pings
 * answered, close. Not a general WebSocket client (no extensions, no binary messages); a
 * library for this would be the only one in the manager besides Compose.
 */
class TinyWebSocket private constructor(private val socket: SSLSocket) {
    private val input = DataInputStream(socket.inputStream.buffered())
    private val output: OutputStream = socket.outputStream
    private val random = SecureRandom()

    /** When the other side last sent anything, its own pings too: the connection lived then. */
    @Volatile var heardAt = System.currentTimeMillis()
        private set

    /** The next text message; null when the server closed. [soTimeoutMs] 0 = wait forever. */
    fun receive(soTimeoutMs: Int): String? {
        socket.soTimeout = soTimeoutMs
        val text = ByteArrayOutputStream()
        while (true) {
            val b0 = input.readUnsignedByte()
            heardAt = System.currentTimeMillis()
            val b1 = input.readUnsignedByte()
            val fin = b0 and 0x80 != 0
            val opcode = b0 and 0x0f
            var len = (b1 and 0x7f).toLong()
            if (len == 126L) len = input.readUnsignedShort().toLong()
            else if (len == 127L) len = input.readLong()
            if (len > MAX_MESSAGE) throw IOException("message too large")
            val mask = if (b1 and 0x80 != 0) ByteArray(4).also(input::readFully) else null
            val payload = ByteArray(len.toInt()).also(input::readFully)
            if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            when (opcode) {
                0x0, 0x1 -> { text.write(payload); if (fin) return text.toString(Charsets.UTF_8.name()) }
                0x8 -> return null
                0x9 -> send(0xA, payload)
                else -> Unit // pong, binary: ignored
            }
        }
    }

    fun send(text: String) = send(0x1, text.toByteArray())

    @Synchronized private fun send(opcode: Int, payload: ByteArray) {
        val frame = ByteArrayOutputStream()
        frame.write(0x80 or opcode)
        when {
            payload.size < 126 -> frame.write(0x80 or payload.size)
            payload.size < 65536 -> { frame.write(0x80 or 126); frame.write(payload.size shr 8); frame.write(payload.size and 0xff) }
            else -> { frame.write(0x80 or 127); for (i in 7 downTo 0) frame.write(((payload.size.toLong() shr (8 * i)) and 0xff).toInt()) }
        }
        val mask = ByteArray(4).also(random::nextBytes)
        frame.write(mask)
        frame.write(ByteArray(payload.size) { i -> (payload[i].toInt() xor mask[i % 4].toInt()).toByte() })
        output.write(frame.toByteArray())
        output.flush()
    }

    fun close() {
        runCatching { send(0x8, ByteArray(0)) }
        runCatching { socket.close() }
    }

    companion object {
        private const val MAX_MESSAGE = 1L shl 20

        fun connect(url: String, protocol: String? = null, timeoutMs: Int = 15_000): TinyWebSocket {
            val uri = URI(url)
            require(uri.scheme == "wss")
            val host = uri.host
            val port = if (uri.port != -1) uri.port else 443
            val socket = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.soTimeout = timeoutMs
            socket.startHandshake()
            // The handshake only sees that somebody trusted signed the certificate, not for whom: another site's would do.
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, socket.session)) {
                runCatching { socket.close() }
                throw SSLPeerUnverifiedException("the certificate is not for $host")
            }
            val key = Base64.getEncoder().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })
            val path = (uri.rawPath ?: "").ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
            val request = buildString {
                append("GET $path HTTP/1.1\r\nHost: $host\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n")
                append("Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n")
                protocol?.let { append("Sec-WebSocket-Protocol: $it\r\n") }
                append("\r\n")
            }
            socket.outputStream.write(request.toByteArray())
            socket.outputStream.flush()
            // The answer's head, byte by byte (the frames that follow must stay unread).
            val head = StringBuilder()
            val raw = socket.inputStream
            while (!head.endsWith("\r\n\r\n")) {
                val c = raw.read()
                if (c < 0) throw EOFException("connection closed during the handshake")
                head.append(c.toChar())
                if (head.length > 16384) throw IOException("handshake too long")
            }
            if (!head.startsWith("HTTP/1.1 101")) throw IOException("handshake refused: ${head.lineSequence().first()}")
            return TinyWebSocket(socket)
        }
    }
}
