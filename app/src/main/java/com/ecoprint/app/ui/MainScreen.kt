package com.ecoprint.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ecoprint.app.domain.model.PrintDocumentSource
import com.ecoprint.app.domain.model.RecentDocumentItem
import com.ecoprint.app.domain.model.RecentSourceKind
import com.ecoprint.app.ui.components.PrinterTopBar
import com.ecoprint.app.ui.preview.PrintPreviewScreen
import com.ecoprint.app.ui.preview.PrintPreviewViewModel
import com.ecoprint.app.ui.screens.HomeScreen
import com.ecoprint.app.ui.screens.ObsidianVaultScreen
import com.ecoprint.app.ui.screens.PdfTabScreen
import com.ecoprint.app.ui.screens.PhotosTabScreen
import com.ecoprint.app.ui.screens.PrintersScreen
import com.ecoprint.app.ui.viewmodel.MainViewModel

enum class EcoTab(val label: String, val icon: ImageVector) {
    HOME("Start", Icons.Rounded.Home),
    PHOTOS("Fotos", Icons.Rounded.PhotoLibrary),
    PDF("PDFs", Icons.Rounded.PictureAsPdf),
    OBSIDIAN("Obsidian", Icons.Rounded.FolderSpecial),
    PRINTERS("Drucker", Icons.Rounded.Print)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    incomingSource: PrintDocumentSource?,
    onConsumeIncomingSource: () -> Unit,
    mainViewModel: MainViewModel = viewModel(),
    previewViewModel: PrintPreviewViewModel = viewModel()
) {
    val context = LocalContext.current

    var activeTab by remember { mutableStateOf(EcoTab.HOME) }
    var activePreviewSource by remember { mutableStateOf<PrintDocumentSource?>(null) }

    val savedPrinters by mainViewModel.savedPrinters.collectAsState()
    val selectedPrinter by mainViewModel.selectedPrinter.collectAsState()
    val recentDocuments by mainViewModel.recentDocuments.collectAsState()
    val jobHistory by mainViewModel.jobHistory.collectAsState()
    val isScanning by mainViewModel.isScanning.collectAsState()
    val printerStatusMessage by mainViewModel.printerStatusMessage.collectAsState()
    val selectedPhotos by mainViewModel.selectedPhotos.collectAsState()
    val vaultUiState by mainViewModel.vaultUiState.collectAsState()
    val previewUiState by previewViewModel.uiState.collectAsState()

    fun openSourceInPreview(source: PrintDocumentSource) {
        mainViewModel.recordRecentDocument(source)
        previewViewModel.setDocumentSource(source)
        activePreviewSource = source
    }

    LaunchedEffect(incomingSource) {
        if (incomingSource != null) {
            openSourceInPreview(incomingSource)
            onConsumeIncomingSource()
        }
    }

    LaunchedEffect(Unit) {
        if (savedPrinters.isEmpty()) {
            mainViewModel.startPrinterScan()
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20)
    ) { uris ->
        if (uris.isNotEmpty()) {
            mainViewModel.addPhotos(uris)
            activeTab = EcoTab.PHOTOS
        }
    }

    val pdfPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val name = queryDisplayName(context, uri, "Dokument.pdf")
            openSourceInPreview(PrintDocumentSource.PdfSource(uri, name))
        }
    }

    val markdownPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val name = queryDisplayName(context, uri, "Notiz.md")
            openSourceInPreview(
                PrintDocumentSource.MarkdownSource(
                    uri = uri,
                    displayName = name,
                    vaultRootUri = vaultUiState.vaultInfo?.rootUri
                )
            )
        }
    }

    val vaultTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            mainViewModel.linkObsidianVault(treeUri)
            activeTab = EcoTab.OBSIDIAN
        }
    }

    if (activePreviewSource != null) {
        BackHandler {
            activePreviewSource = null
        }
        PrintPreviewScreen(
            uiState = previewUiState,
            selectedPrinter = selectedPrinter,
            isScanningPrinters = isScanning,
            onBack = { activePreviewSource = null },
            onSelectPrinterClick = {
                activePreviewSource = null
                activeTab = EcoTab.PRINTERS
            },
            onUpdateConfig = previewViewModel::updateConfig,
            renderPage = previewViewModel::renderPreviewPage,
            onPrintClick = { previewViewModel.startPrint(selectedPrinter) },
            onContinueManualDuplex = { previewViewModel.continueManualDuplexBackPass(selectedPrinter) },
            onCancelPrint = previewViewModel::cancelActivePrint,
            onDismissProgress = previewViewModel::dismissProgressState
        )
        return
    }

    if (activeTab == EcoTab.OBSIDIAN && vaultUiState.breadcrumbs.size > 1) {
        BackHandler {
            mainViewModel.navigateVaultUp()
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(
                            text = "EcoPrint",
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                )
                PrinterTopBar(
                    selectedPrinter = selectedPrinter,
                    isScanning = isScanning,
                    onSelectPrinterClick = { activeTab = EcoTab.PRINTERS }
                )
            }
        },
        bottomBar = {
            NavigationBar {
                EcoTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label, maxLines = 1) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (activeTab) {
                EcoTab.HOME -> HomeScreen(
                    vaultDisplayName = vaultUiState.vaultInfo?.displayName,
                    recentDocuments = recentDocuments,
                    jobHistory = jobHistory,
                    onPickPhotos = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onPickPdf = { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
                    onOpenObsidianVault = { activeTab = EcoTab.OBSIDIAN },
                    onPickSingleMarkdown = {
                        markdownPickerLauncher.launch(arrayOf("text/markdown", "text/x-markdown", "text/plain", "*/*"))
                    },
                    onOpenRecentDocument = { item ->
                        reopenRecentItem(item)?.let { openSourceInPreview(it) }
                    }
                )
                EcoTab.PHOTOS -> PhotosTabScreen(
                    selectedPhotos = selectedPhotos,
                    onPickPhotos = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onRemovePhoto = mainViewModel::removePhoto,
                    onClearPhotos = mainViewModel::clearPhotos,
                    onOpenPreview = {
                        val photos = selectedPhotos
                        if (photos.isNotEmpty()) {
                            val title = if (photos.size == 1) {
                                queryDisplayName(context, photos.first(), "Foto")
                            } else {
                                "${photos.size} Fotos"
                            }
                            openSourceInPreview(PrintDocumentSource.ImagesSource(photos, title))
                        }
                    }
                )
                EcoTab.PDF -> PdfTabScreen(
                    recentDocuments = recentDocuments,
                    onPickPdf = { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
                    onOpenRecentPdf = { item ->
                        reopenRecentItem(item)?.let { openSourceInPreview(it) }
                    }
                )
                EcoTab.OBSIDIAN -> ObsidianVaultScreen(
                    uiState = vaultUiState,
                    onLinkVaultClick = { vaultTreeLauncher.launch(null) },
                    onPickSingleMarkdownClick = {
                        markdownPickerLauncher.launch(arrayOf("text/markdown", "text/x-markdown", "text/plain", "*/*"))
                    },
                    onSearchQueryChange = mainViewModel::updateVaultSearch,
                    onBreadcrumbClick = mainViewModel::navigateToBreadcrumb,
                    onNavigateUpClick = { mainViewModel.navigateVaultUp() },
                    onRefreshClick = mainViewModel::refreshCurrentVaultFolder,
                    onFolderClick = mainViewModel::openVaultFolder,
                    onMarkdownFileClick = { entry, vaultRoot ->
                        openSourceInPreview(
                            PrintDocumentSource.MarkdownSource(
                                uri = entry.uri,
                                displayName = entry.name,
                                vaultRootUri = vaultRoot
                            )
                        )
                    }
                )
                EcoTab.PRINTERS -> PrintersScreen(
                    printers = savedPrinters,
                    selectedPrinterId = selectedPrinter?.id,
                    isScanning = isScanning,
                    statusMessage = printerStatusMessage,
                    onStartScan = mainViewModel::startPrinterScan,
                    onAddManualPrinter = mainViewModel::addManualPrinter,
                    onSelectPrinter = mainViewModel::selectPrinter,
                    onRemovePrinter = mainViewModel::removePrinter,
                    onPrintTestPage = mainViewModel::printTestPage
                )
            }
        }
    }
}

private fun reopenRecentItem(item: RecentDocumentItem): PrintDocumentSource? {
    val parsedUris = item.uris.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
    if (parsedUris.isEmpty()) return null
    return when (item.kind) {
        RecentSourceKind.PDF -> PrintDocumentSource.PdfSource(parsedUris.first(), item.displayName)
        RecentSourceKind.IMAGES -> PrintDocumentSource.ImagesSource(parsedUris, item.displayName)
        RecentSourceKind.MARKDOWN -> PrintDocumentSource.MarkdownSource(
            uri = parsedUris.first(),
            displayName = item.displayName,
            vaultRootUri = item.vaultRootUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        )
    }
}

fun queryDisplayName(context: Context, uri: Uri, fallback: String): String {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
            } else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: fallback
}
