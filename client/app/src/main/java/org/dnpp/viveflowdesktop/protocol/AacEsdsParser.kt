package org.dnpp.viveflowdesktop.protocol

/**
 * Extracts raw AAC-ELD AudioSpecificConfig (csd-0) from Apple AudioToolbox's MP4 ES_Descriptor
 * magic cookie, or synthesizes a compliant AOT=39 config when no cookie is provided.
 *
 * Pure Kotlin (zero Android SDK dependencies) for deterministic JVM unit testing.
 */
object AacEsdsParser {
    fun extractAudioSpecificConfig(
        cookie: ByteArray,
        sampleRate: Int,
        channels: Int,
        framesPerPacket: Int,
    ): ByteArray {
        if (cookie.isNotEmpty()) {
            // Raw AudioSpecificConfig for AAC-ELD (AOT=39) starts with 0xF8
            if (cookie.size in 2..8 && (cookie[0].toInt() and 0xFF) == 0xF8) {
                return cookie.copyOf()
            }
            val extracted = findEsdsDecoderSpecificInfo(cookie)
            if (extracted != null && extracted.size >= 2) {
                return extracted
            }
            if (cookie.size in 2..8) {
                return cookie.copyOf()
            }
        }
        return synthesizeAacEldAsc(sampleRate, channels, framesPerPacket)
    }

    fun synthesizeAacEldAsc(
        sampleRate: Int,
        channels: Int,
        framesPerPacket: Int,
    ): ByteArray {
        val srIdx =
            when (sampleRate) {
                96000 -> 0
                88200 -> 1
                64000 -> 2
                48000 -> 3
                44100 -> 4
                32000 -> 5
                24000 -> 6
                22050 -> 7
                16000 -> 8
                else -> 3
            }
        val safeCh = channels.coerceIn(1, 2)
        val frameLenFlag = if (framesPerPacket == 480) 1 else 0
        // 11 bits AOT=39 (escape 31=11111 + ext 7=000111 -> 32+7=39)
        // | 4 bits srIdx | 4 bits channels | 1 bit frameLenFlag | 12 bits zero padding
        val bits: Int =
            (0x1F shl 27) or
                (7 shl 21) or
                ((srIdx and 0xF) shl 17) or
                ((safeCh and 0xF) shl 13) or
                (frameLenFlag shl 12)
        return byteArrayOf(
            ((bits ushr 24) and 0xFF).toByte(),
            ((bits ushr 16) and 0xFF).toByte(),
            ((bits ushr 8) and 0xFF).toByte(),
            (bits and 0xFF).toByte(),
        )
    }

    fun findEsdsDecoderSpecificInfo(data: ByteArray): ByteArray? {
        var pos = 0
        // Skip optional 4-byte MP4 FullBox version/flags prefix before ES_Descriptor tag 0x03
        if (data.size > 4 && data[0].toInt() == 0 && (data[4].toInt() and 0xFF) == 0x03) {
            pos = 4
        }

        while (pos < data.size) {
            val tag = data[pos++].toInt() and 0xFF
            val lenPair = readDescriptorLength(data, pos) ?: return null
            val len = lenPair.first
            pos = lenPair.second
            when (tag) {
                0x03 -> {
                    // ES_Descriptor: ES_ID(2) + flags(1) + optional fields
                    if (pos + 3 > data.size) return null
                    val flags = data[pos + 2].toInt() and 0xFF
                    pos += 3
                    if ((flags and 0x80) != 0) pos += 2
                    if ((flags and 0x40) != 0) {
                        if (pos >= data.size) return null
                        pos += 1 + (data[pos].toInt() and 0xFF)
                    }
                    if ((flags and 0x20) != 0) pos += 2
                }
                0x04 -> {
                    // DecoderConfigDescriptor: 13 fixed header bytes before nested 0x05
                    if (pos + 13 > data.size) return null
                    pos += 13
                }
                0x05 -> {
                    // DecoderSpecificInfo = raw AudioSpecificConfig
                    if (len <= 0 || pos + len > data.size) return null
                    return data.copyOfRange(pos, pos + len)
                }
                else -> {
                    if (len < 0 || pos + len > data.size) return null
                    pos += len
                }
            }
        }
        return null
    }

    private fun readDescriptorLength(
        data: ByteArray,
        start: Int,
    ): Pair<Int, Int>? {
        var p = start
        var len = 0
        for (i in 0 until 4) {
            if (p >= data.size) return null
            val b = data[p++].toInt() and 0xFF
            len = (len shl 7) or (b and 0x7F)
            if ((b and 0x80) == 0) return len to p
        }
        return len to p
    }
}
