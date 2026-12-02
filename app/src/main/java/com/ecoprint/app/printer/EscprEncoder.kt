package com.ecoprint.app.printer

import com.ecoprint.app.domain.model.ColorModeOption
import com.ecoprint.app.domain.model.DuplexOption
import com.ecoprint.app.domain.model.MediaType
import com.ecoprint.app.domain.model.PaperSize
import com.ecoprint.app.domain.model.PaperTray
import com.ecoprint.app.domain.model.PrintJobConfig
import com.ecoprint.app.domain.model.PrintQualityOption
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Calendar

data class EscprMediaGeometry360(
    val paperWidth: Int,
    val paperHeight: Int,
    val leftMargin: Int,
    val topMargin: Int,
    val printableWidth: Int,
    val printableHeight: Int
)

/**
 * Pure-Kotlin implementation of the Epson ESC/P-R raster protocol derived from
 * epson-inkjet-printer-escpr (epson-escpr-api.c & epson-escpr-media.h).
 *
 * Endianness rule:
 * - ESC/P-R packet header paramLength (bytes 2..5 after 0x1B <class>) is 32-bit LITTLE-ENDIAN.
 * - Multi-byte fields inside command payloads (setj, dsnd, RemoteTI) are BIG-ENDIAN.
 */
object EscprEncoder {

    private val EXIT_PACKET_MODE = byteArrayOf(
        0x00, 0x00, 0x00, 0x1B, 0x01, 0x40, 0x45, 0x4A, 0x4C, 0x20,
        0x31, 0x32, 0x38, 0x34, 0x2E, 0x34, 0x0A, 0x40, 0x45, 0x4A,
        0x4C, 0x20, 0x20, 0x20, 0x20, 0x20, 0x0A
    )

    private val INIT_PRINTER = byteArrayOf(0x1B, 0x40)

    private val ENTER_REMOTE_MODE = byteArrayOf(
        0x1B, 0x28, 0x52, 0x08, 0x00, 0x00,
        'R'.code.toByte(), 'E'.code.toByte(), 'M'.code.toByte(), 'O'.code.toByte(),
        'T'.code.toByte(), 'E'.code.toByte(), '1'.code.toByte()
    )

    private val REMOTE_JS = byteArrayOf(
        'J'.code.toByte(), 'S'.code.toByte(), 0x04, 0x00, 0x00,
        0x00, 0x00, 0x00
    )

    private val REMOTE_JH = byteArrayOf(
        'J'.code.toByte(), 'H'.code.toByte(), 0x0E, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00,
        0x45, 0x53, 0x43, 0x50, 0x52, 0x4C, 0x69, 0x62
    )

    private val REMOTE_HD = byteArrayOf(
        'H'.code.toByte(), 'D'.code.toByte(), 0x03, 0x00, 0x00,
        0x03, 0x04
    )

    private val REMOTE_QM1 = byteArrayOf(
        'U'.code.toByte(), 'S'.code.toByte(), 0x03, 0x00, 0x00, 0x05, 0xFF.toByte()
    )

    private val REMOTE_QM2 = byteArrayOf(
        'U'.code.toByte(), 'S'.code.toByte(), 0x03, 0x00, 0x00, 0x08, 0xFF.toByte()
    )

    private val REMOTE_DP = byteArrayOf(
        'D'.code.toByte(), 'P'.code.toByte(), 0x02, 0x00, 0x00, 0x02
    )

    private val REMOTE_LD = byteArrayOf(
        'L'.code.toByte(), 'D'.code.toByte(), 0x00, 0x00
    )

    private val REMOTE_JE = byteArrayOf(
        'J'.code.toByte(), 'E'.code.toByte(), 0x01, 0x00, 0x00
    )

    private val EXIT_REMOTE_MODE = byteArrayOf(0x1B, 0x00, 0x00, 0x00)

    private val ESCPR_MODE = byteArrayOf(
        0x1B, '('.code.toByte(), 'R'.code.toByte(), 0x06, 0x00, 0x00,
        'E'.code.toByte(), 'S'.code.toByte(), 'C'.code.toByte(), 'P'.code.toByte(), 'R'.code.toByte()
    )

    private val CHKU_CMD = byteArrayOf(
        0x1B, 'u'.code.toByte(), 0x02, 0x00, 0x00, 0x00,
        'c'.code.toByte(), 'h'.code.toByte(), 'k'.code.toByte(), 'u'.code.toByte(),
        0x01, 0x01
    )

    private val START_PAGE = byteArrayOf(
        0x1B, 'p'.code.toByte(), 0x00, 0x00, 0x00, 0x00,
        's'.code.toByte(), 't'.code.toByte(), 't'.code.toByte(), 'p'.code.toByte()
    )

    private val END_JOB = byteArrayOf(
        0x1B, 'j'.code.toByte(), 0x00, 0x00, 0x00, 0x00,
        'e'.code.toByte(), 'n'.code.toByte(), 'd'.code.toByte(), 'j'.code.toByte()
    )

    fun mediaGeometry360(paperSize: PaperSize, borderless: Boolean): EscprMediaGeometry360 {
        return when (paperSize) {
            PaperSize.A4 -> if (borderless) {
                EscprMediaGeometry360(2976, 4209, -36, -42, 3048, 4321)
            } else {
                EscprMediaGeometry360(2976, 4209, 42, 42, 2892, 4125)
            }
            PaperSize.LETTER -> if (borderless) {
                EscprMediaGeometry360(3060, 3960, -36, -42, 3132, 4072)
            } else {
                EscprMediaGeometry360(3060, 3960, 42, 42, 2976, 3876)
            }
            PaperSize.A5 -> if (borderless) {
                EscprMediaGeometry360(2098, 2976, -36, -42, 2170, 3088)
            } else {
                EscprMediaGeometry360(2098, 2976, 42, 42, 2014, 2892)
            }
            PaperSize.A6 -> if (borderless) {
                EscprMediaGeometry360(1488, 2098, -36, -42, 1560, 2210)
            } else {
                EscprMediaGeometry360(1488, 2098, 42, 42, 1404, 2014)
            }
            PaperSize.B5 -> if (borderless) {
                EscprMediaGeometry360(2580, 3643, -36, -42, 2652, 3755)
            } else {
                EscprMediaGeometry360(2580, 3643, 42, 42, 2496, 3559)
            }
            PaperSize.PHOTO_10X15 -> if (borderless) {
                EscprMediaGeometry360(1440, 2160, -36, -42, 1512, 2272)
            } else {
                EscprMediaGeometry360(1440, 2160, 42, 42, 1356, 2076)
            }
            PaperSize.PHOTO_13X18 -> if (borderless) {
                EscprMediaGeometry360(1800, 2520, -36, -42, 1872, 2632)
            } else {
                EscprMediaGeometry360(1800, 2520, 42, 42, 1716, 2436)
            }
        }
    }

    fun buildStartJobBytes(
        config: PrintJobConfig,
        hardwareDuplex: DuplexOption = config.duplex.takeIf {
            it == DuplexOption.LONG_EDGE || it == DuplexOption.SHORT_EDGE
        } ?: DuplexOption.NONE,
        calendar: Calendar = Calendar.getInstance()
    ): ByteArray {
        val out = ByteArrayOutputStream(256)
        writeStartJob(out, config, hardwareDuplex, calendar)
        return out.toByteArray()
    }

    fun writeStartJob(
        out: OutputStream,
        config: PrintJobConfig,
        hardwareDuplex: DuplexOption = config.duplex.takeIf {
            it == DuplexOption.LONG_EDGE || it == DuplexOption.SHORT_EDGE
        } ?: DuplexOption.NONE,
        calendar: Calendar = Calendar.getInstance()
    ) {
        out.write(EXIT_PACKET_MODE)
        out.write(INIT_PRINTER)
        out.write(ENTER_REMOTE_MODE)

        // RemoteTI: 'T' 'I' 08 00 00 <Year BE16> <Month> <Day> <Hour> <Min> <Sec>
        val year = calendar.get(Calendar.YEAR)
        val month = calendar.get(Calendar.MONTH) + 1
        val day = calendar.get(Calendar.DAY_OF_MONTH)
        val hour = calendar.get(Calendar.HOUR_OF_DAY)
        val minute = calendar.get(Calendar.MINUTE)
        val second = calendar.get(Calendar.SECOND)
        out.write(
            byteArrayOf(
                'T'.code.toByte(), 'I'.code.toByte(), 0x08, 0x00, 0x00,
                ((year ushr 8) and 0xFF).toByte(), (year and 0xFF).toByte(),
                month.toByte(), day.toByte(), hour.toByte(), minute.toByte(), second.toByte()
            )
        )

        out.write(REMOTE_JS)
        out.write(REMOTE_JH)
        out.write(REMOTE_HD)

        // RemotePP: tray selection
        out.write(
            byteArrayOf(
                'P'.code.toByte(), 'P'.code.toByte(), 0x03, 0x00, 0x00,
                config.paperTray.escprPpByte5,
                config.paperTray.escprPpByte6
            )
        )

        out.write(REMOTE_QM1)
        out.write(REMOTE_QM2)

        if (hardwareDuplex == DuplexOption.LONG_EDGE || hardwareDuplex == DuplexOption.SHORT_EDGE) {
            out.write(REMOTE_DP)
        }

        out.write(EXIT_REMOTE_MODE)
        out.write(ESCPR_MODE)

        // setq (19 bytes): 1B 'q' <09 00 00 00 LE> "setq" <media> <quality> <color> 0 0 0 <colorPlane=0> <paletteSize=0 BE16>
        val colorModeByte: Byte = if (config.colorMode == ColorModeOption.MONOCHROME) 0x01 else 0x00
        out.write(
            byteArrayOf(
                0x1B, 'q'.code.toByte(), 0x09, 0x00, 0x00, 0x00,
                's'.code.toByte(), 'e'.code.toByte(), 't'.code.toByte(), 'q'.code.toByte(),
                config.mediaType.escprId.toByte(),
                config.quality.escprCode,
                colorModeByte,
                0x00, 0x00, 0x00,
                0x00, // EPS_CP_FULLCOLOR (24-bit RGB)
                0x00, 0x00
            )
        )

        // seti (20 bytes): 1B 'q' <0A 00 00 00 LE> "seti" 9x00 <binding>
        val bindingByte: Byte = when (hardwareDuplex) {
            DuplexOption.LONG_EDGE -> 0x02
            DuplexOption.SHORT_EDGE -> 0x01
            else -> 0x00
        }
        out.write(
            byteArrayOf(
                0x1B, 'q'.code.toByte(), 0x0A, 0x00, 0x00, 0x00,
                's'.code.toByte(), 'e'.code.toByte(), 't'.code.toByte(), 'i'.code.toByte(),
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                bindingByte
            )
        )

        out.write(CHKU_CMD)

        // setj (32 bytes): 1B 'j' <16 00 00 00 LE> "setj" <paperW BE32> <paperH BE32> <topM BE16> <leftM BE16> <printW BE32> <printH BE32> <res=0> <dir=0>
        val geom = mediaGeometry360(config.paperSize, config.isBorderless)
        val setj = ByteArrayOutputStream(32)
        setj.write(0x1B)
        setj.write('j'.code)
        writeLe32(setj, 0x16)
        setj.write(byteArrayOf('s'.code.toByte(), 'e'.code.toByte(), 't'.code.toByte(), 'j'.code.toByte()))
        writeBe32(setj, geom.paperWidth)
        writeBe32(setj, geom.paperHeight)
        writeBe16(setj, geom.topMargin)
        writeBe16(setj, geom.leftMargin)
        writeBe32(setj, geom.printableWidth)
        writeBe32(setj, geom.printableHeight)
        setj.write(0x00) // EPS_IR_360X360
        setj.write(0x00) // EPS_PD_BIDIREC
        out.write(setj.toByteArray())
    }

    fun writeStartPage(out: OutputStream) {
        out.write(START_PAGE)
    }

    fun writeEndPage(out: OutputStream, remainingPagesAfterThis: Int) {
        val nextByte = remainingPagesAfterThis.coerceIn(0, 255).toByte()
        out.write(
            byteArrayOf(
                0x1B, 'p'.code.toByte(), 0x01, 0x00, 0x00, 0x00,
                'e'.code.toByte(), 'n'.code.toByte(), 'd'.code.toByte(), 'p'.code.toByte(),
                nextByte
            )
        )
    }

    fun buildEndJobBytes(
        hardwareDuplex: DuplexOption = DuplexOption.NONE
    ): ByteArray {
        val out = ByteArrayOutputStream(64)
        writeEndJob(out, hardwareDuplex)
        return out.toByteArray()
    }

    fun writeEndJob(
        out: OutputStream,
        hardwareDuplex: DuplexOption = DuplexOption.NONE
    ) {
        out.write(END_JOB)
        out.write(INIT_PRINTER)
        out.write(ENTER_REMOTE_MODE)
        if (hardwareDuplex == DuplexOption.LONG_EDGE || hardwareDuplex == DuplexOption.SHORT_EDGE) {
            out.write(REMOTE_LD)
        }
        out.write(REMOTE_JE)
        out.write(EXIT_REMOTE_MODE)
    }

    /**
     * Checks if every byte in the RGB scanline is 0xFF (pure white).
     */
    fun isWhiteLine(rgbLine: ByteArray, length: Int = rgbLine.size): Boolean {
        for (i in 0 until length) {
            if (rgbLine[i] != 0xFF.toByte()) return false
        }
        return true
    }

    /**
     * Builds a `dsnd` raster scanline packet or returns null if the scanline is completely white
     * (unless [forceSendIfWhite] is true, e.g., for blank duplex back pages).
     */
    fun buildDsndPacket(
        rgbLine: ByteArray,
        pixelCount: Int,
        xOffset: Int,
        yOffset: Int,
        forceSendIfWhite: Boolean = false
    ): ByteArray? {
        val rawLength = pixelCount * 3
        if (!forceSendIfWhite && isWhiteLine(rgbLine, rawLength)) {
            return null
        }

        val rleBuffer = ByteArray(rawLength + 16)
        val encoded = runLengthEncode(rgbLine, rleBuffer, pixelCount, bpp = 3)
        val payloadBytes: ByteArray
        val payloadLen: Int
        val compMode: Byte

        if (encoded.compressed) {
            payloadBytes = rleBuffer
            payloadLen = encoded.length
            compMode = 0x01
        } else {
            payloadBytes = rgbLine
            payloadLen = rawLength
            compMode = 0x00
        }

        val paramSize = 7 + payloadLen
        val out = ByteArrayOutputStream(10 + paramSize)
        out.write(0x1B)
        out.write('d'.code)
        writeLe32(out, paramSize)
        out.write('d'.code)
        out.write('s'.code)
        out.write('n'.code)
        out.write('d'.code)
        writeBe16(out, xOffset)
        writeBe16(out, yOffset)
        out.write(compMode.toInt())
        writeBe16(out, payloadLen)
        out.write(payloadBytes, 0, payloadLen)
        return out.toByteArray()
    }

    data class RleResult(val compressed: Boolean, val length: Int)

    /**
     * Exact port of RunLengthEncode() from epson-escpr-api.c (lines 5364-5460).
     * Repeated pixel run (2..129): control = (0xFF - repCnt + 2), followed by 1 pixel (bpp bytes).
     * Literal pixel run (1..128): control = (repCnt - 1), followed by repCnt * bpp bytes.
     * Falls back to compressed=false if encoded size exceeds raw size (pixelCount * bpp).
     */
    fun runLengthEncode(
        src: ByteArray,
        dst: ByteArray,
        pixelCount: Int,
        bpp: Int = 3
    ): RleResult {
        val rawSize = pixelCount * bpp
        var srcCnt = 0
        var dstPos = 0

        while (srcCnt < pixelCount) {
            val curOffset = srcCnt * bpp
            if (srcCnt + 1 < pixelCount && pixelsEqual(src, curOffset, curOffset + bpp, bpp)) {
                var repCnt = 2
                while (srcCnt + repCnt < pixelCount &&
                    repCnt < 0x81 &&
                    pixelsEqual(src, (srcCnt + repCnt - 1) * bpp, (srcCnt + repCnt) * bpp, bpp)
                ) {
                    repCnt++
                }
                if (dstPos + 1 + bpp > rawSize) {
                    return RleResult(compressed = false, length = rawSize)
                }
                dst[dstPos++] = (0xFF - repCnt + 2).toByte()
                System.arraycopy(src, curOffset, dst, dstPos, bpp)
                dstPos += bpp
                srcCnt += repCnt
            } else {
                var repCnt = 1
                while (srcCnt + repCnt + 1 < pixelCount &&
                    repCnt < 0x80 &&
                    !pixelsEqual(src, (srcCnt + repCnt) * bpp, (srcCnt + repCnt + 1) * bpp, bpp)
                ) {
                    repCnt++
                }
                val copyBytes = repCnt * bpp
                if (dstPos + 1 + copyBytes > rawSize) {
                    return RleResult(compressed = false, length = rawSize)
                }
                dst[dstPos++] = (repCnt - 1).toByte()
                System.arraycopy(src, curOffset, dst, dstPos, copyBytes)
                dstPos += copyBytes
                srcCnt += repCnt
            }
        }

        return RleResult(compressed = true, length = dstPos)
    }

    private fun pixelsEqual(buf: ByteArray, off1: Int, off2: Int, bpp: Int): Boolean {
        for (i in 0 until bpp) {
            if (buf[off1 + i] != buf[off2 + i]) return false
        }
        return true
    }

    private fun writeLe32(out: OutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun writeBe32(out: OutputStream, value: Int) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeBe16(out: OutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }
}
