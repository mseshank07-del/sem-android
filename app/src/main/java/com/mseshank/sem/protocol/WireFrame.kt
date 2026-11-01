package com.mseshank.sem.protocol

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64
import java.util.Locale
import java.util.zip.CRC32

sealed interface FrameEvent {
    data class Message(val text: String) : FrameEvent
    data class Rejected(val reason: String) : FrameEvent
}

/** Each line is SEM1|crc32-hex|base64(UTF-8 JSON)\n; any notification may split the line. */
object WireFrame {
    const val MAX_PAYLOAD = 16_384
    const val MAX_LINE = 22_000
    fun encode(text: String): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_PAYLOAD)
        val crc = CRC32().apply { update(bytes) }.value
        return "SEM1|${String.format(Locale.ROOT, "%08x", crc)}|${Base64.getEncoder().encodeToString(bytes)}\n".toByteArray(Charsets.US_ASCII)
    }

    fun decode(line: ByteArray): String {
        val parts = String(line, Charsets.US_ASCII).split('|')
        require(parts.size == 3 && parts[0] == "SEM1") { "Unsupported frame header" }
        require(parts[1].matches(Regex("[0-9a-fA-F]{8}"))) { "Invalid checksum field" }
        val payload = Base64.getDecoder().decode(parts[2])
        require(payload.size <= MAX_PAYLOAD) { "Payload too large" }
        require(CRC32().apply { update(payload) }.value == parts[1].toLong(16)) { "Checksum mismatch" }
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(payload)).toString()
    }
}

/** Bounded buffer and inactivity timeout prevent a broken sender retaining memory indefinitely. */
class FrameAssembler(private val timeoutMs: Long = 5_000) {
    private val buffer = ByteArrayOutputStream()
    private var discarding = false
    private var lastByteAt = 0L

    fun feed(bytes: ByteArray, nowMs: Long): List<FrameEvent> = buildList {
        expire(nowMs)?.let(::add)
        bytes.forEach { byte ->
            lastByteAt = nowMs
            if (byte == '\n'.code.toByte()) {
                if (!discarding && buffer.size() > 0) {
                    add(try { FrameEvent.Message(WireFrame.decode(buffer.toByteArray())) }
                    catch (error: Exception) { FrameEvent.Rejected(error.message ?: "Invalid frame") })
                }
                buffer.reset(); discarding = false
            } else if (!discarding) {
                if (buffer.size() >= WireFrame.MAX_LINE) {
                    buffer.reset(); discarding = true; add(FrameEvent.Rejected("Frame exceeded size limit"))
                } else buffer.write(byte.toInt())
            }
        }
    }

    fun expire(nowMs: Long): FrameEvent.Rejected? {
        if ((buffer.size() > 0 || discarding) && nowMs - lastByteAt >= timeoutMs) {
            reset()
            return FrameEvent.Rejected("Partial frame timed out; waiting for a new frame")
        }
        return null
    }

    fun reset() { buffer.reset(); discarding = false; lastByteAt = 0 }
}
