package com.ecoprint.app.printer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.ecoprint.app.domain.model.DiscoveredPrinter
import com.ecoprint.app.domain.model.PrintJobConfig
import com.ecoprint.app.domain.model.PrintProtocol
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PrintTransportEngine(
    private val ippPrintClient: IppPrintClient,
    private val escprPrintClient: EscprPrintClient
) {

    suspend fun sendJob(
        printer: DiscoveredPrinter,
        pdfFile: File,
        jobName: String,
        config: PrintJobConfig,
        onProgress: (currentPage: Int, totalPages: Int) -> Unit,
        isCancelled: () -> Boolean
    ): Result<Int> {
        val primaryProtocol = printer.effectiveProtocol()

        if (primaryProtocol == PrintProtocol.IPP) {
            val ippResult = ippPrintClient.sendPrintJob(printer, pdfFile, jobName, config, onProgress, isCancelled)
            if (ippResult.isSuccess) return ippResult

            if (printer.protocol == PrintProtocol.AUTO &&
                printer.capabilities.supportsEscprRaw &&
                !isCancelled()
            ) {
                return escprPrintClient.sendPrintJob(printer, pdfFile, config, onProgress, isCancelled)
            }
            return ippResult
        }

        val escprResult = escprPrintClient.sendPrintJob(printer, pdfFile, config, onProgress, isCancelled)
        if (escprResult.isSuccess) return escprResult

        if (printer.protocol == PrintProtocol.AUTO &&
            printer.capabilities.supportsIpp &&
            !isCancelled()
        ) {
            return ippPrintClient.sendPrintJob(printer, pdfFile, jobName, config, onProgress, isCancelled)
        }
        return escprResult
    }

    fun buildTestPagePdf(context: Context, printer: DiscoveredPrinter): File {
        val outFile = File(context.cacheDir, "ecoprint_test_page.pdf")
        val doc = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
        val page = doc.startPage(pageInfo)
        val c: Canvas = page.canvas
        c.drawColor(Color.WHITE)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(11, 94, 215)
            textSize = 24f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 41, 59)
            textSize = 13f
        }
        val swatchPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        c.drawText("EcoPrint — Testseite", 56f, 80f, titlePaint)
        val dateText = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.GERMANY).format(Date())
        val lines = listOf(
            "Drucker: ${printer.name}",
            "IP-Adresse: ${printer.ipAddress}:${printer.port}",
            "Protokoll: ${printer.effectiveProtocol().label}",
            "Zeitstempel: $dateText",
            "Status: Verbindung erfolgreich getestet."
        )
        var y = 128f
        for (line in lines) {
            c.drawText(line, 56f, y, bodyPaint)
            y += 24f
        }

        val colors = listOf(
            Color.BLACK,
            Color.CYAN,
            Color.MAGENTA,
            Color.YELLOW,
            Color.rgb(16, 185, 129),
            Color.rgb(11, 94, 215)
        )
        var x = 56f
        y += 20f
        for (col in colors) {
            swatchPaint.color = col
            c.drawRect(x, y, x + 70f, y + 36f, swatchPaint)
            x += 80f
        }

        doc.finishPage(page)
        FileOutputStream(outFile).use { doc.writeTo(it) }
        doc.close()
        return outFile
    }
}
