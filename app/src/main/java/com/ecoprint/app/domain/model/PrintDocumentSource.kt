package com.ecoprint.app.domain.model

import android.net.Uri
import kotlinx.serialization.Serializable

sealed class PrintDocumentSource {
    abstract val displayName: String

    data class PdfSource(
        val uri: Uri,
        override val displayName: String
    ) : PrintDocumentSource()

    data class ImagesSource(
        val uris: List<Uri>,
        override val displayName: String
    ) : PrintDocumentSource()

    data class MarkdownSource(
        val uri: Uri,
        override val displayName: String,
        val vaultRootUri: Uri? = null
    ) : PrintDocumentSource()
}

@Serializable
enum class RecentSourceKind {
    PDF,
    IMAGES,
    MARKDOWN
}

@Serializable
data class RecentDocumentItem(
    val id: String,
    val kind: RecentSourceKind,
    val displayName: String,
    val uris: List<String>,
    val vaultRootUri: String? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

@Serializable
enum class JobStatus {
    SUCCESS,
    FAILED,
    CANCELLED
}

@Serializable
data class PrintJobRecord(
    val id: String,
    val title: String,
    val printerName: String,
    val pagesPrinted: Int,
    val timestampMs: Long = System.currentTimeMillis(),
    val status: JobStatus,
    val errorMessage: String? = null
)
