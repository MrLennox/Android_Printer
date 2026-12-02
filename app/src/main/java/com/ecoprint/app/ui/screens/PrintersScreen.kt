package com.ecoprint.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ecoprint.app.domain.model.DiscoveredPrinter
import com.ecoprint.app.domain.model.PrintProtocol
import com.ecoprint.app.ui.theme.EcoEmerald

@Composable
fun PrintersScreen(
    printers: List<DiscoveredPrinter>,
    selectedPrinterId: String?,
    isScanning: Boolean,
    statusMessage: String?,
    onStartScan: () -> Unit,
    onAddManualPrinter: (String, PrintProtocol, (Boolean, String) -> Unit) -> Unit,
    onSelectPrinter: (String) -> Unit,
    onRemovePrinter: (String) -> Unit,
    onPrintTestPage: (DiscoveredPrinter) -> Unit,
    modifier: Modifier = Modifier
) {
    var showManualDialog by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onStartScan,
                enabled = !isScanning,
                modifier = Modifier.weight(1f)
            ) {
                if (isScanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Icon(Icons.Rounded.WifiFind, contentDescription = null)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (isScanning) "Suche..." else "WLAN durchsuchen")
            }

            OutlinedButton(onClick = { showManualDialog = true }) {
                Icon(Icons.Rounded.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(4.dp))
                Text("IP")
            }
        }

        if (isScanning) {
            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (!statusMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (printers.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Rounded.Print,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Noch kein Epson EcoTank eingerichtet",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Tippe auf \"WLAN durchsuchen\" (findet IPP Port 631 & ESC/P-R Port 9100 automatisch) oder füge deinen EcoTank per IP-Adresse hinzu.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(printers, key = { it.id }) { printer ->
                    PrinterCard(
                        printer = printer,
                        isSelected = printer.id == selectedPrinterId || (selectedPrinterId == null && printers.firstOrNull()?.id == printer.id),
                        onSelect = { onSelectPrinter(printer.id) },
                        onRemove = { onRemovePrinter(printer.id) },
                        onTestPage = { onPrintTestPage(printer) }
                    )
                }
            }
        }
    }

    if (showManualDialog) {
        ManualPrinterDialog(
            onDismiss = { showManualDialog = false },
            onConfirm = { ip, proto, cb ->
                onAddManualPrinter(ip, proto) { ok, msg ->
                    cb(ok, msg)
                    if (ok) showManualDialog = false
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrinterCard(
    printer: DiscoveredPrinter,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onRemove: () -> Unit,
    onTestPage: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isSelected) 3.dp else 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = isSelected, onClick = onSelect)
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (printer.isOnline) EcoEmerald else Color.Gray)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = printer.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "${printer.ipAddress}:${printer.port} · ${printer.effectiveProtocol().label}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Aktiv",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(onClick = onRemove) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Entfernen")
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (printer.capabilities.supportsIpp) {
                    AssistChip(onClick = {}, label = { Text("IPP / AirPrint") })
                }
                if (printer.capabilities.supportsEscprRaw) {
                    AssistChip(onClick = {}, label = { Text("ESC/P-R (9100)") })
                }
                if (printer.capabilities.supportsDuplex) {
                    AssistChip(onClick = {}, label = { Text("Auto-Duplex") })
                }
                if (printer.capabilities.supportsBorderless) {
                    AssistChip(onClick = {}, label = { Text("Randlos") })
                }
            }

            if (printer.inkLevels.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    printer.inkLevels.take(4).forEach { ink ->
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${ink.name} ${ink.percent}%",
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            LinearProgressIndicator(
                                progress = { (ink.percent / 100f).coerceIn(0f, 1f) },
                                color = Color(ink.colorHex),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp))
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onTestPage,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Testseite drucken")
            }
        }
    }
}

@Composable
private fun ManualPrinterDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, PrintProtocol, (Boolean, String) -> Unit) -> Unit
) {
    var ip by remember { mutableStateOf("") }
    var protocol by remember { mutableStateOf(PrintProtocol.AUTO) }
    var testing by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!testing) onDismiss() },
        title = { Text("Drucker per IP hinzufügen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = ip,
                    onValueChange = {
                        ip = it
                        errorMsg = null
                    },
                    label = { Text("IP-Adresse (z. B. 192.168.178.45)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "Protokoll",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )

                PrintProtocol.entries.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { protocol = option },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = protocol == option, onClick = { protocol = option })
                        Text(option.label, style = MaterialTheme.typography.bodySmall)
                    }
                }

                if (errorMsg != null) {
                    Text(
                        text = errorMsg!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !testing && ip.isNotBlank(),
                onClick = {
                    testing = true
                    errorMsg = null
                    onConfirm(ip.trim(), protocol) { ok, msg ->
                        testing = false
                        if (!ok) errorMsg = msg
                    }
                }
            ) {
                if (testing) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text("Verbinden")
            }
        },
        dismissButton = {
            TextButton(enabled = !testing, onClick = onDismiss) {
                Text("Abbrechen")
            }
        }
    )
}
