package com.ecoprint.app.service

import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrintJobInfo
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import com.ecoprint.app.EcoPrintApplication
import com.ecoprint.app.domain.model.ColorModeOption
import com.ecoprint.app.domain.model.DiscoveredPrinter
import com.ecoprint.app.domain.model.DuplexOption
import com.ecoprint.app.domain.model.JobStatus
import com.ecoprint.app.domain.model.MarginPreset
import com.ecoprint.app.domain.model.OrientationOption
import com.ecoprint.app.domain.model.PageRangeMode
import com.ecoprint.app.domain.model.PaperSize
import com.ecoprint.app.domain.model.PrintJobConfig
import com.ecoprint.app.domain.model.PrintJobRecord
import com.ecoprint.app.domain.model.PrintQualityOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class EcoTankPrintService : PrintService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val activeCancellations = ConcurrentHashMap<String, AtomicBoolean>()
    private val activePrintersByLocalId = ConcurrentHashMap<String, DiscoveredPrinter>()

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession {
        return EcoTankDiscoverySession()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        val app = application as EcoPrintApplication
        val jobKey = printJob.id.toString()
        val cancelFlag = AtomicBoolean(false)
        activeCancellations[jobKey] = cancelFlag

        // Copy ParcelFileDescriptor synchronously before returning from onPrintJobQueued!
        val cachedPdf = File(cacheDir, "printservice_${UUID.randomUUID()}.pdf")
        val pfd = printJob.document.data
        if (pfd == null) {
            printJob.fail("Kein Dokumenten-Stream vom System erhalten.")
            activeCancellations.remove(jobKey)
            return
        }

        val copiedOk = runCatching {
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                FileOutputStream(cachedPdf).use { output ->
                    input.copyTo(output, bufferSize = 32 * 1024)
                }
            }
        }.isSuccess

        if (!copiedOk) {
            cachedPdf.delete()
            printJob.fail("Dokument konnte nicht zwischengespeichert werden.")
            activeCancellations.remove(jobKey)
            return
        }

        printJob.start()

        serviceScope.launch {
            try {
                val printerLocalId = printJob.info.printerId?.localId
                val printer = (printerLocalId?.let { activePrintersByLocalId[it] })
                    ?: app.printerRepository.savedPrinters.first().firstOrNull { it.id == printerLocalId }
                    ?: app.printerRepository.getSelectedPrinter()

                if (printer == null) {
                    printJob.fail("Kein Epson EcoTank Drucker gefunden. Bitte Drucker in EcoPrint hinzufügen.")
                    return@launch
                }

                val config = mapPrintJobInfoToConfig(printJob.info)
                val title = printJob.info.label?.takeIf { it.isNotBlank() } ?: "System-Druckauftrag"

                val result = withContext(Dispatchers.IO) {
                    app.printTransportEngine.sendJob(
                        printer = printer,
                        pdfFile = cachedPdf,
                        jobName = title,
                        config = config,
                        onProgress = { cur, total ->
                            val frac = if (total > 0) (cur.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                            serviceScope.launch {
                                if (!cancelFlag.get()) {
                                    runCatching { printJob.setProgress(frac) }
                                }
                            }
                        },
                        isCancelled = { cancelFlag.get() }
                    )
                }

                result.fold(
                    onSuccess = { pagesPrinted ->
                        app.printerRepository.recordPrintJob(
                            PrintJobRecord(
                                id = UUID.randomUUID().toString(),
                                title = title,
                                printerName = printer.name,
                                pagesPrinted = pagesPrinted,
                                status = JobStatus.SUCCESS
                            )
                        )
                        printJob.complete()
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "Unbekannter Druckfehler"
                        app.printerRepository.recordPrintJob(
                            PrintJobRecord(
                                id = UUID.randomUUID().toString(),
                                title = title,
                                printerName = printer.name,
                                pagesPrinted = 0,
                                status = if (cancelFlag.get()) JobStatus.CANCELLED else JobStatus.FAILED,
                                errorMessage = msg
                            )
                        )
                        if (cancelFlag.get()) {
                            printJob.cancel()
                        } else {
                            printJob.fail(msg)
                        }
                    }
                )
            } finally {
                activeCancellations.remove(jobKey)
                cachedPdf.delete()
            }
        }
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        activeCancellations[printJob.id.toString()]?.set(true)
        printJob.cancel()
    }

    private fun mapPrintJobInfoToConfig(info: PrintJobInfo): PrintJobConfig {
        val attrs = info.attributes
        val paperSize = when (attrs.mediaSize?.id) {
            PrintAttributes.MediaSize.ISO_A5.id -> PaperSize.A5
            PrintAttributes.MediaSize.ISO_A6.id -> PaperSize.A6
            PrintAttributes.MediaSize.NA_INDEX_4X6.id -> PaperSize.PHOTO_10X15
            "PHOTO_13X18" -> PaperSize.PHOTO_13X18
            PrintAttributes.MediaSize.NA_LETTER.id -> PaperSize.LETTER
            PrintAttributes.MediaSize.JIS_B5.id -> PaperSize.B5
            else -> PaperSize.A4
        }

        val isLandscape = attrs.mediaSize?.isPortrait == false
        val orientation = if (isLandscape) OrientationOption.LANDSCAPE else OrientationOption.PORTRAIT

        val colorMode = if (attrs.colorMode == PrintAttributes.COLOR_MODE_MONOCHROME) {
            ColorModeOption.MONOCHROME
        } else {
            ColorModeOption.COLOR
        }

        val duplex = when (attrs.duplexMode) {
            PrintAttributes.DUPLEX_MODE_LONG_EDGE -> DuplexOption.LONG_EDGE
            PrintAttributes.DUPLEX_MODE_SHORT_EDGE -> DuplexOption.SHORT_EDGE
            else -> DuplexOption.NONE
        }

        val dpi = attrs.resolution?.horizontalDpi ?: 300
        val quality = if (dpi >= 360) PrintQualityOption.HIGH else PrintQualityOption.NORMAL

        val margins = attrs.minMargins
        val borderless = margins != null &&
            margins.topMils == 0 && margins.bottomMils == 0 &&
            margins.leftMils == 0 && margins.rightMils == 0

        return PrintJobConfig(
            copies = info.copies.coerceIn(1, 99),
            pageRangeMode = PageRangeMode.ALL,
            customPageRange = "",
            orientation = orientation,
            marginPreset = if (borderless) MarginPreset.BORDERLESS else MarginPreset.STANDARD,
            duplex = duplex,
            colorMode = colorMode,
            paperSize = paperSize,
            quality = quality
        )
    }

    private inner class EcoTankDiscoverySession : PrinterDiscoverySession() {
        private var discoveryJob: Job? = null

        override fun onStartPrinterDiscovery(priorityList: MutableList<PrinterId>) {
            val app = application as EcoPrintApplication
            discoveryJob?.cancel()
            discoveryJob = serviceScope.launch {
                val saved = app.printerRepository.savedPrinters.first()
                if (saved.isNotEmpty()) {
                    publishPrinters(saved)
                }
                app.printerDiscoveryManager.discoverPrinters().collect { printer ->
                    app.printerRepository.upsertPrinter(printer)
                    publishPrinters(listOf(printer))
                }
            }
        }

        override fun onStopPrinterDiscovery() {
            discoveryJob?.cancel()
            discoveryJob = null
        }

        override fun onValidatePrinters(printerIds: MutableList<PrinterId>) {
            // Re-publish cached printers as idle
            val toUpdate = printerIds.mapNotNull { pid ->
                activePrintersByLocalId[pid.localId]?.let { buildPrinterInfo(pid, it) }
            }
            if (toUpdate.isNotEmpty()) addPrinters(toUpdate)
        }

        override fun onStartPrinterStateTracking(printerId: PrinterId) {
            val app = application as EcoPrintApplication
            serviceScope.launch {
                val printer = activePrintersByLocalId[printerId.localId]
                    ?: app.printerRepository.savedPrinters.first().firstOrNull { it.id == printerId.localId }
                    ?: return@launch
                activePrintersByLocalId[printerId.localId] = printer
                addPrinters(listOf(buildPrinterInfo(printerId, printer)))
            }
        }

        override fun onStopPrinterStateTracking(printerId: PrinterId) {}

        override fun onDestroy() {
            discoveryJob?.cancel()
            discoveryJob = null
        }

        private fun publishPrinters(printers: List<DiscoveredPrinter>) {
            val infos = printers.map { p ->
                activePrintersByLocalId[p.id] = p
                val pid = generatePrinterId(p.id)
                buildPrinterInfo(pid, p)
            }
            if (infos.isNotEmpty()) addPrinters(infos)
        }

        private fun buildPrinterInfo(printerId: PrinterId, printer: DiscoveredPrinter): PrinterInfo {
            val capsBuilder = PrinterCapabilitiesInfo.Builder(printerId)
                .addMediaSize(PrintAttributes.MediaSize.ISO_A4, true)
                .addMediaSize(PrintAttributes.MediaSize.ISO_A5, false)
                .addMediaSize(PrintAttributes.MediaSize.ISO_A6, false)
                .addMediaSize(PrintAttributes.MediaSize.NA_INDEX_4X6, false)
                .addMediaSize(PrintAttributes.MediaSize("PHOTO_13X18", "Foto 13 × 18 cm (5 × 7\")", 5000, 7000), false)
                .addMediaSize(PrintAttributes.MediaSize.NA_LETTER, false)
                .addMediaSize(PrintAttributes.MediaSize.JIS_B5, false)
                .addResolution(PrintAttributes.Resolution("300dpi", "Standard (300 DPI)", 300, 300), true)
                .addResolution(PrintAttributes.Resolution("360dpi", "Hoch (360 DPI)", 360, 360), false)
                .setColorModes(
                    PrintAttributes.COLOR_MODE_COLOR or PrintAttributes.COLOR_MODE_MONOCHROME,
                    PrintAttributes.COLOR_MODE_COLOR
                )
                .setMinMargins(PrintAttributes.Margins(0, 0, 0, 0))

            if (printer.capabilities.supportsDuplex) {
                capsBuilder.setDuplexModes(
                    PrintAttributes.DUPLEX_MODE_NONE or
                        PrintAttributes.DUPLEX_MODE_LONG_EDGE or
                        PrintAttributes.DUPLEX_MODE_SHORT_EDGE,
                    PrintAttributes.DUPLEX_MODE_NONE
                )
            } else {
                capsBuilder.setDuplexModes(
                    PrintAttributes.DUPLEX_MODE_NONE,
                    PrintAttributes.DUPLEX_MODE_NONE
                )
            }

            return PrinterInfo.Builder(printerId, printer.name, PrinterInfo.STATUS_IDLE)
                .setDescription("${printer.ipAddress} · ${printer.effectiveProtocol().label}")
                .setCapabilities(capsBuilder.build())
                .build()
        }
    }
}
