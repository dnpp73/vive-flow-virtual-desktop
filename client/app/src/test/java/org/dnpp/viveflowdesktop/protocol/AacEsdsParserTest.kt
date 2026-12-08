package org.dnpp.viveflowdesktop.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals

class AacEsdsParserTest {
    @Test
    fun extractsRawAacEldConfigFromApple41ByteEsdsMagicCookie() {
        // Real 41-byte MP4 ES_Descriptor emitted by macOS AudioToolbox for 48kHz stereo AAC-ELD
        val appleCookie =
            byteArrayOf(
                0x03,
                0x80.toByte(),
                0x80.toByte(),
                0x80.toByte(),
                0x24,
                0x00,
                0x00,
                0x00,
                0x04,
                0x80.toByte(),
                0x80.toByte(),
                0x80.toByte(),
                0x16,
                0x40,
                0x15,
                0x00,
                0x18,
                0x00,
                0x00,
                0x01,
                0xF4.toByte(),
                0x00,
                0x00,
                0x01,
                0xF4.toByte(),
                0x00,
                0x05,
                0x80.toByte(),
                0x80.toByte(),
                0x80.toByte(),
                0x04,
                0xF8.toByte(),
                0xE6.toByte(),
                0x50,
                0x00,
                0x06,
                0x80.toByte(),
                0x80.toByte(),
                0x80.toByte(),
                0x01,
                0x02,
            )

        val asc =
            AacEsdsParser.extractAudioSpecificConfig(
                cookie = appleCookie,
                sampleRate = 48000,
                channels = 2,
                framesPerPacket = 480,
            )
        assertContentEquals(
            byteArrayOf(0xF8.toByte(), 0xE6.toByte(), 0x50, 0x00),
            asc,
        )
    }

    @Test
    fun synthesizesFallbackAacEldAscWhenCookieEmpty() {
        val asc =
            AacEsdsParser.extractAudioSpecificConfig(
                cookie = ByteArray(0),
                sampleRate = 48000,
                channels = 2,
                framesPerPacket = 480,
            )
        // AOT=39 (11111_000111) | srIdx=3 (0011) | ch=2 (0010) | frameLen480=1 (1) | pad=0
        // = 1111_1000 1110_0110 0101_0000 0000_0000 = 0xF8E65000
        assertContentEquals(
            byteArrayOf(0xF8.toByte(), 0xE6.toByte(), 0x50, 0x00),
            asc,
        )
    }
}
