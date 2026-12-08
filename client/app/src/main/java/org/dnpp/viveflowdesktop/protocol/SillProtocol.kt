package org.dnpp.viveflowdesktop.protocol

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.abs

object SillMessageKind {
    const val PARAMETER_SETS = 0
    const val FRAME = 1
    const val WINDOW_LIST = 2
    const val SELECT_SOURCE = 6
    const val VIEWPORT = 9
    const val PING = 10
    const val PONG = 11
    const val CLIENT_STATS = 12
    const val TICK = 13
    const val CURSOR_SHAPE = 14
    const val HOST_SETTINGS = 16
    const val CHANGE_SETTINGS = 17
    const val GOODBYE = 22
    const val HELLO = 23
    const val MAC_POINTER = 26
    const val AUDIO = 43
    const val KEYFRAME_REQUEST = 44
    const val NEXT_DISPLAY = 47
}

data class SillHeader(
    val kind: Int,
    val timestamp: Double,
    val isKeyframe: Boolean,
    val payloadLength: Int,
)

data class ParameterSetsData(
    val nalUnitHeaderLength: Int,
    val annexBBytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParameterSetsData) return false
        return nalUnitHeaderLength == other.nalUnitHeaderLength &&
            annexBBytes.contentEquals(other.annexBBytes)
    }

    override fun hashCode(): Int = 31 * nalUnitHeaderLength + annexBBytes.contentHashCode()
}

data class AudioFormatData(
    val codec: String,
    val sampleRate: Int,
    val channels: Int,
    val framesPerPacket: Int,
    val primingFrames: Int,
    val epoch: Int,
    val cookie: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioFormatData) return false
        return codec == other.codec &&
            sampleRate == other.sampleRate &&
            channels == other.channels &&
            framesPerPacket == other.framesPerPacket &&
            primingFrames == other.primingFrames &&
            epoch == other.epoch &&
            cookie.contentEquals(other.cookie)
    }

    override fun hashCode(): Int {
        var result = codec.hashCode()
        result = 31 * result + sampleRate
        result = 31 * result + channels
        result = 31 * result + framesPerPacket
        result = 31 * result + primingFrames
        result = 31 * result + epoch
        result = 31 * result + cookie.contentHashCode()
        return result
    }
}

data class AudioPacketsData(
    val epoch: Int,
    val seq: Long,
    val segmentStart: Boolean,
    val packets: List<ByteArray>,
)

sealed interface ParsedAudioMessage {
    data class Format(
        val format: AudioFormatData,
    ) : ParsedAudioMessage

    data class Packets(
        val batch: AudioPacketsData,
    ) : ParsedAudioMessage
}

data class WindowListSnapshot(
    val macName: String,
    val desktopDisplays: Int,
    val desktopDisplay: Int,
    val desktopVirtual: Int,
)

data class HostSettingsSnapshot(
    val captureScale: Double,
    val bitrateBps: Int,
    val hasSendAudio: Boolean,
    val sendAudio: Boolean,
    val audioNote: String,
    val softwareEncoder: Boolean,
    val streamWidth: Int,
    val streamHeight: Int,
    val streamFps: Int,
    val onVirtualDisplay: Boolean,
    val linkBehind: Boolean,
    val suggestedBitrateBps: Int?,
)

data class MacPointerEvent(
    val inside: Boolean,
    val x: Float,
    val y: Float,
)

data class GoodbyeMessage(
    val reason: String,
    val message: String,
    val shouldReconnect: Boolean,
)

/**
 * Pure Kotlin wire framing and payload codecs for the Apache-2.0 Sill streaming protocol.
 */
object SillWire {
    const val HEADER_LENGTH = 14
    const val MAX_FRAME_PAYLOAD = 32 * 1024 * 1024
    const val MAX_OTHER_PAYLOAD = 4 * 1024 * 1024

    // Hardware decode limit of VIVE Flow Snapdragon XR1 (OMX.qcom.video.decoder.hevc)
    const val MAX_XR1_DECODER_WIDTH = 4096
    const val MAX_XR1_DECODER_HEIGHT = 2304

    val ALLOWED_BITRATE_BPS =
        intArrayOf(
            4_000_000,
            8_000_000,
            15_000_000,
            25_000_000,
            40_000_000,
            80_000_000,
            150_000_000,
        )
    const val DEFAULT_USB_BITRATE_BPS = 40_000_000

    fun snapBitrateBps(requestedMbps: Int): Int {
        val targetBps = requestedMbps.coerceIn(1, 200) * 1_000_000
        return ALLOWED_BITRATE_BPS.minByOrNull { abs(it - targetBps) } ?: DEFAULT_USB_BITRATE_BPS
    }

    fun readHeader(
        input: DataInputStream,
        scratch14: ByteArray = ByteArray(HEADER_LENGTH),
    ): SillHeader {
        require(scratch14.size >= HEADER_LENGTH)
        input.readFully(scratch14, 0, HEADER_LENGTH)
        return parseHeaderBytes(scratch14)
    }

    fun parseHeaderBytes(
        headerBytes: ByteArray,
        offset: Int = 0,
    ): SillHeader {
        require(headerBytes.size - offset >= HEADER_LENGTH)
        val bb = ByteBuffer.wrap(headerBytes, offset, HEADER_LENGTH).order(ByteOrder.BIG_ENDIAN)
        val kind = bb.get().toInt() and 0xFF
        val timestamp = bb.double
        val isKeyframe = (bb.get().toInt() and 0xFF) == 1
        val payloadLength = bb.int
        return SillHeader(kind, timestamp, isKeyframe, payloadLength)
    }

    fun isValidPayloadLength(
        kind: Int,
        payloadLength: Int,
    ): Boolean {
        val maxLen = if (kind == SillMessageKind.FRAME) MAX_FRAME_PAYLOAD else MAX_OTHER_PAYLOAD
        return payloadLength in 0..maxLen
    }

    fun serializeMessage(
        kind: Int,
        payload: ByteArray = ByteArray(0),
        isKeyframe: Boolean = false,
        timestampSec: Double = System.currentTimeMillis() / 1000.0,
    ): ByteArray {
        val bb = ByteBuffer.allocate(HEADER_LENGTH + payload.size).order(ByteOrder.BIG_ENDIAN)
        bb.put(kind.toByte())
        bb.putDouble(timestampSec)
        bb.put(if (isKeyframe) 1.toByte() else 0.toByte())
        bb.putInt(payload.size)
        if (payload.isNotEmpty()) {
            bb.put(payload)
        }
        return bb.array()
    }

    fun writeMessage(
        output: OutputStream,
        kind: Int,
        payload: ByteArray = ByteArray(0),
        isKeyframe: Boolean = false,
        timestampSec: Double = System.currentTimeMillis() / 1000.0,
    ) {
        val frame = serializeMessage(kind, payload, isKeyframe, timestampSec)
        synchronized(output) {
            output.write(frame)
            output.flush()
        }
    }

    fun parseParameterSets(payload: ByteArray): ParameterSetsData? {
        if (payload.size < 2) return null
        val nalLen = payload[0].toInt() and 0xFF
        val count = payload[1].toInt() and 0xFF
        if (nalLen !in 1..4 || count == 0) return null

        val out = ByteArrayOutputStream(payload.size + count * 4)
        var offset = 2
        for (i in 0 until count) {
            if (offset + 2 > payload.size) return null
            val len =
                ((payload[offset].toInt() and 0xFF) shl 8) or
                    (payload[offset + 1].toInt() and 0xFF)
            offset += 2
            if (len <= 0 || offset + len > payload.size) return null
            out.write(0)
            out.write(0)
            out.write(0)
            out.write(1)
            out.write(payload, offset, len)
            offset += len
        }
        return ParameterSetsData(nalLen, out.toByteArray())
    }

    /**
     * Converts length-prefixed HEVC access unit (hvcC style) to Annex-B over `[0, length)`.
     * When `nalLen == 4`, rewrites each 4-byte length prefix in-place with `00 00 00 01` (zero copy).
     * Returns `(buffer, annexBLength)` or `null` on malformed NAL boundaries.
     */
    fun convertHvccToAnnexB(
        payload: ByteArray,
        length: Int = payload.size,
        nalLen: Int,
    ): Pair<ByteArray, Int>? {
        if (length <= 0 || length > payload.size || nalLen !in 1..4) return null
        if (nalLen == 4) {
            var offset = 0
            while (offset + 4 <= length) {
                val len =
                    ((payload[offset].toInt() and 0xFF) shl 24) or
                        ((payload[offset + 1].toInt() and 0xFF) shl 16) or
                        ((payload[offset + 2].toInt() and 0xFF) shl 8) or
                        (payload[offset + 3].toInt() and 0xFF)
                if (len < 0 || offset + 4 + len > length) return null
                payload[offset] = 0
                payload[offset + 1] = 0
                payload[offset + 2] = 0
                payload[offset + 3] = 1
                offset += 4 + len
            }
            return if (offset == length) (payload to length) else null
        }

        val out = ByteArrayOutputStream(length + 32)
        var offset = 0
        while (offset + nalLen <= length) {
            var len = 0
            for (b in 0 until nalLen) {
                len = (len shl 8) or (payload[offset + b].toInt() and 0xFF)
            }
            offset += nalLen
            if (len < 0 || offset + len > length) return null
            out.write(0)
            out.write(0)
            out.write(0)
            out.write(1)
            out.write(payload, offset, len)
            offset += len
        }
        if (offset != length) return null
        val bytes = out.toByteArray()
        return bytes to bytes.size
    }

    fun buildHelloJson(
        appVersion: String,
        buildNumber: String,
    ): ByteArray =
        MiniJson
            .buildObject {
                put("appVersion", appVersion)
                put("build", buildNumber)
                put("protocol", 1)
                put("device", "HTC VIVE Flow")
                putStringList("audio", listOf("aac-eld"))
            }.toByteArray(Charsets.UTF_8)

    fun buildSelectDesktopJson(): ByteArray =
        MiniJson
            .buildObject {
                putRawObject("desktop", "{}")
            }.toByteArray(Charsets.UTF_8)

    fun buildViewportJson(
        widthPt: Int,
        heightPt: Int,
        targetFps: Int,
    ): ByteArray =
        MiniJson
            .buildObject {
                put("width", widthPt)
                put("height", heightPt)
                put("scale", 1.0)
                put("fps", targetFps.coerceIn(24, 120))
            }.toByteArray(Charsets.UTF_8)

    fun buildClientStatsJson(
        fps: Int,
        frameAgeMs: Int,
        rttMs: Int,
        audioLate: Int? = null,
    ): ByteArray =
        MiniJson
            .buildObject {
                put("fps", fps.coerceAtLeast(0))
                put("frameAgeMs", frameAgeMs)
                put("rttMs", rttMs)
                put("device", "HTC VIVE Flow")
                if (audioLate != null) {
                    put("audioLate", audioLate.coerceAtLeast(0))
                }
            }.toByteArray(Charsets.UTF_8)

    fun buildChangeSettingsJson(
        token: Int,
        bitrateBps: Int? = null,
        captureScale: Int? = null,
        sendAudio: Boolean? = null,
    ): ByteArray =
        MiniJson
            .buildObject {
                put("token", token)
                if (bitrateBps != null) put("bitrate", bitrateBps)
                if (captureScale != null) put("captureScale", captureScale.coerceIn(1, 2))
                if (sendAudio != null) put("sendAudio", sendAudio)
            }.toByteArray(Charsets.UTF_8)

    fun parseMacPointer(payload: ByteArray): MacPointerEvent? {
        val obj = MiniJson.parseObject(String(payload, Charsets.UTF_8)) ?: return null
        val inside = obj.optBoolean("inside", false)
        val x = obj.optDouble("x", -1.0).toFloat()
        val y = obj.optDouble("y", -1.0).toFloat()
        return MacPointerEvent(
            inside = inside && x >= 0f && y >= 0f,
            x = x.coerceIn(0f, 1f),
            y = y.coerceIn(0f, 1f),
        )
    }

    fun parseWindowList(payload: ByteArray): WindowListSnapshot? {
        val obj = MiniJson.parseObject(String(payload, Charsets.UTF_8)) ?: return null
        return WindowListSnapshot(
            macName = obj.optString("macName", ""),
            desktopDisplays = obj.optInt("desktopDisplays", 0),
            desktopDisplay = obj.optInt("desktopDisplay", 0),
            desktopVirtual = obj.optInt("desktopVirtual", 0),
        )
    }

    fun parseHostSettings(payload: ByteArray): HostSettingsSnapshot? {
        val obj = MiniJson.parseObject(String(payload, Charsets.UTF_8)) ?: return null
        val settings = obj.optObj("settings")
        val stream = obj.optObj("stream")
        val link = obj.optObj("link")
        return HostSettingsSnapshot(
            captureScale = settings?.optDouble("captureScale", 2.0) ?: 2.0,
            bitrateBps = settings?.optInt("bitrate", 0) ?: 0,
            hasSendAudio = settings?.has("sendAudio") == true,
            sendAudio = settings?.optBoolean("sendAudio", false) ?: false,
            audioNote = obj.optString("audioNote", ""),
            softwareEncoder = obj.optBoolean("softwareEncoder", false),
            streamWidth = stream?.optInt("width", 0) ?: 0,
            streamHeight = stream?.optInt("height", 0) ?: 0,
            streamFps = stream?.optInt("fps", 0) ?: 0,
            onVirtualDisplay = stream?.optBoolean("onVirtualDisplay", false) ?: false,
            linkBehind = link?.optString("state", "") == "behind",
            suggestedBitrateBps =
                if (link?.has("suggestedBitrate") == true) {
                    link.optInt("suggestedBitrate", 0).takeIf { it > 0 }
                } else {
                    null
                },
        )
    }

    fun parseGoodbye(payload: ByteArray): GoodbyeMessage {
        val raw = String(payload, Charsets.UTF_8)
        val obj =
            MiniJson.parseObject(raw)
                ?: return GoodbyeMessage(reason = "closed", message = "", shouldReconnect = true)
        val reason = obj.optString("reason", "closed")
        val msg = obj.optString("message", "")
        val reconnect =
            if (obj.has("reconnect")) {
                obj.optBoolean("reconnect", false)
            } else {
                // Per Sill Remote.swift: "update", "removed", "pairingRequired", "remoteOff", "internetOff"
                // do not reconnect automatically unless explicitly told reconnect=true.
                when (reason) {
                    "update", "removed", "pairingRequired", "remoteOff", "internetOff" -> false
                    else -> true
                }
            }
        return GoodbyeMessage(reason = reason, message = msg, shouldReconnect = reconnect)
    }

    fun parseAudioMessage(payload: ByteArray): ParsedAudioMessage? {
        if (payload.isEmpty()) return null
        return when (payload[0].toInt() and 0xFF) {
            1 -> {
                val jsonText = String(payload, 1, payload.size - 1, Charsets.UTF_8)
                val obj = MiniJson.parseObject(jsonText) ?: return null
                val cookieB64 = obj.optString("cookie", "").trim()
                val cookie =
                    if (cookieB64.isNotEmpty()) {
                        try {
                            Base64.getMimeDecoder().decode(cookieB64)
                        } catch (_: IllegalArgumentException) {
                            ByteArray(0)
                        }
                    } else {
                        ByteArray(0)
                    }
                ParsedAudioMessage.Format(
                    AudioFormatData(
                        codec = obj.optString("codec", ""),
                        sampleRate = obj.optInt("sampleRate", 48000),
                        channels = obj.optInt("channels", 2),
                        framesPerPacket = obj.optInt("framesPerPacket", 480),
                        primingFrames = obj.optInt("primingFrames", 240),
                        epoch = obj.optInt("epoch", 0),
                        cookie = cookie,
                    ),
                )
            }
            2 -> {
                if (payload.size < 9) return null
                val bb = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
                bb.position(1)
                val epoch = bb.short.toInt() and 0xFFFF
                val seq = bb.int.toLong() and 0xFFFFFFFFL
                val flags = bb.get().toInt() and 0xFF
                val count = bb.get().toInt() and 0xFF
                if (count <= 0) return null
                val packets = ArrayList<ByteArray>(count)
                for (i in 0 until count) {
                    if (bb.remaining() < 2) return null
                    val len = bb.short.toInt() and 0xFFFF
                    if (bb.remaining() < len) return null
                    val pkt = ByteArray(len)
                    bb.get(pkt)
                    packets.add(pkt)
                }
                ParsedAudioMessage.Packets(
                    AudioPacketsData(
                        epoch = epoch,
                        seq = seq,
                        segmentStart = (flags and 1) != 0,
                        packets = packets,
                    ),
                )
            }
            else -> null
        }
    }
}
