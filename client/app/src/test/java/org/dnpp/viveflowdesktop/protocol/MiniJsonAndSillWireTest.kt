package org.dnpp.viveflowdesktop.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MiniJsonAndSillWireTest {
    @Test
    fun miniJsonParsesNestedObjectsEscapesAndNumbers() {
        val raw =
            """
            {
              "macName": "MacBook \"Pro\" \u30c6\u30b9\u30c8",
              "settings": {"captureScale": 2.0, "bitrate": 40000000, "sendAudio": true},
              "stream": {"width": 2880, "height": 1800, "fps": 60, "onVirtualDisplay": true},
              "tags": ["aac-eld", null, -42]
            }
            """.trimIndent()

        val obj = MiniJson.parseObject(raw)
        assertNotNull(obj)
        assertEquals("MacBook \"Pro\" テスト", obj.optString("macName"))
        val settings = obj.optObj("settings")
        assertNotNull(settings)
        assertEquals(2.0, settings.optDouble("captureScale"))
        assertEquals(40_000_000, settings.optInt("bitrate"))
        assertTrue(settings.optBoolean("sendAudio"))
        val arr = obj.optArr("tags")
        assertNotNull(arr)
        assertEquals(3, arr.size)
        assertEquals("aac-eld", arr[0])
        assertNull(arr[1])
        assertEquals(-42L, arr[2])
    }

    @Test
    fun miniJsonRejectsMalformedOrExcessivelyNestedInput() {
        assertNull(MiniJson.parseObject("{unquoted: 1}"))
        assertNull(MiniJson.parseObject("{\"a\": 1} trailing"))
        val tooDeep = "{".repeat(40) + "\"x\":1" + "}".repeat(40)
        assertNull(MiniJson.parseObject(tooDeep))
    }

    @Test
    fun headerRoundtripAndPayloadBounds() {
        val payload = byteArrayOf(10, 20, 30, 40)
        val out = ByteArrayOutputStream()
        SillWire.writeMessage(
            output = out,
            kind = SillMessageKind.FRAME,
            payload = payload,
            isKeyframe = true,
            timestampSec = 1234.5,
        )
        val bytes = out.toByteArray()
        assertEquals(SillWire.HEADER_LENGTH + 4, bytes.size)

        val header = SillWire.readHeader(DataInputStream(ByteArrayInputStream(bytes)))
        assertEquals(SillMessageKind.FRAME, header.kind)
        assertEquals(1234.5, header.timestamp)
        assertTrue(header.isKeyframe)
        assertEquals(4, header.payloadLength)

        assertTrue(SillWire.isValidPayloadLength(SillMessageKind.FRAME, 8 * 1024 * 1024))
        assertFalse(SillWire.isValidPayloadLength(SillMessageKind.HELLO, 8 * 1024 * 1024))
        assertFalse(SillWire.isValidPayloadLength(SillMessageKind.FRAME, -1))
    }

    @Test
    fun parseParameterSetsAndHvccToAnnexBConversion() {
        // nalLen=4, count=2: VPS=[0x40, 0x01], SPS=[0x42, 0x01, 0x02]
        val paramPayload =
            byteArrayOf(
                4,
                2,
                0,
                2,
                0x40,
                0x01,
                0,
                3,
                0x42,
                0x01,
                0x02,
            )
        val ps = SillWire.parseParameterSets(paramPayload)
        assertNotNull(ps)
        assertEquals(4, ps.nalUnitHeaderLength)
        assertContentEquals(
            byteArrayOf(0, 0, 0, 1, 0x40, 0x01, 0, 0, 0, 1, 0x42, 0x01, 0x02),
            ps.annexBBytes,
        )

        // In-place 4-byte hvcC conversion over a larger pooled buffer slice
        val pooled = ByteArray(32)
        val rawAu = byteArrayOf(0, 0, 0, 3, 0x26, 0x01, 0x7F, 0, 0, 0, 2, 0x02, 0x03)
        System.arraycopy(rawAu, 0, pooled, 0, rawAu.size)
        val converted = SillWire.convertHvccToAnnexB(pooled, rawAu.size, nalLen = 4)
        assertNotNull(converted)
        assertEquals(rawAu.size, converted.second)
        assertTrue(converted.first === pooled)
        assertContentEquals(
            byteArrayOf(0, 0, 0, 1, 0x26, 0x01, 0x7F, 0, 0, 0, 1, 0x02, 0x03),
            converted.first.copyOfRange(0, converted.second),
        )

        // Truncated NAL length must return null safely
        val truncated = byteArrayOf(0, 0, 0, 10, 0x26, 0x01)
        assertNull(SillWire.convertHvccToAnnexB(truncated, truncated.size, nalLen = 4))
    }

    @Test
    fun parseHostSettingsGoodbyeAndAudioMessages() {
        val hsJson =
            """
            {
              "settings": {"captureScale": 2, "bitrate": 40000000, "sendAudio": true},
              "softwareEncoder": false,
              "stream": {"width": 2880, "height": 1800, "fps": 60, "onVirtualDisplay": true},
              "link": {"state": "behind", "suggestedBitrate": 25000000}
            }
            """.trimIndent().toByteArray(Charsets.UTF_8)

        val hs = SillWire.parseHostSettings(hsJson)
        assertNotNull(hs)
        assertEquals(2880, hs.streamWidth)
        assertEquals(1800, hs.streamHeight)
        assertTrue(hs.linkBehind)
        assertEquals(25_000_000, hs.suggestedBitrateBps)

        val gbUpdate =
            SillWire.parseGoodbye(
                """{"reason":"update","message":"Needs 1.2","reconnect":false}"""
                    .toByteArray(Charsets.UTF_8),
            )
        assertFalse(gbUpdate.shouldReconnect)
        assertEquals("Needs 1.2", gbUpdate.message)

        val gbQuit = SillWire.parseGoodbye("""{"reason":"quit"}""".toByteArray(Charsets.UTF_8))
        assertTrue(gbQuit.shouldReconnect)

        // Audio Type 1 (Format) & Type 2 (Packets)
        val cookie = byteArrayOf(0xF8.toByte(), 0xE6.toByte(), 0x50, 0x00)
        val cookieB64 = Base64.getEncoder().encodeToString(cookie)
        val fmtJson =
            """{"codec":"aac-eld","sampleRate":48000,"channels":2,"epoch":3,"cookie":"$cookieB64"}"""
                .toByteArray(Charsets.UTF_8)
        val type1 =
            ByteArray(1 + fmtJson.size).apply {
                this[0] = 1
                System.arraycopy(fmtJson, 0, this, 1, fmtJson.size)
            }
        val parsedFmt = SillWire.parseAudioMessage(type1) as? ParsedAudioMessage.Format
        assertNotNull(parsedFmt)
        assertEquals("aac-eld", parsedFmt.format.codec)
        assertEquals(3, parsedFmt.format.epoch)
        assertContentEquals(cookie, parsedFmt.format.cookie)

        val pktBB = ByteBuffer.allocate(1 + 2 + 4 + 1 + 1 + 2 + 3).order(ByteOrder.BIG_ENDIAN)
        pktBB.put(2.toByte())
        pktBB.putShort(3)
        pktBB.putInt(99)
        pktBB.put(1.toByte()) // segmentStart
        pktBB.put(1.toByte()) // count=1
        pktBB.putShort(3)
        pktBB.put(byteArrayOf(0x11, 0x22, 0x33))
        val parsedPkts = SillWire.parseAudioMessage(pktBB.array()) as? ParsedAudioMessage.Packets
        assertNotNull(parsedPkts)
        assertEquals(3, parsedPkts.batch.epoch)
        assertEquals(99L, parsedPkts.batch.seq)
        assertTrue(parsedPkts.batch.segmentStart)
        assertEquals(1, parsedPkts.batch.packets.size)
        assertContentEquals(byteArrayOf(0x11, 0x22, 0x33), parsedPkts.batch.packets[0])
    }
}
