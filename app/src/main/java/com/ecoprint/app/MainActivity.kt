package com.ecoprint.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.ecoprint.app.domain.model.PrintDocumentSource
import com.ecoprint.app.ui.MainScreen
import com.ecoprint.app.ui.queryDisplayName
import com.ecoprint.app.ui.theme.EcoPrintTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var incomingSource by mutableStateOf<PrintDocumentSource?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        setContent {
            EcoPrintTheme {
                MainScreen(
                    incomingSource = incomingSource,
                    onConsumeIncomingSource = { incomingSource = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action ?: return
        val mime = intent.type?.lowercase() ?: ""

        lifecycleScope.launch {
            val linkedVaultRoot = (application as EcoPrintApplication)
                .obsidianVaultRepository
                .linkedVault
                .first()
                ?.rootUri

            when (action) {
                Intent.ACTION_SEND -> {
                    val uri = extractStreamUri(intent) ?: return@launch
                    val name = queryDisplayName(this@MainActivity, uri, "Geteilte Datei")
                    incomingSource = classifyUri(uri, mime, name, linkedVaultRoot)
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    val uris = extractMultipleStreamUris(intent)
                    if (uris.isNotEmpty()) {
                        val title = if (uris.size == 1) {
                            queryDisplayName(this@MainActivity, uris.first(), "Foto")
                        } else {
                            "${uris.size} Bilder"
                        }
                        incomingSource = PrintDocumentSource.ImagesSource(uris, title)
                    }
                }
                Intent.ACTION_VIEW -> {
                    val uri = intent.data ?: return@launch
                    val name = queryDisplayName(this@MainActivity, uri, "Dokument")
                    incomingSource = classifyUri(uri, mime, name, linkedVaultRoot)
                }
            }
        }
    }

    private fun classifyUri(
        uri: Uri,
        mime: String,
        displayName: String,
        vaultRootUri: Uri?
    ): PrintDocumentSource {
        val resolvedMime = (contentResolver.getType(uri) ?: mime).lowercase()
        val lowerName = displayName.lowercase()
        return when {
            resolvedMime == "application/pdf" || lowerName.endsWith(".pdf") ->
                PrintDocumentSource.PdfSource(uri, displayName)
            resolvedMime.startsWith("image/") ->
                PrintDocumentSource.ImagesSource(listOf(uri), displayName)
            resolvedMime.contains("markdown") ||
                resolvedMime.startsWith("text/") ||
                lowerName.endsWith(".md") ||
                lowerName.endsWith(".markdown") ||
                lowerName.endsWith(".txt") ->
                PrintDocumentSource.MarkdownSource(uri, displayName, vaultRootUri)
            else -> PrintDocumentSource.PdfSource(uri, displayName)
        }
    }

    @Suppress("DEPRECATION")
    private fun extractStreamUri(intent: Intent): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }

    @Suppress("DEPRECATION")
    private fun extractMultipleStreamUris(intent: Intent): List<Uri> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
        } else {
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
        }
    }
}
