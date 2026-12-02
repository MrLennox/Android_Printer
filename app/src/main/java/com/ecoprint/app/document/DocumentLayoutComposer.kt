package com.ecoprint.app.document

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.exifinterface.media.ExifInterface
import com.ecoprint.app.data.ObsidianVaultRepository
import com.ecoprint.app.domain.model.ColorModeOption
import com.ecoprint.app.domain.model.ImageScaleMode
import com.ecoprint.app.domain.model.OrientationOption
import com.ecoprint.app.domain.model.PageRangeMode
import com.ecoprint.app.domain.model.PrintDocumentSource
import com.ecoprint.app.domain.model.PrintJobConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class ComposedDocument(
    val pdfFile: File,
    val pageCount: Int,
    val sourcePageCount: Int,
    val pageRangeError: String? = null
)

class DocumentLayoutComposer(
    private val context: Context,
    private val obsidianVaultRepository: ObsidianVaultRepository
) {
    private val obsidianRenderer = ObsidianPdfRenderer(context)

    suspend fun compose(
        source: PrintDocumentSource,
        config: PrintJobConfig,
        outputFile: File
    ): ComposedDocument = withContext(Dispatchers.IO) {
        val basePdfFile = File(context.cacheDir, "ecoprint_base_source.pdf")
        val isPhotoSource = source is PrintDocumentSource.ImagesSource

        when (source) {
            is PrintDocumentSource.PdfSource -> {
                copyUriToFile(source.uri, basePdfFile)
            }
            is PrintDocumentSource.MarkdownSource -> {
                val rawMd = obsidianVaultRepository.readTextFromUri(source.uri)
                val resolver = source.vaultRootUri?.let { obsidianVaultRepository.buildAssetLookupIndex(it) }
                obsidianRenderer.renderMarkdownToPdf(
                    rawMarkdown = rawMd,
                    documentTitle = source.displayName,
                    config = config,
                    assetResolver = resolver,
                    outputFile = basePdfFile
                )
            }
            is PrintDocumentSource.ImagesSource -> {
                renderImagesToBasePdf(source.uris, config, basePdfFile)
            }
        }

        val pfd = ParcelFileDescriptor.open(basePdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        pfd.use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                val sourceCount = renderer.pageCount
                val parseResult = PageRangeParser.parse(
                    totalPages = sourceCount,
                    mode = config.pageRangeMode,
                    customExpr = config.customPageRange,
                    reverseOrder = config.reverseOrder
                )
                val selectedPages = if (parseResult.zeroBasedPages.isNotEmpty()) {
                    parseResult.zeroBasedPages
                } else {
                    (0 until sourceCount).toList()
                }

                val firstPagePortrait = renderer.openPage(selectedPages.first()).use { p ->
                    p.height >= p.width
                }

                val landscape = when (config.orientation) {
                    OrientationOption.PORTRAIT -> false
                    OrientationOption.LANDSCAPE -> true
                    OrientationOption.AUTO -> !firstPagePortrait
                }

                val sheetW = if (landscape) {
                    config.paperSize.heightPoints.roundToInt()
                } else {
                    config.paperSize.widthPoints.roundToInt()
                }
                val sheetH = if (landscape) {
                    config.paperSize.widthPoints.roundToInt()
                } else {
                    config.paperSize.heightPoints.roundToInt()
                }

                val margins = if (isPhotoSource && config.isBorderless) {
                    com.ecoprint.app.domain.model.MarginRectPt(0f, 0f, 0f, 0f)
                } else {
                    config.effectiveMarginMm().toPoints()
                }

                val nUp = config.pagesPerSheet.coerceIn(1, 9)
                val (cols, rows) = gridForNUp(nUp, landscape)
                val cellSpacing = if (nUp > 1) 8f else 0f

                val availW = (sheetW - margins.left - margins.right - cellSpacing * (cols - 1)).coerceAtLeast(40f)
                val availH = (sheetH - margins.top - margins.bottom - cellSpacing * (rows - 1)).coerceAtLeast(40f)
                val cellW = availW / cols
                val cellH = availH / rows

                val composedDoc = PdfDocument()
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                if (config.colorMode == ColorModeOption.MONOCHROME) {
                    val grayMatrix = ColorMatrix().apply { setSaturation(0f) }
                    paint.colorFilter = ColorMatrixColorFilter(grayMatrix)
                }

                val chunks = selectedPages.chunked(nUp)
                try {
                    chunks.forEachIndexed { sheetIdx, pageIndices ->
                        val pageInfo = PdfDocument.PageInfo.Builder(sheetW, sheetH, sheetIdx + 1).create()
                        val outPage = composedDoc.startPage(pageInfo)
                        val canvas = outPage.canvas
                        canvas.drawColor(Color.WHITE)

                        pageIndices.forEachIndexed { cellIdx, srcIdx ->
                            val col = cellIdx % cols
                            val row = cellIdx / cols
                            val cellLeft = margins.left + col * (cellW + cellSpacing)
                            val cellTop = margins.top + row * (cellH + cellSpacing)

                            renderer.openPage(srcIdx).use { srcPage ->
                                // Render at ~200 DPI equivalent in memory per cell for crisp preview & print composition
                                val renderScale = 2.2f
                                val bmpW = (cellW * renderScale).roundToInt().coerceIn(64, 2400)
                                val bmpH = (bmpW.toFloat() * srcPage.height / srcPage.width.coerceAtLeast(1))
                                    .roundToInt()
                                    .coerceIn(64, 3000)

                                val pageBmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                                try {
                                    Canvas(pageBmp).drawColor(Color.WHITE)
                                    srcPage.render(pageBmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                                    val destRect = computePlacementRect(
                                        srcWidth = bmpW.toFloat(),
                                        srcHeight = bmpH.toFloat(),
                                        boxLeft = cellLeft,
                                        boxTop = cellTop,
                                        boxWidth = cellW,
                                        boxHeight = cellH,
                                        fill = isPhotoSource && config.imageScaleMode == ImageScaleMode.FILL
                                    )

                                    canvas.save()
                                    canvas.clipRect(cellLeft, cellTop, cellLeft + cellW, cellTop + cellH)
                                    canvas.drawBitmap(pageBmp, null, destRect, paint)
                                    canvas.restore()
                                } finally {
                                    pageBmp.recycle()
                                }
                            }
                        }

                        composedDoc.finishPage(outPage)
                    }

                    FileOutputStream(outputFile).use { composedDoc.writeTo(it) }
                } finally {
                    composedDoc.close()
                }

                ComposedDocument(
                    pdfFile = outputFile,
                    pageCount = chunks.size,
                    sourcePageCount = sourceCount,
                    pageRangeError = parseResult.errorMessage
                )
            }
        }
    }

    /**
     * Splits a composed PDF into odd-sheet-only or even-sheet-only PDF for Manual Duplex printing.
     */
    suspend fun splitSheetsForManualDuplex(
        composedPdf: File,
        frontOddSheets: Boolean,
        reverseForBack: Boolean,
        outputFile: File
    ): Int = withContext(Dispatchers.IO) {
        val pfd = ParcelFileDescriptor.open(composedPdf, ParcelFileDescriptor.MODE_READ_ONLY)
        pfd.use { fd ->
            PdfRenderer(fd).use { renderer ->
                val indices = (0 until renderer.pageCount).filter { idx ->
                    val oneBased = idx + 1
                    if (frontOddSheets) oneBased % 2 == 1 else oneBased % 2 == 0
                }.let { if (reverseForBack) it.reversed() else it }

                val outDoc = PdfDocument()
                try {
                    indices.forEachIndexed { outIdx, srcIdx ->
                        renderer.openPage(srcIdx).use { src ->
                            val info = PdfDocument.PageInfo.Builder(src.width, src.height, outIdx + 1).create()
                            val page = outDoc.startPage(info)
                            val bmp = Bitmap.createBitmap(src.width * 2, src.height * 2, Bitmap.Config.ARGB_8888)
                            try {
                                Canvas(bmp).drawColor(Color.WHITE)
                                src.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                page.canvas.drawBitmap(bmp, null, RectF(0f, 0f, src.width.toFloat(), src.height.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
                            } finally {
                                bmp.recycle()
                            }
                            outDoc.finishPage(page)
                        }
                    }
                    FileOutputStream(outputFile).use { outDoc.writeTo(it) }
                } finally {
                    outDoc.close()
                }
                indices.size
            }
        }
    }

    private fun renderImagesToBasePdf(uris: List<Uri>, config: PrintJobConfig, outputFile: File) {
        val doc = PdfDocument()
        try {
            var pageNo = 0
            for (uri in uris) {
                val bmp = loadExifBitmap(uri) ?: continue
                pageNo++
                try {
                    val isLandscapeImg = bmp.width > bmp.height
                    val useLandscape = when (config.orientation) {
                        OrientationOption.PORTRAIT -> false
                        OrientationOption.LANDSCAPE -> true
                        OrientationOption.AUTO -> isLandscapeImg
                    }
                    val pageW = if (useLandscape) config.paperSize.heightPoints.roundToInt() else config.paperSize.widthPoints.roundToInt()
                    val pageH = if (useLandscape) config.paperSize.widthPoints.roundToInt() else config.paperSize.heightPoints.roundToInt()

                    val page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNo).create())
                    page.canvas.drawColor(Color.WHITE)
                    val dest = computePlacementRect(
                        srcWidth = bmp.width.toFloat(),
                        srcHeight = bmp.height.toFloat(),
                        boxLeft = 0f,
                        boxTop = 0f,
                        boxWidth = pageW.toFloat(),
                        boxHeight = pageH.toFloat(),
                        fill = config.imageScaleMode == ImageScaleMode.FILL
                    )
                    page.canvas.drawBitmap(bmp, null, dest, Paint(Paint.FILTER_BITMAP_FLAG))
                    doc.finishPage(page)
                } finally {
                    bmp.recycle()
                }
            }
            if (pageNo == 0) {
                val empty = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
                empty.canvas.drawColor(Color.WHITE)
                doc.finishPage(empty)
            }
            FileOutputStream(outputFile).use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }

    private fun loadExifBitmap(uri: Uri): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while (bounds.outWidth / sample > 2600 || bounds.outHeight / sample > 2600) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val raw = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return null

            val rotation = context.contentResolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f

            if (rotation == 0f) {
                raw
            } else {
                val matrix = Matrix().apply { postRotate(rotation) }
                val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
                if (rotated != raw) raw.recycle()
                rotated
            }
        }.getOrNull()
    }

    private fun copyUriToFile(uri: Uri, dest: File) {
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { output ->
                input.copyTo(output, bufferSize = 32 * 1024)
            }
        } ?: error("Datei konnte nicht geöffnet werden.")
    }

    private fun computePlacementRect(
        srcWidth: Float,
        srcHeight: Float,
        boxLeft: Float,
        boxTop: Float,
        boxWidth: Float,
        boxHeight: Float,
        fill: Boolean
    ): RectF {
        val sx = boxWidth / srcWidth
        val sy = boxHeight / srcHeight
        val scale = if (fill) max(sx, sy) else min(sx, sy)
        val drawW = srcWidth * scale
        val drawH = srcHeight * scale
        val left = boxLeft + (boxWidth - drawW) / 2f
        val top = boxTop + (boxHeight - drawH) / 2f
        return RectF(left, top, left + drawW, top + drawH)
    }

    private fun gridForNUp(nUp: Int, landscape: Boolean): Pair<Int, Int> {
        return when (nUp) {
            1 -> 1 to 1
            2 -> if (landscape) 2 to 1 else 1 to 2
            4 -> 2 to 2
            6 -> if (landscape) 3 to 2 else 2 to 3
            9 -> 3 to 3
            else -> {
                val c = ceil(sqrt(nUp.toDouble())).toInt()
                c to ceil(nUp.toDouble() / c).toInt()
            }
        }
    }
}
