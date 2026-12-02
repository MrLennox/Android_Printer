package com.ecoprint.app.printer

import com.ecoprint.app.domain.model.ColorModeOption
import com.ecoprint.app.domain.model.DuplexOption
import com.ecoprint.app.domain.model.MarginPreset
import com.ecoprint.app.domain.model.MediaType
import com.ecoprint.app.domain.model.PaperSize
import com.ecoprint.app.domain.model.PaperTray
import com.ecoprint.app.domain.model.PrintJobConfig
import com.ecoprint.app.domain.model.PrintQualityOption
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Calendar
import java.util.TimeZone

class EscprEncoderTest {

    @Test
    fun startJobBytesMatchVerifiedEscprHeaderAndEndianness() {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2026, Calendar.DECEMBER, 2, 15, 30, 45)
        }
        val config = PrintJobConfig(
            paperSize = PaperSize.A4,
            mediaType = MediaType.PLAIN,
            quality = PrintQualityOption.HIGH,
            colorMode = ColorModeOption.COLOR,
            marginPreset = MarginPreset.BORDERLESS,
            paperTray = PaperTray.REAR
        )
        val bytes = EscprEncoder.buildStartJobBytes(config, DuplexOption.LONG_EDGE, cal)

        // Verify ExitPacketMode + InitPrinter (1B 40) + EnterRemoteMode
        assertEquals(0x1B.toByte(), bytes[27])
        assertEquals(0x40.toByte(), bytes[28])

        // Verify ESCPRMode signature: 1B ( R 06 00 00 E S C P R
        val escprMode = byteArrayOf(
            0x1B, '('.code.toByte(), 'R'.code.toByte(), 0x06, 0x00, 0x00,
            'E'.code.toByte(), 'S'.code.toByte(), 'C'.code.toByte(), 'P'.code.toByte(), 'R'.code.toByte()
        )
        val escprIdx = indexOfSubarray(bytes, escprMode)
        assertTrue("ESCPRMode missing", escprIdx > 0)

        // Verify setq immediately after ESCPRMode: 1B q 09 00 00 00 setq <media=0> <quality=2> <color=0>
        val setqIdx = escprIdx + escprMode.size
        assertEquals(0x1B.toByte(), bytes[setqIdx])
        assertEquals('q'.code.toByte(), bytes[setqIdx + 1])
        assertEquals(0x09.toByte(), bytes[setqIdx + 2]) // LE32 paramLength = 9
        assertEquals(0x00.toByte(), bytes[setqIdx + 3])
        assertEquals('s'.code.toByte(), bytes[setqIdx + 6])
        assertEquals('q'.code.toByte(), bytes[setqIdx + 9])
        assertEquals(MediaType.PLAIN.escprId.toByte(), bytes[setqIdx + 10])
        assertEquals(PrintQualityOption.HIGH.escprCode, bytes[setqIdx + 11])
        assertEquals(0x00.toByte(), bytes[setqIdx + 12])

        // Verify seti duplex binding byte = 2 for LONG_EDGE
        val setiIdx = setqIdx + 19
        assertEquals('i'.code.toByte(), bytes[setiIdx + 9])
        assertEquals(0x02.toByte(), bytes[setiIdx + 19])

        // Verify setj A4 borderless 360 DPI dimensions (2976, 4209, -42, -36, 3048, 4321)
        val setjMarker = byteArrayOf(
            0x1B, 'j'.code.toByte(), 0x16, 0x00, 0x00, 0x00,
            's'.code.toByte(), 'e'.code.toByte(), 't'.code.toByte(), 'j'.code.toByte()
        )
        val setjIdx = indexOfSubarray(bytes, setjMarker)
        assertTrue("setj missing", setjIdx > 0)
        assertEquals(2976, readBe32(bytes, setjIdx + 10))
        assertEquals(4209, readBe32(bytes, setjIdx + 14))
        assertEquals(-42, readBe16Signed(bytes, setjIdx + 18))
        assertEquals(-36, readBe16Signed(bytes, setjIdx + 20))
        assertEquals(3048, readBe32(bytes, setjIdx + 22))
        assertEquals(4321, readBe32(bytes, setjIdx + 26))
    }

    @Test
    fun runLengthEncodeCompressesAndRoundTripsCorrectly() {
        val pixels = 200
        val src = ByteArray(pixels * 3)
        // First 150 pixels solid blue (exercises >129 split), next 50 alternating colors
        for (i in 0 until 150) {
            src[i * 3] = 0x10
            src[i * 3 + 1] = 0x20
            src[i * 3 + 2] = 0xF0.toByte()
        }
        for (i in 150 until 200) {
            src[i * 3] = (i * 5).toByte()
            src[i * 3 + 1] = (i * 3).toByte()
            src[i * 3 + 2] = (i * 7).toByte()
        }

        val dst = ByteArray(src.size + 16)
        val res = EscprEncoder.runLengthEncode(src, dst, pixels, bpp = 3)
        assertTrue(res.compressed)
        assertTrue(res.length < src.size)

        val decoded = decodeRle(dst, res.length, bpp = 3)
        assertArrayEquals(src, decoded)
    }

    @Test
    fun runLengthEncodeFallsBackToUncompressedOnNoisyLine() {
        val pixels = 30
        val src = ByteArray(pixels * 3)
        for (i in src.indices) {
            src[i] = ((i * 37) and 0xFF).toByte()
        }
        val dst = ByteArray(src.size + 16)
        val res = EscprEncoder.runLengthEncode(src, dst, pixels, bpp = 3)
        assertFalse(res.compressed)
        assertEquals(src.size, res.length)
    }

    @Test
    fun whiteLinesAreSkippedAndNonWhiteProduceValidDsndPackets() {
        val white = ByteArray(120) { 0xFF.toByte() }
        assertNull(EscprEncoder.buildDsndPacket(white, pixelCount = 40, xOffset = 0, yOffset = 12))

        val forced = EscprEncoder.buildDsndPacket(white, pixelCount = 40, xOffset = 0, yOffset = 0, forceSendIfWhite = true)
        assertNotNull(forced)

        val colored = ByteArray(120) { 0x44 }
        val packet = EscprEncoder.buildDsndPacket(colored, pixelCount = 40, xOffset = 0, yOffset = 300)!!
        assertEquals(0x1B.toByte(), packet[0])
        assertEquals('d'.code.toByte(), packet[1])
        val leParamLen = (packet[2].toInt() and 0xFF) or
            ((packet[3].toInt() and 0xFF) shl 8) or
            ((packet[4].toInt() and 0xFF) shl 16) or
            ((packet[5].toInt() and 0xFF) shl 24)
        assertEquals(packet.size - 10, leParamLen)
        assertEquals("dsnd", String(packet, 6, 4))
        assertEquals(300, readBe16Signed(packet, 12)) // yOffset BE16
    }

    @Test
    fun multiPageEndPageAndEndJobFormat() {
        val out = ByteArrayOutputStream()
        EscprEncoder.writeEndPage(out, remainingPagesAfterThis = 2)
        EscprEncoder.writeEndPage(out, remainingPagesAfterThis = 0)
        EscprEncoder.writeEndJob(out, DuplexOption.NONE)
        val bytes = out.toByteArray()

        assertEquals(2.toByte(), bytes[10])
        assertEquals(0.toByte(), bytes[21])
        val endJobIdx = indexOfSubarray(bytes, byteArrayOf(0x1B, 'j'.code.toByte(), 0x00, 0x00, 0x00, 0x00, 'e'.code.toByte(), 'n'.code.toByte(), 'd'.code.toByte(), 'j'.code.toByte()))
        assertTrue(endJobIdx >= 22)
    }

    private fun decodeRle(encoded: ByteArray, length: Int, bpp: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < length) {
            val ctrl = encoded[i++].toInt() and 0xFF
            if (ctrl >= 0x80) {
                val repCnt = 0xFF - ctrl + 2
                repeat(repCnt) { out.write(encoded, i, bpp) }
                i += bpp
            } else {
                val litCnt = ctrl + 1
                val bytesToCopy = litCnt * bpp
                out.write(encoded, i, bytesToCopy)
                i += bytesToCopy
            }
        }
        return out.toByteArray()
    }

    private fun indexOfSubarray(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun readBe32(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)
    }

    private fun readBe16Signed(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() shl 8) or (b[off + 1].toInt() and 0xFF))
    }
}
