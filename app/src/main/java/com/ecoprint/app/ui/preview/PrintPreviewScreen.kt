package com.ecoprint.app.ui.preview

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FlipToBack
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ecoprint.app.domain.model.ColorModeOption
import com.ecoprint.app.domain.model.DiscoveredPrinter
import com.ecoprint.app.domain.model.DuplexOption
import com.ecoprint.app.domain.model.ImageScaleMode
import com.ecoprint.app.domain.model.MarginPreset
import com.ecoprint.app.domain.model.MarkdownFontScale
import com.ecoprint.app.domain.model.MediaType
import com.ecoprint.app.domain.model.OrientationOption
import com.ecoprint.app.domain.model.PageRangeMode
import com.ecoprint.app.domain.model.PaperSize
import com.ecoprint.app.domain.model.PaperTray
import com.ecoprint.app.domain.model.PrintDocumentSource
import com.ecoprint.app.domain.model.PrintJobConfig
import com.ecoprint.app.domain.model.PrintQualityOption
import com.ecoprint.app.ui.components.PrinterTopBar
import com.ecoprint.app.ui.theme.EcoEmerald

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PrintPreviewScreen(
    uiState: PrintPreviewUiState,
    selectedPrinter: DiscoveredPrinter?,
    isScanningPrinters: Boolean,
    onBack: () -> Unit,
    onSelectPrinterClick: () -> Unit,
    onUpdateConfig: ((PrintJobConfig) -> PrintJobConfig) -> Unit,
    renderPage: suspend (Int, Int) -> Bitmap?,
    onPrintClick: () -> Unit,
    onContinueManualDuplex: () -> Unit,
    onCancelPrint: () -> Unit,
    onDismissProgress: () -> Unit
) {
    val config = uiState.config
    val isMarkdown = uiState.source is PrintDocumentSource.MarkdownSource
    val isImages = uiState.source is PrintDocumentSource.ImagesSource

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(
                            text = uiState.source?.displayName ?: "Druckvorschau",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Zurück")
                        }
                    }
                )
                PrinterTopBar(
                    selectedPrinter = selectedPrinter,
                    isScanning = isScanningPrinters,
                    onSelectPrinterClick = onSelectPrinterClick
                )
            }
        },
        bottomBar = {
            Surface(
                tonalElevation = 6.dp,
                shadowElevation = 8.dp,
                color = MaterialTheme.colorScheme.surface
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        val sheetsText = if (uiState.pageCount > 0) {
                            "${uiState.pageCount} Blatt × ${config.copies}"
                        } else {
                            "Wird vorbereitet..."
                        }
                        Text(
                            text = sheetsText,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${config.paperSize.shortLabel} · ${config.colorMode.displayName} · ${selectedPrinter?.name ?: "Kein Drucker"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Button(
                        onClick = onPrintClick,
                        enabled = !uiState.isComposing && uiState.composedPdfFile != null,
                        modifier = Modifier.height(48.dp)
                    ) {
                        Icon(Icons.Rounded.Print, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("DRUCKEN", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Top 52% Live Page Preview
            PreviewPagerPane(
                uiState = uiState,
                renderPage = renderPage,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.52f)
            )

            HorizontalDivider()

            // Bottom 48% NokoPrint Settings Panel
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.48f)
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Quick Controls Card
                QuickPrintControls(config = config, onUpdateConfig = onUpdateConfig)

                if (isMarkdown) {
                    ExpandableSettingsSection(title = "Obsidian Markdown-Optionen", initiallyExpanded = true) {
                        RowSwitch(
                            label = "YAML-Frontmatter drucken",
                            checked = config.showYamlFrontmatter,
                            onCheckedChange = { v -> onUpdateConfig { it.copy(showYamlFrontmatter = v) } }
                        )
                        RowSwitch(
                            label = "Notiztitel als Kopfzeile",
                            checked = config.showMarkdownHeaderTitle,
                            onCheckedChange = { v -> onUpdateConfig { it.copy(showMarkdownHeaderTitle = v) } }
                        )
                        Text("Schriftgröße", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MarkdownFontScale.entries.forEach { scale ->
                                FilterChip(
                                    selected = config.markdownFontScale == scale,
                                    onClick = { onUpdateConfig { it.copy(markdownFontScale = scale) } },
                                    label = { Text(scale.displayName) }
                                )
                            }
                        }
                    }
                }

                // Pages & Layout Section
                ExpandableSettingsSection(title = "Seitenbereich & Layout", initiallyExpanded = false) {
                    Text(
                        text = "Seitenbereich (Quelle: ${uiState.sourcePageCount} Seiten)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PageRangeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = config.pageRangeMode == mode,
                                onClick = { onUpdateConfig { it.copy(pageRangeMode = mode) } },
                                label = { Text(mode.displayName) }
                            )
                        }
                    }
                    if (config.pageRangeMode == PageRangeMode.CUSTOM) {
                        OutlinedTextField(
                            value = config.customPageRange,
                            onValueChange = { expr -> onUpdateConfig { it.copy(customPageRange = expr) } },
                            label = { Text("Seiten (z. B. 1-3, 5)") },
                            singleLine = true,
                            isError = uiState.pageRangeError != null,
                            supportingText = uiState.pageRangeError?.let { err -> { Text(err) } },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    RowSwitch(
                        label = "Umgekehrte Seitenreihenfolge",
                        checked = config.reverseOrder,
                        onCheckedChange = { v -> onUpdateConfig { it.copy(reverseOrder = v) } }
                    )
                    RowSwitch(
                        label = "Kopien sortieren (Kollationieren)",
                        checked = config.collate,
                        onCheckedChange = { v -> onUpdateConfig { it.copy(collate = v) } }
                    )

                    Text(
                        text = if (isImages) "Fotos pro Blatt (Collage / N-up)" else "Seiten pro Blatt (N-up)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 4, 6, 9).forEach { n ->
                            FilterChip(
                                selected = config.pagesPerSheet == n,
                                onClick = { onUpdateConfig { it.copy(pagesPerSheet = n) } },
                                label = { Text("$n") }
                            )
                        }
                    }

                    if (isImages) {
                        Text("Bildanpassung", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ImageScaleMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = config.imageScaleMode == mode,
                                    onClick = { onUpdateConfig { it.copy(imageScaleMode = mode) } },
                                    label = { Text(mode.displayName) }
                                )
                            }
                        }
                    }

                    Text("Seitenränder", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MarginPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = config.marginPreset == preset,
                                onClick = { onUpdateConfig { it.copy(marginPreset = preset) } },
                                label = { Text(preset.displayName) }
                            )
                        }
                    }
                    if (config.marginPreset == MarginPreset.CUSTOM) {
                        CustomMarginsEditor(config = config, onUpdateConfig = onUpdateConfig)
                    }
                }

                // Hardware & Paper Section
                ExpandableSettingsSection(title = "Drucker & Papier-Optionen", initiallyExpanded = false) {
                    Text("Papierformat", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PaperSize.entries.forEach { size ->
                            FilterChip(
                                selected = config.paperSize == size,
                                onClick = { onUpdateConfig { it.copy(paperSize = size) } },
                                label = { Text(size.shortLabel) }
                            )
                        }
                    }

                    Text("Papierart", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MediaType.entries.forEach { media ->
                            FilterChip(
                                selected = config.mediaType == media,
                                onClick = { onUpdateConfig { it.copy(mediaType = media) } },
                                label = { Text(media.displayName) }
                            )
                        }
                    }

                    Text("Papierfach / Einzug", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PaperTray.entries.forEach { tray ->
                            FilterChip(
                                selected = config.paperTray == tray,
                                onClick = { onUpdateConfig { it.copy(paperTray = tray) } },
                                label = { Text(tray.displayName) }
                            )
                        }
                    }

                    Text("Druckqualität", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PrintQualityOption.entries.forEach { q ->
                            FilterChip(
                                selected = config.quality == q,
                                onClick = { onUpdateConfig { it.copy(quality = q) } },
                                label = { Text(q.displayName) }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    PrintProgressDialogs(
        progressState = uiState.progressState,
        onContinueManualDuplex = onContinueManualDuplex,
        onCancelPrint = onCancelPrint,
        onDismiss = onDismissProgress
    )
}

@Composable
private fun PreviewPagerPane(
    uiState: PrintPreviewUiState,
    renderPage: suspend (Int, Int) -> Bitmap?,
    modifier: Modifier = Modifier
) {
    var zoomScale by remember { mutableFloatStateOf(1f) }
    val pageCount = uiState.pageCount.coerceAtLeast(1)
    val pagerState = rememberPagerState(pageCount = { pageCount })

    LaunchedEffect(uiState.composedPdfFile) {
        zoomScale = 1f
    }

    Box(
        modifier = modifier
            .background(Color(0xFFE2E8F0))
            .padding(10.dp),
        contentAlignment = Alignment.Center
    ) {
        if (uiState.composeError != null) {
            Text(
                text = uiState.composeError,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium
            )
        } else if (uiState.pageCount <= 0) {
            CircularProgressIndicator()
        } else {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = zoomScale <= 1.05f
            ) { pageIndex ->
                val bitmap by produceState<Bitmap?>(
                    initialValue = null,
                    key1 = uiState.composedPdfFile,
                    key2 = pageIndex
                ) {
                    value = renderPage(pageIndex, 960)
                }

                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    val aspect = (uiState.config.paperSize.widthMm / uiState.config.paperSize.heightMm)
                    Surface(
                        shadowElevation = 6.dp,
                        shape = RoundedCornerShape(4.dp),
                        color = Color.White,
                        modifier = Modifier
                            .padding(vertical = 8.dp)
                            .aspectRatio(
                                if (uiState.config.orientation == OrientationOption.LANDSCAPE) 1f / aspect else aspect,
                                matchHeightConstraintsFirst = true
                            )
                            .graphicsLayer(
                                scaleX = zoomScale,
                                scaleY = zoomScale
                            )
                            .pointerInput(Unit) {
                                detectTransformGestures { _, _, zoom, _ ->
                                    zoomScale = (zoomScale * zoom).coerceIn(1f, 3f)
                                }
                            }
                    ) {
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap!!.asImageBitmap(),
                                contentDescription = "Seite ${pageIndex + 1}",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp))
                            }
                        }
                    }
                }
            }

            // Page pill + zoom button
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color.Black.copy(alpha = 0.65f)
                ) {
                    Text(
                        text = "Seite ${pagerState.currentPage + 1} / ${uiState.pageCount}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color.Black.copy(alpha = 0.65f),
                    modifier = Modifier.clickable {
                        zoomScale = if (zoomScale > 1.2f) 1f else 2f
                    }
                ) {
                    Icon(
                        imageVector = if (zoomScale > 1.2f) Icons.Rounded.ZoomOut else Icons.Rounded.ZoomIn,
                        contentDescription = "Zoom",
                        tint = Color.White,
                        modifier = Modifier.padding(6.dp).size(18.dp)
                    )
                }
            }
        }

        if (uiState.isComposing) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color.Black.copy(alpha = 0.72f),
                modifier = Modifier.align(Alignment.TopEnd)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Aktualisiere...", color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun QuickPrintControls(
    config: PrintJobConfig,
    onUpdateConfig: ((PrintJobConfig) -> PrintJobConfig) -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Copies + Color Mode Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Kopien", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(modifier = Modifier.width(8.dp))
                    IconButton(
                        onClick = { onUpdateConfig { it.copy(copies = (it.copies - 1).coerceAtLeast(1)) } },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Rounded.Remove, contentDescription = "Weniger")
                    }
                    Text(
                        text = "${config.copies}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp)
                    )
                    IconButton(
                        onClick = { onUpdateConfig { it.copy(copies = (it.copies + 1).coerceAtMost(99)) } },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Mehr")
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ColorModeOption.entries.forEach { mode ->
                        FilterChip(
                            selected = config.colorMode == mode,
                            onClick = { onUpdateConfig { it.copy(colorMode = mode) } },
                            label = { Text(if (mode == ColorModeOption.COLOR) "Farbe" else "S/W") }
                        )
                    }
                }
            }

            // Orientation
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Ausrichtung:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                OrientationOption.entries.forEach { orient ->
                    FilterChip(
                        selected = config.orientation == orient,
                        onClick = { onUpdateConfig { it.copy(orientation = orient) } },
                        label = { Text(orient.displayName) }
                    )
                }
            }

            // Duplex
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Duplex:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                DuplexOption.entries.forEach { dup ->
                    FilterChip(
                        selected = config.duplex == dup,
                        onClick = { onUpdateConfig { it.copy(duplex = dup) } },
                        label = { Text(dup.shortLabel) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpandableSettingsSection(
    title: String,
    initiallyExpanded: Boolean,
    content: @Composable () -> Unit
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun RowSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun CustomMarginsEditor(
    config: PrintJobConfig,
    onUpdateConfig: ((PrintJobConfig) -> PrintJobConfig) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        MarginField("Oben mm", config.customMarginTopMm, Modifier.weight(1f)) { v ->
            onUpdateConfig { it.copy(customMarginTopMm = v) }
        }
        MarginField("Unten mm", config.customMarginBottomMm, Modifier.weight(1f)) { v ->
            onUpdateConfig { it.copy(customMarginBottomMm = v) }
        }
        MarginField("Links mm", config.customMarginLeftMm, Modifier.weight(1f)) { v ->
            onUpdateConfig { it.copy(customMarginLeftMm = v) }
        }
        MarginField("Rechts mm", config.customMarginRightMm, Modifier.weight(1f)) { v ->
            onUpdateConfig { it.copy(customMarginRightMm = v) }
        }
    }
}

@Composable
private fun MarginField(
    label: String,
    valueMm: Float,
    modifier: Modifier = Modifier,
    onChange: (Float) -> Unit
) {
    var text by remember(valueMm) { mutableStateOf(valueMm.toInt().toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = { raw ->
            text = raw
            raw.toFloatOrNull()?.let { onChange(it.coerceIn(0f, 50f)) }
        },
        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier
    )
}

@Composable
private fun PrintProgressDialogs(
    progressState: PrintProgressState,
    onContinueManualDuplex: () -> Unit,
    onCancelPrint: () -> Unit,
    onDismiss: () -> Unit
) {
    when (progressState) {
        PrintProgressState.Idle -> Unit
        is PrintProgressState.Printing -> {
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Druckvorgang läuft") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(progressState.phaseLabel)
                        val progress = if (progressState.totalPages > 0) {
                            (progressState.currentPage.toFloat() / progressState.totalPages.toFloat()).coerceIn(0f, 1f)
                        } else 0f
                        if (progressState.currentPage > 0) {
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = onCancelPrint) {
                        Text("Abbrechen")
                    }
                }
            )
        }
        is PrintProgressState.ManualDuplexWaitForFlip -> {
            AlertDialog(
                onDismissRequest = {},
                icon = { Icon(Icons.Rounded.FlipToBack, contentDescription = null) },
                title = { Text("Blätter wenden für Rückseiten") },
                text = {
                    Text(
                        "Die ${progressState.frontPagesPrinted} Vorderseite(n) wurden gedruckt.\n\n" +
                            "Lege den gedruckten Papierstapel mit der bedruckten Seite nach unten (bzw. je nach EcoTank-Einzug unbedruckte Seite nach oben/vorne) wieder in das Papierfach ein und tippe danach auf \"Rückseiten drucken\"."
                    )
                },
                confirmButton = {
                    Button(onClick = onContinueManualDuplex) {
                        Text("Rückseiten drucken (${progressState.backSheetCount})")
                    }
                },
                dismissButton = {
                    OutlinedButton(onClick = onCancelPrint) {
                        Text("Abbrechen")
                    }
                }
            )
        }
        is PrintProgressState.Completed -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                icon = { Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = EcoEmerald) },
                title = { Text("Druckauftrag abgeschlossen") },
                text = { Text("${progressState.pagesPrinted} Seite(n) wurden erfolgreich an ${progressState.printerName} übertragen.") },
                confirmButton = {
                    Button(onClick = onDismiss) { Text("OK") }
                }
            )
        }
        is PrintProgressState.Failed -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                icon = { Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                title = { Text("Drucken fehlgeschlagen") },
                text = { Text(progressState.message) },
                confirmButton = {
                    Button(onClick = onDismiss) { Text("Schließen") }
                }
            )
        }
    }
}
