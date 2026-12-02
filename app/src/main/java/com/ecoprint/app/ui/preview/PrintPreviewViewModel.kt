package com.ecoprint.app.ui.preview

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ecoprint.app.EcoPrintApplication
import com.ecoprint.app.document.ComposedDocument
import com.ecoprint.app.document.DocumentLayoutComposer
import com.ecoprint.app.domain.model.DiscoveredPrinter
import com.ecoprint.app.domain.model.DuplexOption
import com.ecoprint.app.domain.model.JobStatus
import com.ecoprint.app.domain.model.PrintDocumentSource
import com.ecoprint.app.domain.model.PrintJobConfig
import com.ecoprint.app.domain.model.PrintJobRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

sealed class PrintProgressState {
    data object Idle : PrintProgressState()
    data class Printing(
        val phaseLabel: String,
        val currentPage: Int,
        val totalPages: Int
    ) : PrintProgressState()

    data class ManualDuplexWaitForFlip(
        val backSheetsPdf: File,
        val backSheetCount: Int,
        val frontPagesPrinted: Int
    ) : PrintProgressState()

    data class Completed(val pagesPrinted: Int, val printerName: String) : PrintProgressState()
    data class Failed(val message: String) : PrintProgressState()
}

data class PrintPreviewUiState(
    val source: PrintDocumentSource? = null,
    val config: PrintJobConfig = PrintJobConfig(),
    val isComposing: Boolean = false,
    val pageCount: Int = 0,
    val sourcePageCount: Int = 0,
    val pageRangeError: String? = null,
    val composeError: String? = null,
    val composedPdfFile: File? = null,
    val progressState: PrintProgressState = PrintProgressState.Idle
)

class PrintPreviewViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as EcoPrintApplication
    private val composer = DocumentLayoutComposer(app, app.obsidianVaultRepository)
    private val transportEngine = app.printTransportEngine
    private val printerRepo = app.printerRepository

    private val _uiState = MutableStateFlow(PrintPreviewUiState())
    val uiState: StateFlow<PrintPreviewUiState> = _uiState.asStateFlow()

    private val composeLock = Mutex()
    private var recomposeJob: Job? = null
    private var printJob: Job? = null
    private var cancelFlag = AtomicBoolean(false)

    private var cachedRendererPfd: ParcelFileDescriptor? = null
    private var cachedRenderer: PdfRenderer? = null
    private var cachedRendererFile: File? = null

    fun setDocumentSource(source: PrintDocumentSource) {
        viewModelScope.launch {
            val savedDefaults = printerRepo.defaultPrintSettings.first()
            val initialConfig = when (source) {
                is PrintDocumentSource.ImagesSource -> savedDefaults
                else -> savedDefaults
            }
            _uiState.value = PrintPreviewUiState(
                source = source,
                config = initialConfig,
                isComposing = true
            )
            triggerRecompose(immediate = true)
        }
    }

    fun updateConfig(transform: (PrintJobConfig) -> PrintJobConfig) {
        val current = _uiState.value
        val updated = transform(current.config)
        if (updated == current.config) return
        _uiState.value = current.copy(config = updated)
        triggerRecompose(immediate = false)
    }

    private fun triggerRecompose(immediate: Boolean) {
        recomposeJob?.cancel()
        recomposeJob = viewModelScope.launch {
            if (!immediate) delay(180L)
            val state = _uiState.value
            val source = state.source ?: return@launch
            _uiState.value = state.copy(isComposing = true, composeError = null)

            composeLock.withLock {
                try {
                    val outFile = File(app.cacheDir, "ecoprint_composed_${System.currentTimeMillis()}.pdf")
                    val composed: ComposedDocument = composer.compose(source, state.config, outFile)

                    closeRenderer()
                    cachedRendererFile?.delete()
                    cachedRendererFile = composed.pdfFile

                    _uiState.value = _uiState.value.copy(
                        isComposing = false,
                        pageCount = composed.pageCount,
                        sourcePageCount = composed.sourcePageCount,
                        pageRangeError = composed.pageRangeError,
                        composedPdfFile = composed.pdfFile,
                        composeError = null
                    )
                } catch (e: Exception) {
                    _uiState.value = _uiState.value.copy(
                        isComposing = false,
                        composeError = e.message ?: "Vorschau konnte nicht erstellt werden."
                    )
                }
            }
        }
    }

    suspend fun renderPreviewPage(pageIndex: Int, targetWidthPx: Int): Bitmap? =
        withContext(Dispatchers.IO) {
            composeLock.withLock {
                val file = _uiState.value.composedPdfFile ?: return@withContext null
                if (!file.exists()) return@withContext null

                if (cachedRenderer == null) {
                    val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    cachedRendererPfd = pfd
                    cachedRenderer = PdfRenderer(pfd)
                }
                val renderer = cachedRenderer ?: return@withContext null
                if (pageIndex !in 0 until renderer.pageCount) return@withContext null

                renderer.openPage(pageIndex).use { page ->
                    val w = targetWidthPx.coerceIn(240, 1440)
                    val h = (w.toFloat() * page.height / page.width.coerceAtLeast(1)).toInt().coerceIn(240, 2048)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    Canvas(bmp).drawColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }

    fun startPrint(printer: DiscoveredPrinter?) {
        if (printer == null) {
            _uiState.value = _uiState.value.copy(
                progressState = PrintProgressState.Failed("Bitte wähle zuerst einen Epson EcoTank Drucker aus.")
            )
            return
        }
        val state = _uiState.value
        val composedFile = state.composedPdfFile
        val source = state.source
        if (composedFile == null || !composedFile.exists() || source == null) {
            _uiState.value = state.copy(
                progressState = PrintProgressState.Failed("Dokument wird noch vorbereitet. Bitte kurz warten.")
            )
            return
        }

        cancelFlag = AtomicBoolean(false)
        printJob?.cancel()
        printJob = viewModelScope.launch {
            printerRepo.saveDefaultSettings(state.config)

            if (state.config.duplex == DuplexOption.MANUAL_DUPLEX && state.pageCount > 1) {
                runManualDuplexFrontPass(printer, composedFile, source.displayName, state.config)
            } else {
                runStandardPrint(printer, composedFile, source.displayName, state.config)
            }
        }
    }

    private suspend fun runStandardPrint(
        printer: DiscoveredPrinter,
        pdfFile: File,
        title: String,
        config: PrintJobConfig
    ) {
        _uiState.value = _uiState.value.copy(
            progressState = PrintProgressState.Printing("Sende Druckauftrag an ${printer.name}...", 0, _uiState.value.pageCount)
        )

        val result = transportEngine.sendJob(
            printer = printer,
            pdfFile = pdfFile,
            jobName = title,
            config = config,
            onProgress = { cur, total ->
                _uiState.value = _uiState.value.copy(
                    progressState = PrintProgressState.Printing("Drucke Seite $cur von $total...", cur, total)
                )
            },
            isCancelled = { cancelFlag.get() }
        )

        result.fold(
            onSuccess = { pages ->
                printerRepo.recordPrintJob(
                    PrintJobRecord(
                        id = UUID.randomUUID().toString(),
                        title = title,
                        printerName = printer.name,
                        pagesPrinted = pages,
                        status = JobStatus.SUCCESS
                    )
                )
                _uiState.value = _uiState.value.copy(
                    progressState = PrintProgressState.Completed(pages, printer.name)
                )
            },
            onFailure = { err ->
                val msg = err.message ?: "Druckfehler"
                printerRepo.recordPrintJob(
                    PrintJobRecord(
                        id = UUID.randomUUID().toString(),
                        title = title,
                        printerName = printer.name,
                        pagesPrinted = 0,
                        status = if (cancelFlag.get()) JobStatus.CANCELLED else JobStatus.FAILED,
                        errorMessage = msg
                    )
                )
                _uiState.value = _uiState.value.copy(
                    progressState = if (cancelFlag.get()) PrintProgressState.Idle else PrintProgressState.Failed(msg)
                )
            }
        )
    }

    private suspend fun runManualDuplexFrontPass(
        printer: DiscoveredPrinter,
        composedFile: File,
        title: String,
        config: PrintJobConfig
    ) {
        _uiState.value = _uiState.value.copy(
            progressState = PrintProgressState.Printing("Bereite Vorderseiten (1/2) vor...", 0, 1)
        )
        val oddFile = File(app.cacheDir, "ecoprint_duplex_front.pdf")
        val evenFile = File(app.cacheDir, "ecoprint_duplex_back.pdf")

        val frontCount = composer.splitSheetsForManualDuplex(composedFile, frontOddSheets = true, reverseForBack = false, outputFile = oddFile)
        val backCount = composer.splitSheetsForManualDuplex(composedFile, frontOddSheets = false, reverseForBack = true, outputFile = evenFile)

        val frontConfig = config.copy(duplex = DuplexOption.NONE, copies = 1)
        val frontResult = transportEngine.sendJob(
            printer = printer,
            pdfFile = oddFile,
            jobName = "$title (Vorderseiten)",
            config = frontConfig,
            onProgress = { cur, total ->
                _uiState.value = _uiState.value.copy(
                    progressState = PrintProgressState.Printing("Vorderseiten: Seite $cur von $total...", cur, total)
                )
            },
            isCancelled = { cancelFlag.get() }
        )

        oddFile.delete()
        frontResult.fold(
            onSuccess = { printedFront ->
                if (backCount <= 0) {
                    evenFile.delete()
                    _uiState.value = _uiState.value.copy(
                        progressState = PrintProgressState.Completed(printedFront, printer.name)
                    )
                } else {
                    _uiState.value = _uiState.value.copy(
                        progressState = PrintProgressState.ManualDuplexWaitForFlip(
                            backSheetsPdf = evenFile,
                            backSheetCount = backCount,
                            frontPagesPrinted = printedFront
                        )
                    )
                }
            },
            onFailure = { err ->
                evenFile.delete()
                _uiState.value = _uiState.value.copy(
                    progressState = if (cancelFlag.get()) {
                        PrintProgressState.Idle
                    } else {
                        PrintProgressState.Failed(err.message ?: "Vorderseiten fehlgeschlagen")
                    }
                )
            }
        )
    }

    fun continueManualDuplexBackPass(printer: DiscoveredPrinter?) {
        val waitState = _uiState.value.progressState as? PrintProgressState.ManualDuplexWaitForFlip ?: return
        if (printer == null) return
        val title = _uiState.value.source?.displayName ?: "Dokument"
        val backConfig = _uiState.value.config.copy(duplex = DuplexOption.NONE, copies = 1)

        cancelFlag = AtomicBoolean(false)
        printJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                progressState = PrintProgressState.Printing("Drucke Rückseiten (2/2)...", 0, waitState.backSheetCount)
            )
            val result = transportEngine.sendJob(
                printer = printer,
                pdfFile = waitState.backSheetsPdf,
                jobName = "$title (Rückseiten)",
                config = backConfig,
                onProgress = { cur, total ->
                    _uiState.value = _uiState.value.copy(
                        progressState = PrintProgressState.Printing("Rückseiten: Seite $cur von $total...", cur, total)
                    )
                },
                isCancelled = { cancelFlag.get() }
            )
            waitState.backSheetsPdf.delete()

            result.fold(
                onSuccess = { backPrinted ->
                    val totalPrinted = waitState.frontPagesPrinted + backPrinted
                    printerRepo.recordPrintJob(
                        PrintJobRecord(
                            id = UUID.randomUUID().toString(),
                            title = "$title (Manueller Duplex)",
                            printerName = printer.name,
                            pagesPrinted = totalPrinted,
                            status = JobStatus.SUCCESS
                        )
                    )
                    _uiState.value = _uiState.value.copy(
                        progressState = PrintProgressState.Completed(totalPrinted, printer.name)
                    )
                },
                onFailure = { err ->
                    _uiState.value = _uiState.value.copy(
                        progressState = PrintProgressState.Failed(err.message ?: "Rückseiten fehlgeschlagen")
                    )
                }
            )
        }
    }

    fun cancelActivePrint() {
        cancelFlag.set(true)
        val current = _uiState.value.progressState
        if (current is PrintProgressState.ManualDuplexWaitForFlip) {
            current.backSheetsPdf.delete()
        }
        _uiState.value = _uiState.value.copy(progressState = PrintProgressState.Idle)
    }

    fun dismissProgressState() {
        _uiState.value = _uiState.value.copy(progressState = PrintProgressState.Idle)
    }

    private fun closeRenderer() {
        runCatching { cachedRenderer?.close() }
        runCatching { cachedRendererPfd?.close() }
        cachedRenderer = null
        cachedRendererPfd = null
    }

    override fun onCleared() {
        super.onCleared()
        closeRenderer()
        cachedRendererFile?.delete()
    }
}
