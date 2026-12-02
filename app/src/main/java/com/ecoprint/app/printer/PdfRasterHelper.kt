package com.ecoprint.app.printer

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer

/**
 * Renders a [PdfRenderer.Page] into [targetBitmap] preserving aspect ratio and
 * automatically rotating 90 degrees when page and physical sheet orientations differ
 * (e.g., landscape PDF page onto portrait physical print sheet).
 */
fun renderPdfPageFitted(pdfPage: PdfRenderer.Page, targetBitmap: Bitmap) {
    val srcW = pdfPage.width.toFloat().coerceAtLeast(1f)
    val srcH = pdfPage.height.toFloat().coerceAtLeast(1f)
    val dstW = targetBitmap.width.toFloat().coerceAtLeast(1f)
    val dstH = targetBitmap.height.toFloat().coerceAtLeast(1f)

    val srcLandscape = srcW > srcH
    val dstLandscape = dstW > dstH

    val matrix = if (srcLandscape != dstLandscape) {
        val scale = minOf(dstW / srcH, dstH / srcW)
        val rotW = srcH * scale
        val rotH = srcW * scale
        Matrix().apply {
            postScale(scale, scale)
            postRotate(90f)
            postTranslate((dstW + rotW) / 2f, (dstH - rotH) / 2f)
        }
    } else {
        val scale = minOf(dstW / srcW, dstH / srcH)
        val drawW = srcW * scale
        val drawH = srcH * scale
        Matrix().apply {
            postScale(scale, scale)
            postTranslate((dstW - drawW) / 2f, (dstH - drawH) / 2f)
        }
    }

    pdfPage.render(targetBitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
}
