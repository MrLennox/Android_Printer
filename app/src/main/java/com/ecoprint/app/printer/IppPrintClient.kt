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
import com.ecoprint.app.domain.model.InkLevel
import com.ecoprint.app.domain.model.PaperSize
import com.ecoprint.app.domain.model.PrintJobConfig
import com.ecoprint.app.domain.model.PrintProtocol
import com.ecoprint.app.domain.model.PrintQualityOption
import com.ecoprint.app.domain.model.PrinterCapabilities
import com.hp.jipp.encoding.IppInputStream
import com.hp.jipp.encoding.IppOutputStream
import com.hp.jipp.encoding.IppPacket
import com.hp.jipp.encoding.Tag
import com.hp.jipp.model.Operation
import com.hp.jipp.model.PrintColorMode
import com.hp.jipp.model.PrintQuality
import com.hp.jipp.model.Sides
import com.hp.jipp.model.Status
import com.hp.jipp.model.Types
import com.hp.jipp.pdl.ColorSpace
import com.hp.jipp.pdl.OutputSettings
import com.hp.jipp.pdl.RenderableDocument
import com.hp.jipp.pdl.RenderablePage
import com.hp.jipp.pdl.pwg.PwgSettings
import com.hp.jipp.pdl.pwg.PwgWriter
import com.hp.jipp.trans.IppClientTransport
import com.hp.jipp.trans.IppPacketData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import kotlin.math.roundToInt

class IppPrintClient(private val context: Context) {

    private val transport = HttpIppTransport()

    suspend fun probePrinter(ip: String, port: Int = 631, knownName: String? = null): DiscoveredPrinter? =
        withContext(Dispatchers.IO) {
            val candidatePaths = listOf("/ipp/print", "/ipp", "/")
            for (useTls in listOf(false, true)) {
                val scheme = if (useTls) "https" else "http"
                for (path in candidatePaths) {
                    val httpUri = URI.create("$scheme://$ip:$port$path")
                    val ippUri = URI.create(if (useTls) "ipps://$ip:$port$path" else "ipp://$ip:$port$path")
                    val result = runCatching {
                        val request = IppPacket.getPrinterAttributes(ippUri)
                            .putOperationAttributes(
                                Types.requestedAttributes.of(
                                    "printer-name",
                                    "printer-make-and-model",
                                    "document-format-supported",
                                    "sides-supported",
                                    "media-supported",
                                    "print-color-mode-supported",
                                    "marker-names",
                                    "marker-colors",
                                    "marker-levels"
                                )
                            )
                            .build()
                        transport.sendData(httpUri, IppPacketData(request))
                    }.getOrNull() ?: continue

                    val response = result.packet
                    if (response.status != Status.successfulOk &&
                        response.status != Status.successfulOkIgnoredOrSubstitutedAttributes
                    ) {
                        continue
                    }

                    val attrs = response[Tag.printerAttributes]
                    val makeModel = response.getString(Tag.printerAttributes, Types.printerMakeAndModel)
                    val printerName = response.getString(Tag.printerAttributes, Types.printerName)
                    val friendlyName = makeModel?.takeIf { it.isNotBlank() }
                        ?: knownName?.takeIf { it.isNotBlank() }
                        ?: printerName?.takeIf { it.isNotBlank() }
                        ?: "Epson EcoTank ($ip)"

                    val formats = attrs?.getStrings(Types.documentFormatSupported)?.toSet() ?: emptySet()
                    val sidesSupported = attrs?.getStrings(Types.sidesSupported)?.toSet() ?: emptySet()
                    val colorModes = attrs?.getStrings(Types.printColorModeSupported)?.toSet() ?: emptySet()
                    val mediaStrings = attrs?.getStrings(Types.mediaSupported)?.toSet() ?: emptySet()

                    val markerNames = attrs?.get("marker-names")?.strings() ?: emptyList()
                    val markerColors = attrs?.get("marker-colors")?.strings() ?: emptyList()
                    val markerLevels = attrs?.get("marker-levels")?.mapNotNull {
                        (it as? Number)?.toInt() ?: it.toString().toIntOrNull()
                    } ?: emptyList()
                    val inkLevels = buildInkLevels(markerNames, markerColors, markerLevels)

                    val supportedMedia = if (mediaStrings.isEmpty()) {
                        PaperSize.entries
                    } else {
                        PaperSize.entries.filter { size ->
                            mediaStrings.any { it.contains(size.pwgMediaName.substringBeforeLast('_'), ignoreCase = true) }
                        }.ifEmpty { PaperSize.entries }
                    }

                    return@withContext DiscoveredPrinter(
                        id = "ipp:$ip:$port",
                        name = friendlyName,
                        ipAddress = ip,
                        port = port,
                        protocol = PrintProtocol.AUTO,
                        capabilities = PrinterCapabilities(
                            supportsIpp = true,
                            supportsEscprRaw = false,
                            supportsPdfDirect = "application/pdf" in formats,
                            supportsPwgRaster = "image/pwg-raster" in formats || formats.isEmpty(),
                            supportsDuplex = sidesSupported.any {
                                it == Sides.twoSidedLongEdge || it == Sides.twoSidedShortEdge
                            },
                            supportsBorderless = true,
                            supportsColor = colorModes.isEmpty() || PrintColorMode.color in colorModes,
                            ippPath = path,
                            useTls = useTls,
                            supportedMedia = supportedMedia
                        ),
                        isOnline = true,
                        inkLevels = inkLevels
                    )
                }
            }
            null
        }

    suspend fun sendPrintJob(
        printer: DiscoveredPrinter,
        pdfFile: File,
        jobName: String,
        config: PrintJobConfig,
        onProgress: (currentPage: Int, totalPages: Int) -> Unit,
        isCancelled: () -> Boolean
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val scheme = if (printer.capabilities.useTls) "https" else "http"
            val ippScheme = if (printer.capabilities.useTls) "ipps" else "ipp"
            val port = if (printer.port in 1..65535) printer.port else 631
            val path = printer.capabilities.ippPath.ifBlank { "/ipp/print" }
            val httpUri = URI.create("$scheme://${printer.ipAddress}:$port$path")
            val ippUri = URI.create("$ippScheme://${printer.ipAddress}:$port$path")

            val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val totalPages = pfd.use { PdfRenderer(it).use { r -> r.pageCount } }
            if (totalPages <= 0) error("Das Dokument enthält keine Seiten.")

            val usePdfDirect = printer.capabilities.supportsPdfDirect && !config.isBorderless && config.collate
            val ippSides = when (config.duplex) {
                DuplexOption.LONG_EDGE -> Sides.twoSidedLongEdge
                DuplexOption.SHORT_EDGE -> Sides.twoSidedShortEdge
                else -> Sides.oneSided
            }
            val ippQuality = when (config.quality) {
                PrintQualityOption.DRAFT -> PrintQuality.draft
                PrintQualityOption.NORMAL -> PrintQuality.normal
                PrintQualityOption.HIGH -> PrintQuality.high
            }
            val ippColor = when (config.colorMode) {
                ColorModeOption.COLOR -> PrintColorMode.color
                ColorModeOption.MONOCHROME -> PrintColorMode.monochrome
            }

            if (usePdfDirect) {
                onProgress(1, totalPages)
                val packet = IppPacket.printJob(ippUri)
                    .putOperationAttributes(
                        Types.requestingUserName.of("EcoPrint"),
                        Types.jobName.of(jobName),
                        Types.documentFormat.of("application/pdf")
                    )
                    .putJobAttributes(
                        Types.copies.of(config.copies.coerceIn(1, 99)),
                        Types.sides.of(ippSides),
                        Types.printQuality.of(ippQuality),
                        Types.printColorMode.of(ippColor),
                        Types.media.of(config.paperSize.pwgMediaName)
                    )
                    .build()

                val response = FileInputStream(pdfFile).use { pdfStream ->
                    transport.sendData(httpUri, IppPacketData(packet, pdfStream))
                }
                checkIppSuccess(response.packet)
                onProgress(totalPages, totalPages)
                totalPages * config.copies.coerceIn(1, 99)
            } else {
                val dpi = if (config.quality == PrintQualityOption.HIGH) 360 else 300
                val pwgColorSpace = if (config.colorMode == ColorModeOption.MONOCHROME) {
                    ColorSpace.Grayscale
                } else {
                    ColorSpace.Rgb
                }
                val outputSettings = OutputSettings(
                    colorSpace = pwgColorSpace,
                    sides = ippSides,
                    source = config.paperTray.ippSource,
                    quality = ippQuality,
                    reversed = false,
                    copies = config.copies.coerceIn(1, 99)
                )
                val pwgSettings = PwgSettings(
                    output = outputSettings,
                    allowPadding = ippSides != Sides.oneSided
                )

                val packet = IppPacket.printJob(ippUri)
                    .putOperationAttributes(
                        Types.requestingUserName.of("EcoPrint"),
                        Types.jobName.of(jobName),
                        Types.documentFormat.of("image/pwg-raster")
                    )
                    .putJobAttributes(
                        Types.copies.of(1),
                        Types.sides.of(ippSides),
                        Types.printQuality.of(ippQuality),
                        Types.printColorMode.of(ippColor),
                        Types.media.of(config.paperSize.pwgMediaName)
                    )
                    .build()

                val pipedOut = PipedOutputStream()
                val pipedIn = PipedInputStream(pipedOut, 64 * 1024)
                var writerError: Throwable? = null

                val writerThread = thread(start = true, name = "pwg-raster-writer") {
                    try {
                        BufferedOutputStream(pipedOut, 32 * 1024).use { buffered ->
                            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                                PdfRenderer(fd).use { renderer ->
                                    val doc = PdfRenderableDocument(
                                        renderer = renderer,
                                        dpi = dpi,
                                        paperSize = config.paperSize,
                                        onProgress = { pageIdx ->
                                            if (isCancelled()) throw InterruptedException("Cancelled")
                                            onProgress(pageIdx + 1, totalPages)
                                        },
                                        isCancelled = isCancelled
                                    )
                                    PwgWriter(buffered, pwgSettings).write(doc)
                                }
                            }
                        }
                    } catch (t: Throwable) {
                        writerError = t
                        runCatching { pipedOut.close() }
                    }
                }

                val response = try {
                    transport.sendData(httpUri, IppPacketData(packet, pipedIn))
                } finally {
                    writerThread.join(10_000)
                }

                writerError?.let { throw it }
                checkIppSuccess(response.packet)
                totalPages * config.copies.coerceIn(1, 99)
            }
        }
    }

    private fun checkIppSuccess(packet: IppPacket) {
        if (packet.status != Status.successfulOk &&
            packet.status != Status.successfulOkIgnoredOrSubstitutedAttributes &&
            packet.status != Status.successfulOkConflictingAttributes
        ) {
            val statusMessage = packet.getString(Tag.operationAttributes, Types.statusMessage)
            error("IPP-Fehler (${packet.status}): ${statusMessage ?: "Druckauftrag abgelehnt"}")
        }
    }

    private fun buildInkLevels(
        names: List<String>,
        colors: List<String>,
        levels: List<Int>
    ): List<InkLevel> {
        val count = minOf(names.size, levels.size)
        if (count == 0) return emptyList()
        return (0 until count).map { idx ->
            val rawColor = colors.getOrNull(idx)?.removePrefix("#")
            val parsedColor = rawColor?.toLongOrNull(16)?.let { 0xFF000000L or it }
                ?: guessInkColor(names[idx])
            InkLevel(
                name = names[idx],
                colorHex = parsedColor,
                percent = levels[idx].coerceIn(0, 100)
            )
        }
    }

    private fun guessInkColor(name: String): Long {
        val lower = name.lowercase()
        return when {
            "cyan" in lower -> 0xFF06B6D4
            "magenta" in lower -> 0xFFEC4899
            "yellow" in lower || "gelb" in lower -> 0xFFEAB308
            else -> 0xFF1E293B
        }
    }

    private class PdfRenderableDocument(
        private val renderer: PdfRenderer,
        override val dpi: Int,
        private val paperSize: PaperSize,
        private val onProgress: (Int) -> Unit,
        private val isCancelled: () -> Boolean
    ) : RenderableDocument() {

        private val widthPx = (paperSize.widthMm * dpi / 25.4f).roundToInt().coerceAtLeast(100)
        private val heightPx = (paperSize.heightMm * dpi / 25.4f).roundToInt().coerceAtLeast(100)

        override fun iterator(): Iterator<RenderablePage> = object : Iterator<RenderablePage> {
            private var index = 0
            override fun hasNext(): Boolean = index < renderer.pageCount
            override fun next(): RenderablePage {
                val pageIdx = index++
                return LazyPdfRenderablePage(
                    renderer = renderer,
                    pageIndex = pageIdx,
                    widthPixels = widthPx,
                    heightPixels = heightPx,
                    onRenderStarted = { onProgress(pageIdx) },
                    isCancelled = isCancelled
                )
            }
        }
    }

    private class LazyPdfRenderablePage(
        private val renderer: PdfRenderer,
        private val pageIndex: Int,
        widthPixels: Int,
        heightPixels: Int,
        private val onRenderStarted: () -> Unit,
        private val isCancelled: () -> Boolean
    ) : RenderablePage(widthPixels, heightPixels) {

        private var cachedBitmap: Bitmap? = null
        private var rowPixels: IntArray? = null

        private fun ensureBitmap(): Bitmap {
            cachedBitmap?.let { return it }
            onRenderStarted()
            val bmp = Bitmap.createBitmap(widthPixels, heightPixels, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(Color.WHITE)
            renderer.openPage(pageIndex).use { page ->
                renderPdfPageFitted(page, bmp)
            }
            cachedBitmap = bmp
            rowPixels = IntArray(widthPixels)
            return bmp
        }

        override fun render(
            yOffset: Int,
            swathHeight: Int,
            colorSpace: ColorSpace,
            byteArray: ByteArray
        ) {
            if (isCancelled()) throw InterruptedException("Cancelled")
            val bmp = ensureBitmap()
            val pixels = rowPixels ?: IntArray(widthPixels).also { rowPixels = it }
            val bpp = colorSpace.bytesPerPixel
            var outIdx = 0

            for (row in 0 until swathHeight) {
                val y = (yOffset + row).coerceIn(0, heightPixels - 1)
                bmp.getPixels(pixels, 0, widthPixels, 0, y, widthPixels, 1)
                for (x in 0 until widthPixels) {
                    val px = pixels[x]
                    val r = (px ushr 16) and 0xFF
                    val g = (px ushr 8) and 0xFF
                    val b = px and 0xFF
                    when (bpp) {
                        1 -> {
                            val lum = (77 * r + 150 * g + 29 * b) ushr 8
                            byteArray[outIdx++] = lum.toByte()
                        }
                        3 -> {
                            byteArray[outIdx++] = r.toByte()
                            byteArray[outIdx++] = g.toByte()
                            byteArray[outIdx++] = b.toByte()
                        }
                        else -> {
                            byteArray[outIdx++] = r.toByte()
                            byteArray[outIdx++] = g.toByte()
                            byteArray[outIdx++] = b.toByte()
                            byteArray[outIdx++] = 0xFF.toByte()
                        }
                    }
                }
            }

            if (yOffset + swathHeight >= heightPixels) {
                cachedBitmap?.recycle()
                cachedBitmap = null
                rowPixels = null
            }
        }
    }

    private class HttpIppTransport : IppClientTransport {

        private val lanSslFactory by lazy {
            val trustAllPrivate = arrayOf<TrustManager>(
                object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }
            )
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, trustAllPrivate, SecureRandom())
            ctx.socketFactory
        }

        override fun sendData(uri: URI, request: IppPacketData): IppPacketData {
            val url = URL(uri.toString())
            val conn = url.openConnection() as HttpURLConnection
            if (conn is HttpsURLConnection) {
                val addr = InetAddress.getByName(url.host)
                if (addr.isSiteLocalAddress || addr.isLinkLocalAddress || addr.isLoopbackAddress) {
                    conn.sslSocketFactory = lanSslFactory
                    conn.setHostnameVerifier { _, _ -> true }
                }
            }

            conn.requestMethod = "POST"
            conn.connectTimeout = 5_000
            conn.readTimeout = 45_000
            conn.doOutput = true
            conn.doInput = true
            conn.setRequestProperty("Content-Type", "application/ipp")
            conn.setRequestProperty("Accept", "application/ipp")
            conn.setChunkedStreamingMode(16 * 1024)

            try {
                BufferedOutputStream(conn.outputStream, 16 * 1024).use { out ->
                    IppOutputStream(out).use { ippOut ->
                        ippOut.write(request.packet)
                        request.data?.copyTo(out, bufferSize = 16 * 1024)
                    }
                    out.flush()
                }

                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IOException("HTTP $code beim Senden an ${uri.host}:${uri.port}")
                }

                val responseBytes = conn.inputStream.use { it.readBytes() }
                val responsePacket = IppInputStream(ByteArrayInputStream(responseBytes)).use { it.readPacket() }
                return IppPacketData(responsePacket)
            } finally {
                conn.disconnect()
            }
        }
    }
}
