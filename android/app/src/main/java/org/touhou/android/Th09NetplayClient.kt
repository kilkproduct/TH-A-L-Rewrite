package org.touhou.android

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocketFactory

/**
 * Serializer/parser for the upstream `Ritosa2333/th09` `/netplay` WebSocket relay JSON protocol,
 * backed by `RustCore` (`libtouhou_rust.so`).
 */
internal object Th09NetplayProtocol {

    sealed class Incoming {
        data class Room(val code: String, val side: Int) : Incoming()
        data class Prepare(
            val seed: Int,
            val unlocked: Int,
            val difficulty: Int,
            val focus: Int,
        ) : Incoming()
        data object Start : Incoming()
        data class Input(
            val frame: Int,
            val keys: Int,
            val moving: Int,
            val x: Float,
            val y: Float,
        ) : Incoming()
        data class Error(val message: String) : Incoming()
        data object Ended : Incoming()
    }

    fun normalizeRoomCode(raw: String): String =
        RustCore.netplayNormalizeRoomCode(raw)

    fun isValidRoomCode(code: String): Boolean =
        RustCore.netplayIsValidRoomCode(code)

    fun encodeCreate(build: String, unlocked: Int, difficulty: Int, focus: Int): String =
        RustCore.netplayEncodeCreate(build, unlocked, difficulty, focus)

    fun encodeJoin(code: String, build: String, unlocked: Int, difficulty: Int, focus: Int): String =
        RustCore.netplayEncodeJoin(code, build, unlocked, difficulty, focus)

    fun encodeReady(): String =
        RustCore.netplayEncodeReady()

    fun encodeInput(frame: Int, keys: Int, moving: Int, x: Float, y: Float): String =
        RustCore.netplayEncodeInput(frame, keys, moving, x, y)

    fun encodeHash(frame: Int, hashUnsigned: Long): String =
        RustCore.netplayEncodeHash(frame, hashUnsigned)

    fun encodeResult(): String =
        RustCore.netplayEncodeResult()

    fun encodeLeave(): String =
        RustCore.netplayEncodeLeave()

    fun parseIncoming(json: String): Incoming? {
        val raw = RustCore.netplayParseIncomingJson(json) ?: return null
        val obj = JSONObject(raw)
        return when (obj.optString("kind")) {
            "room" -> Incoming.Room(
                code = obj.getString("code"),
                side = obj.getInt("side"),
            )
            "prepare" -> Incoming.Prepare(
                seed = obj.getInt("seed"),
                unlocked = obj.getInt("unlocked"),
                difficulty = obj.getInt("difficulty"),
                focus = obj.getInt("focus"),
            )
            "start" -> Incoming.Start
            "input" -> Incoming.Input(
                frame = obj.getInt("frame"),
                keys = obj.getInt("keys"),
                moving = obj.getInt("moving"),
                x = obj.getDouble("x").toFloat(),
                y = obj.getDouble("y").toFloat(),
            )
            "error" -> Incoming.Error(obj.optString("message", ""))
            "ended" -> Incoming.Ended
            else -> null
        }
    }

    fun webSocketAccept(clientKey: String): String =
        RustCore.netplayWebSocketAccept(clientKey)

    fun normalizeRelayUri(raw: String): URI? =
        RustCore.netplayNormalizeRelayUri(raw)?.let { runCatching { URI(it) }.getOrNull() }
}

/**
 * Native Android RFC 6455 WebSocket client for TH09 online 2P lockstep multiplayer.
 */
internal class Th09NetplayClient(private val listener: Listener) {

    interface Listener {
        fun onStatus(status: String)
        fun onRoomAssigned(code: String, side: Int)
        fun onPrepare(seed: Int, side: Int, unlocked: Int, difficulty: Int, focus: Int)
        fun onStart(side: Int)
        fun onRemoteInput(frame: Int, keys: Int, moving: Int, x: Float, y: Float)
        fun onClosed()
    }

    private val io = Executors.newSingleThreadExecutor()
    private val sendLock = Any()
    private val socketRef = AtomicReference<Socket?>(null)
    private val outputRef = AtomicReference<BufferedOutputStream?>(null)
    private val active = AtomicBoolean(false)
    private val settled = AtomicBoolean(false)
    private val random = SecureRandom()
    @Volatile private var side: Int = 0

    fun isActive(): Boolean = active.get()

    fun connect(
        relayUrl: String,
        roomCode: String,
        buildId: String,
        unlocked: Int,
        difficulty: Int,
        focus: Int,
    ) {
        val uri = Th09NetplayProtocol.normalizeRelayUri(relayUrl)
        if (uri == null) {
            listener.onStatus("Invalid relay URL. Use ws:// or wss://host/netplay.")
            listener.onClosed()
            return
        }
        val normalizedCode = Th09NetplayProtocol.normalizeRoomCode(roomCode)
        if (normalizedCode.isNotEmpty() && !Th09NetplayProtocol.isValidRoomCode(normalizedCode)) {
            listener.onStatus("Room code must be 12 hexadecimal characters (0-9, A-F).")
            listener.onClosed()
            return
        }

        disconnect(notify = false)
        settled.set(false)
        active.set(false)

        io.execute {
            runSession(uri, normalizedCode, buildId, unlocked, difficulty, focus)
        }
    }

    fun sendInput(frame: Int, keys: Int, moving: Int, x: Float, y: Float) {
        if (!active.get()) return
        sendTextAsync(Th09NetplayProtocol.encodeInput(frame, keys, moving, x, y))
    }

    fun sendHash(frame: Int, hashUnsigned: Long) {
        if (!active.get()) return
        sendTextAsync(Th09NetplayProtocol.encodeHash(frame, hashUnsigned))
    }

    fun sendResult() {
        settled.set(true)
        active.set(false)
        sendTextAsync(Th09NetplayProtocol.encodeResult())
    }

    fun disconnect(notify: Boolean = true) {
        if (notify && outputRef.get() != null) {
            runCatching { writeTextFrame(Th09NetplayProtocol.encodeLeave()) }
        }
        active.set(false)
        val sock = socketRef.getAndSet(null)
        outputRef.set(null)
        runCatching { sock?.close() }
    }

    fun shutdown() {
        disconnect(notify = false)
        io.shutdownNow()
    }

    private fun runSession(
        uri: URI,
        roomCode: String,
        buildId: String,
        unlocked: Int,
        difficulty: Int,
        focus: Int,
    ) {
        var socket: Socket? = null
        try {
            listener.onStatus("Connecting to ${uri.host}...")
            val secure = uri.scheme.equals("wss", ignoreCase = true)
            val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
            val raw = Socket()
            raw.connect(InetSocketAddress(uri.host, port), 10_000)
            raw.tcpNoDelay = true
            socket = if (secure) {
                (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, uri.host, port, true)
            } else {
                raw
            }
            socketRef.set(socket)

            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            outputRef.set(output)

            performHandshake(uri, port, secure, input, output)

            val hello = if (roomCode.isEmpty()) {
                Th09NetplayProtocol.encodeCreate(buildId, unlocked, difficulty, focus)
            } else {
                Th09NetplayProtocol.encodeJoin(roomCode, buildId, unlocked, difficulty, focus)
            }
            writeTextFrame(hello)

            readLoop(input)
        } catch (ex: Exception) {
            if (!settled.get()) {
                listener.onStatus("Netplay disconnected: ${ex.message ?: ex.javaClass.simpleName}")
            }
        } finally {
            active.set(false)
            outputRef.set(null)
            socketRef.compareAndSet(socket, null)
            runCatching { socket?.close() }
            listener.onClosed()
        }
    }

    private fun performHandshake(
        uri: URI,
        port: Int,
        secure: Boolean,
        input: BufferedInputStream,
        output: BufferedOutputStream,
    ) {
        val keyBytes = ByteArray(16).also { random.nextBytes(it) }
        val key = Base64.getEncoder().encodeToString(keyBytes)
        val defaultPort = (secure && port == 443) || (!secure && port == 80)
        val hostHeader = if (defaultPort) uri.host else "${uri.host}:$port"
        val originScheme = if (secure) "https" else "http"
        val path = buildString {
            append(uri.rawPath.orEmpty().ifEmpty { "/netplay" })
            if (!uri.rawQuery.isNullOrEmpty()) append('?').append(uri.rawQuery)
        }

        val request = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            append("Origin: ").append(originScheme).append("://").append(hostHeader).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(key).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n\r\n")
        }
        output.write(request.toByteArray(Charsets.US_ASCII))
        output.flush()

        val statusLine = readHttpLine(input) ?: throw IOException("Relay closed during handshake")
        if (!statusLine.contains(" 101 ")) {
            throw IOException("Relay rejected WebSocket upgrade ($statusLine)")
        }
        var acceptHeader: String? = null
        while (true) {
            val line = readHttpLine(input) ?: throw IOException("Truncated handshake headers")
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(0, colon).equals("Sec-WebSocket-Accept", ignoreCase = true)) {
                acceptHeader = line.substring(colon + 1).trim()
            }
        }
        val expected = Th09NetplayProtocol.webSocketAccept(key)
        if (acceptHeader != expected) {
            throw IOException("Invalid WebSocket accept digest")
        }
    }

    private fun readLoop(input: BufferedInputStream) {
        while (true) {
            val b0 = input.read()
            if (b0 < 0) return
            val b1 = input.read()
            if (b1 < 0) return

            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                val hi = readExactByte(input)
                val lo = readExactByte(input)
                len = ((hi shl 8) or lo).toLong()
            } else if (len == 127L) {
                len = 0L
                repeat(8) {
                    len = (len shl 8) or readExactByte(input).toLong()
                }
            }
            if (len < 0 || len > 65_536L) throw IOException("Oversized netplay frame")

            val maskKey = if (masked) ByteArray(4).also { readFully(input, it) } else null
            val payload = ByteArray(len.toInt())
            readFully(input, payload)
            if (maskKey != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
                }
            }

            when (opcode) {
                0x1 -> handleMessage(String(payload, Charsets.UTF_8))
                0x8 -> return
                0x9 -> writeControlFrame(0xA, payload)
                0xA -> {}
                else -> {}
            }
        }
    }

    private fun handleMessage(text: String) {
        when (val msg = Th09NetplayProtocol.parseIncoming(text)) {
            is Th09NetplayProtocol.Incoming.Room -> {
                side = msg.side
                listener.onRoomAssigned(msg.code, msg.side)
                val label = if (msg.side == 0) "1P Left" else "2P Right"
                listener.onStatus("Room ${msg.code} ($label) — waiting for opponent")
            }
            is Th09NetplayProtocol.Incoming.Prepare -> {
                listener.onPrepare(msg.seed, side, msg.unlocked, msg.difficulty, msg.focus)
                writeTextFrame(Th09NetplayProtocol.encodeReady())
            }
            Th09NetplayProtocol.Incoming.Start -> {
                active.set(true)
                val label = if (side == 0) "1P Left" else "2P Right"
                listener.onStatus("Connected ($label)")
                listener.onStart(side)
            }
            is Th09NetplayProtocol.Incoming.Input -> {
                if (!settled.get()) {
                    listener.onRemoteInput(msg.frame, msg.keys, msg.moving, msg.x, msg.y)
                }
            }
            is Th09NetplayProtocol.Incoming.Error -> {
                listener.onStatus("Netplay ended: ${msg.message}")
                disconnect(notify = false)
            }
            Th09NetplayProtocol.Incoming.Ended -> {
                disconnect(notify = false)
            }
            null -> {}
        }
    }

    private fun sendTextAsync(text: String) {
        synchronized(sendLock) {
            runCatching { writeTextFrame(text) }
        }
    }

    private fun writeTextFrame(text: String) {
        writeClientFrame(0x1, text.toByteArray(Charsets.UTF_8))
    }

    private fun writeControlFrame(opcode: Int, payload: ByteArray) {
        writeClientFrame(opcode, payload)
    }

    private fun writeClientFrame(opcode: Int, payload: ByteArray) {
        if (payload.size > 65_535) throw IOException("Netplay payload too large")
        val out = outputRef.get() ?: return
        val mask = ByteArray(4).also { random.nextBytes(it) }
        val encoded = RustCore.netplayEncodeMaskedFrame(opcode, payload, mask)
        synchronized(sendLock) {
            out.write(encoded)
            out.flush()
        }
    }

    private fun readHttpLine(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            if (b == '\n'.code && prev == '\r'.code) {
                val bytes = buf.toByteArray()
                return String(bytes, 0, (bytes.size - 1).coerceAtLeast(0), Charsets.ISO_8859_1)
            }
            buf.write(b)
            prev = b
            if (buf.size() > 8192) throw IOException("HTTP header line too long")
        }
    }

    private fun readExactByte(input: BufferedInputStream): Int {
        val v = input.read()
        if (v < 0) throw EOFException("Unexpected EOF")
        return v
    }

    private fun readFully(input: BufferedInputStream, dest: ByteArray) {
        var offset = 0
        while (offset < dest.size) {
            val read = input.read(dest, offset, dest.size - offset)
            if (read < 0) throw EOFException("Unexpected EOF")
            offset += read
        }
    }
}
