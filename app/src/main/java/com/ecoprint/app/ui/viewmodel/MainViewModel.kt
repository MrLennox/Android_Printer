package com.ecoprint.app.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ecoprint.app.EcoPrintApplication
import com.ecoprint.app.data.VaultEntry
import com.ecoprint.app.data.VaultInfo
import com.ecoprint.app.domain.model.DiscoveredPrinter
import com.ecoprint.app.domain.model.JobStatus
import com.ecoprint.app.domain.model.PrintDocumentSource
import com.ecoprint.app.domain.model.PrintJobConfig
import com.ecoprint.app.domain.model.PrintJobRecord
import com.ecoprint.app.domain.model.PrintProtocol
import com.ecoprint.app.domain.model.RecentDocumentItem
import com.ecoprint.app.domain.model.RecentSourceKind
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

data class VaultFolderCrumb(
    val uri: Uri,
    val title: String,
    val relativePath: String
)

data class VaultUiState(
    val vaultInfo: VaultInfo? = null,
    val breadcrumbs: List<VaultFolderCrumb> = emptyList(),
    val entries: List<VaultEntry> = emptyList(),
    val searchQuery: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as EcoPrintApplication
    private val printerRepo = app.printerRepository
    private val vaultRepo = app.obsidianVaultRepository
    private val discoveryManager = app.printerDiscoveryManager
    private val transportEngine = app.printTransportEngine

    val savedPrinters: StateFlow<List<DiscoveredPrinter>> = printerRepo.savedPrinters
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val selectedPrinter: StateFlow<DiscoveredPrinter?> = combine(
        printerRepo.savedPrinters,
        printerRepo.selectedPrinterId
    ) { printers, selectedId ->
        printers.firstOrNull { it.id == selectedId } ?: printers.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val recentDocuments: StateFlow<List<RecentDocumentItem>> = printerRepo.recentDocuments
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val jobHistory: StateFlow<List<PrintJobRecord>> = printerRepo.jobHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _printerStatusMessage = MutableStateFlow<String?>(null)
    val printerStatusMessage: StateFlow<String?> = _printerStatusMessage.asStateFlow()

    private val _selectedPhotos = MutableStateFlow<List<Uri>>(emptyList())
    val selectedPhotos: StateFlow<List<Uri>> = _selectedPhotos.asStateFlow()

    private val _vaultUiState = MutableStateFlow(VaultUiState())
    val vaultUiState: StateFlow<VaultUiState> = _vaultUiState.asStateFlow()

    private var scanJob: Job? = null
    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            vaultRepo.linkedVault.collect { info ->
                if (info == null) {
                    _vaultUiState.value = VaultUiState()
                } else if (_vaultUiState.value.vaultInfo?.rootUri != info.rootUri) {
                    val rootCrumb = VaultFolderCrumb(info.rootUri, info.displayName, "")
                    _vaultUiState.value = VaultUiState(
                        vaultInfo = info,
                        breadcrumbs = listOf(rootCrumb),
                        isLoading = true
                    )
                    loadVaultDirectory(info.rootUri, "")
                }
            }
        }
    }

    fun startPrinterScan() {
        if (_isScanning.value) return
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _isScanning.value = true
            _printerStatusMessage.value = "Durchsuche WLAN nach Epson EcoTank Druckern..."
            var foundCount = 0
            try {
                discoveryManager.discoverPrinters().collect { printer ->
                    foundCount++
                    printerRepo.upsertPrinter(printer)
                }
                _printerStatusMessage.value = if (foundCount > 0) {
                    "$foundCount Drucker im Netzwerk gefunden."
                } else {
                    "Kein neuer Drucker gefunden. IP kann manuell hinzugefügt werden."
                }
            } catch (e: Exception) {
                _printerStatusMessage.value = "Suche fehlgeschlagen: ${e.message}"
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun addManualPrinter(ip: String, protocol: PrintProtocol, onComplete: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            _isScanning.value = true
            try {
                val probed = discoveryManager.probeManualIp(ip, protocol)
                if (probed != null) {
                    printerRepo.upsertPrinter(probed)
                    printerRepo.selectPrinter(probed.id)
                    _printerStatusMessage.value = "${probed.name} verbunden."
                    onComplete(true, "${probed.name} erfolgreich verbunden.")
                } else {
                    onComplete(false, "Unter $ip antwortet weder Port 631 (IPP) noch Port 9100 (ESC/P-R).")
                }
            } catch (e: Exception) {
                onComplete(false, e.message ?: "Verbindungsfehler")
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun selectPrinter(printerId: String) {
        viewModelScope.launch {
            printerRepo.selectPrinter(printerId)
        }
    }

    fun removePrinter(printerId: String) {
        viewModelScope.launch {
            printerRepo.removePrinter(printerId)
        }
    }

    fun printTestPage(printer: DiscoveredPrinter) {
        viewModelScope.launch {
            _printerStatusMessage.value = "Sende Testseite an ${printer.name}..."
            val pdf = transportEngine.buildTestPagePdf(app, printer)
            val result = transportEngine.sendJob(
                printer = printer,
                pdfFile = pdf,
                jobName = "EcoPrint Testseite",
                config = PrintJobConfig(),
                onProgress = { _, _ -> },
                isCancelled = { false }
            )
            result.fold(
                onSuccess = {
                    printerRepo.recordPrintJob(
                        PrintJobRecord(
                            id = UUID.randomUUID().toString(),
                            title = "EcoPrint Testseite",
                            printerName = printer.name,
                            pagesPrinted = 1,
                            status = JobStatus.SUCCESS
                        )
                    )
                    _printerStatusMessage.value = "Testseite an ${printer.name} gesendet."
                },
                onFailure = { err ->
                    _printerStatusMessage.value = "Testseite fehlgeschlagen: ${err.message}"
                }
            )
        }
    }

    fun clearPrinterStatusMessage() {
        _printerStatusMessage.value = null
    }

    fun addPhotos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val merged = (_selectedPhotos.value + uris).distinct()
        _selectedPhotos.value = merged
    }

    fun removePhoto(uri: Uri) {
        _selectedPhotos.value = _selectedPhotos.value.filterNot { it == uri }
    }

    fun clearPhotos() {
        _selectedPhotos.value = emptyList()
    }

    fun linkObsidianVault(treeUri: Uri) {
        viewModelScope.launch {
            val info = vaultRepo.linkVault(treeUri)
            val rootCrumb = VaultFolderCrumb(info.rootUri, info.displayName, "")
            _vaultUiState.value = VaultUiState(
                vaultInfo = info,
                breadcrumbs = listOf(rootCrumb),
                isLoading = true
            )
            loadVaultDirectory(info.rootUri, "")
        }
    }

    fun openVaultFolder(entry: VaultEntry) {
        if (!entry.isDirectory) return
        val current = _vaultUiState.value
        val newCrumb = VaultFolderCrumb(entry.uri, entry.name, entry.relativePath)
        _vaultUiState.value = current.copy(
            breadcrumbs = current.breadcrumbs + newCrumb,
            searchQuery = "",
            isLoading = true,
            errorMessage = null
        )
        loadVaultDirectory(entry.uri, entry.relativePath)
    }

    fun navigateToBreadcrumb(index: Int) {
        val current = _vaultUiState.value
        if (index !in current.breadcrumbs.indices) return
        val target = current.breadcrumbs[index]
        _vaultUiState.value = current.copy(
            breadcrumbs = current.breadcrumbs.take(index + 1),
            searchQuery = "",
            isLoading = true,
            errorMessage = null
        )
        loadVaultDirectory(target.uri, target.relativePath)
    }

    fun navigateVaultUp(): Boolean {
        val current = _vaultUiState.value
        if (current.breadcrumbs.size <= 1) return false
        navigateToBreadcrumb(current.breadcrumbs.lastIndex - 1)
        return true
    }

    fun updateVaultSearch(query: String) {
        val current = _vaultUiState.value
        val root = current.vaultInfo?.rootUri ?: return
        _vaultUiState.value = current.copy(searchQuery = query)

        searchJob?.cancel()
        if (query.isBlank()) {
            val topCrumb = current.breadcrumbs.lastOrNull() ?: return
            loadVaultDirectory(topCrumb.uri, topCrumb.relativePath)
            return
        }

        searchJob = viewModelScope.launch {
            _vaultUiState.value = _vaultUiState.value.copy(isLoading = true)
            try {
                val hits = vaultRepo.searchMarkdownFiles(root, query)
                _vaultUiState.value = _vaultUiState.value.copy(
                    entries = hits,
                    isLoading = false,
                    errorMessage = null
                )
            } catch (e: Exception) {
                _vaultUiState.value = _vaultUiState.value.copy(
                    isLoading = false,
                    errorMessage = e.message
                )
            }
        }
    }

    fun refreshCurrentVaultFolder() {
        val current = _vaultUiState.value
        val top = current.breadcrumbs.lastOrNull() ?: return
        loadVaultDirectory(top.uri, top.relativePath)
    }

    private fun loadVaultDirectory(dirUri: Uri, relativePath: String) {
        viewModelScope.launch {
            _vaultUiState.value = _vaultUiState.value.copy(isLoading = true, errorMessage = null)
            try {
                val entries = vaultRepo.listDirectory(dirUri, relativePath)
                _vaultUiState.value = _vaultUiState.value.copy(
                    entries = entries,
                    isLoading = false,
                    errorMessage = null
                )
            } catch (e: Exception) {
                _vaultUiState.value = _vaultUiState.value.copy(
                    entries = emptyList(),
                    isLoading = false,
                    errorMessage = "Ordner konnte nicht gelesen werden: ${e.message}"
                )
            }
        }
    }

    fun recordRecentDocument(source: PrintDocumentSource) {
        viewModelScope.launch {
            val item = when (source) {
                is PrintDocumentSource.PdfSource -> RecentDocumentItem(
                    id = "pdf:${source.uri}",
                    kind = RecentSourceKind.PDF,
                    displayName = source.displayName,
                    uris = listOf(source.uri.toString())
                )
                is PrintDocumentSource.ImagesSource -> RecentDocumentItem(
                    id = "img:${source.uris.joinToString(",")}",
                    kind = RecentSourceKind.IMAGES,
                    displayName = source.displayName,
                    uris = source.uris.map { it.toString() }
                )
                is PrintDocumentSource.MarkdownSource -> RecentDocumentItem(
                    id = "md:${source.uri}",
                    kind = RecentSourceKind.MARKDOWN,
                    displayName = source.displayName,
                    uris = listOf(source.uri.toString()),
                    vaultRootUri = source.vaultRootUri?.toString()
                )
            }
            printerRepo.addRecentDocument(item)
        }
    }
}
