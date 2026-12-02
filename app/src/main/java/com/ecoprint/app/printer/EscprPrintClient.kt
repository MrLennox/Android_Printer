package com.ecoprint.app.printer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.ecoprint.app.domain.model.ColorModeOption
import com.ecoprint.app.domain.model.DiscoveredPrinter
import com.ecoprint.app.domain.model.DuplexOption
import com.ecoprint.app.domain.model.PrintJobConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

class EscprPrintClient(private val context: Context) {

    suspend fun sendPrintJob(
        printer: DiscoveredPrinter,
        pdfFile: File,
        config: PrintJobConfig,
        onProgress: (currentPage: Int, totalPages: Int) -> Unit,
        isCancelled: () -> Boolean
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd.use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    val basePageCount = renderer.pageCount
                    if (basePageCount <= 0) error("Das Dokument enthält keine druckbaren Seiten.")

                    val hardwareDuplex = if (printer.capabilities.supportsDuplex &&
                        (config.duplex == DuplexOption.LONG_EDGE || config.duplex == DuplexOption.SHORT_EDGE)
                    ) {
                        config.duplex
                    } else {
                        DuplexOption.NONE
                    }

                    val geom = EscprEncoder.mediaGeometry360(config.paperSize, config.isBorderless)
                    val targetW = geom.printableWidth
                    val targetH = geom.printableHeight

                    val expandedPages = buildCopyPageSequence(basePageCount, config.copies, config.collate)
                    val needsDuplexPadding = hardwareDuplex != DuplexOption.NONE && (expandedPages.size % 2 != 0)
                    val totalSheetsToSend = expandedPages.size + if (needsDuplexPadding) 1 else 0

                    val port = if (printer.port in 1..65535 && printer.effectiveProtocol() == com.ecoprint.app.domain.model.PrintProtocol.ESCPR_RAW) {
                        printer.port
                    } else {
                        9100
                    }

                    Socket().use { socket ->
                        socket.tcpNoDelay = true
                        socket.soTimeout = 30_000
                        socket.connect(InetSocketAddress(printer.ipAddress, port), 8_000)

                        BufferedOutputStream(socket.getOutputStream(), 32 * 1024).use { out ->
                            EscprEncoder.writeStartJob(out, config, hardwareDuplex)

                            val monochrome = config.colorMode == ColorModeOption.MONOCHROME
                            val pixelRow = IntArray(targetW)
                            val rgbLine = ByteArray(targetW * 3)

                            expandedPages.forEachIndexed { idx, sourcePageIndex ->
                                if (isCancelled()) error("Druckauftrag abgebrochen.")
                                onProgress(idx + 1, expandedPages.size)

                                EscprEncoder.writeStartPage(out)

                                val pageBitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                                try {
                                    val canvas = Canvas(pageBitmap)
                                    canvas.drawColor(Color.WHITE)
                                    renderer.openPage(sourcePageIndex).use { pdfPage ->
                                        renderPdfPageFitted(pdfPage, pageBitmap)
                                    }

                                    streamBitmapScanlines(
                                        out = out,
                                        bitmap = pageBitmap,
                                        width = targetW,
                                        height = targetH,
                                        monochrome = monochrome,
                                        pixelRow = pixelRow,
                                        rgbLine = rgbLine,
                                        ensureNonEmptyPage = hardwareDuplex != DuplexOption.NONE
                                    )
                                } finally {
                                    pageBitmap.recycle()
                                }

                                val remaining = totalSheetsToSend - (idx + 1)
                                EscprEncoder.writeEndPage(out, remaining)
                                out.flush()
                            }

                            if (needsDuplexPadding) {
                                EscprEncoder.writeStartPage(out)
                                val blankLine = ByteArray(targetW * 3) { 0xFF.toByte() }
                                val blankPacket = EscprEncoder.buildDsndPacket(
                                    rgbLine = blankLine,
                                    pixelCount = targetW,
                                    xOffset = 0,
                                    yOffset = 0,
                                    forceSendIfWhite = true
                                )
                                if (blankPacket != null) out.write(blankPacket)
                                EscprEncoder.writeEndPage(out, 0)
                            }

                            EscprEncoder.writeEndJob(out, hardwareDuplex)
                            out.flush()
                        }
                    }

                    expandedPages.size
                }
            }
        }
    }

    private fun streamBitmapScanlines(
        out: OutputStream,
        bitmap: Bitmap,
        width: Int,
        height: Int,
        monochrome: Boolean,
        pixelRow: IntArray,
        rgbLine: ByteArray,
        ensureNonEmptyPage: Boolean
    ) {
        var sentAnyLine = false
        for (y in 0 until height) {
            bitmap.getPixels(pixelRow, 0, width, 0, y, width, 1)
            var offset = 0
            for (x in 0 until width) {
                val px = pixelRow[x]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                if (monochrome) {
                    val lum = (77 * r + 150 * g + 29 * b) ushr 8
                    val gray = lum.toByte()
                    rgbLine[offset++] = gray
                    rgbLine[offset++] = gray
                    rgbLine[offset++] = gray
                } else {
                    rgbLine[offset++] = r.toByte()
                    rgbLine[offset++] = g.toByte()
                    rgbLine[offset++] = b.toByte()
                }
            }

            val forceLine = ensureNonEmptyPage && !sentAnyLine && y == height - 1
            val packet = EscprEncoder.buildDsndPacket(
                rgbLine = rgbLine,
                pixelCount = width,
                xOffset = 0,
                yOffset = y,
                forceSendIfWhite = forceLine
            )
            if (packet != null) {
                out.write(packet)
                sentAnyLine = true
            }
        }
    }

    private fun buildCopyPageSequence(pageCount: Int, copies: Int, collate: Boolean): List<Int> {
        val safeCopies = copies.coerceIn(1, 99)
        val result = ArrayList<Int>(pageCount * safeCopies)
        if (collate) {
            repeat(safeCopies) {
                for (p in 0 until pageCount) result.add(p)
            }
        } else {
            for (p in 0 until pageCount) {
                repeat(safeCopies) { result.add(p) }
            }
        }
        return result
    }
}
