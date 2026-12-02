package com.ecoprint.app.document

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import androidx.exifinterface.media.ExifInterface
import com.ecoprint.app.data.VaultAssetResolver
import com.ecoprint.app.domain.model.PrintJobConfig
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.Block
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser
import ru.noties.jlatexmath.JLatexMathDrawable
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class ObsidianPdfRenderer(private val context: Context) {

    private val parser: Parser = Parser.builder()
        .extensions(
            listOf(
                TablesExtension.create(),
                TaskListItemsExtension.create(),
                StrikethroughExtension.create()
            )
        )
        .build()

    fun renderMarkdownToPdf(
        rawMarkdown: String,
        documentTitle: String,
        config: PrintJobConfig,
        assetResolver: VaultAssetResolver?,
        outputFile: File
    ): File {
        val preprocessed = ObsidianSyntaxPreprocessor.preprocess(rawMarkdown)
        val rootNode = parser.parse(preprocessed.commonMarkSource)

        val pageWidthPt = config.paperSize.widthPoints.roundToInt().coerceAtLeast(200)
        val pageHeightPt = config.paperSize.heightPoints.roundToInt().coerceAtLeast(200)

        // Ensure comfortable typography margins even if printer preset is borderless,
        // while respecting custom/narrow/wide presets.
        val margins = config.effectiveMarginMm().toPoints()
        val marginLeft = margins.left.coerceAtLeast(18f)
        val marginRight = margins.right.coerceAtLeast(18f)
        val marginTop = margins.top.coerceAtLeast(20f)
        val marginBottom = margins.bottom.coerceAtLeast(24f)

        val contentWidth = (pageWidthPt - marginLeft - marginRight).coerceAtLeast(120f)
        val baseFontPt = config.markdownFontScale.basePt

        val session = PdfRenderSession(
            pageWidthPt = pageWidthPt,
            pageHeightPt = pageHeightPt,
            marginLeft = marginLeft,
            marginTop = marginTop,
            marginBottom = marginBottom,
            contentWidth = contentWidth,
            baseFontPt = baseFontPt,
            preprocessed = preprocessed,
            assetResolver = assetResolver
        )

        try {
            session.startFirstPage()

            if (config.showMarkdownHeaderTitle && documentTitle.isNotBlank()) {
                val cleanTitle = documentTitle.removeSuffix(".md").removeSuffix(".markdown")
                session.drawDocumentTitle(cleanTitle)
            }

            if (config.showYamlFrontmatter && preprocessed.frontmatter.isNotEmpty()) {
                session.drawFrontmatterTable(preprocessed.frontmatter)
            }

            var child = rootNode.firstChild
            while (child != null) {
                session.renderBlock(child, indentPt = 0f, widthPt = contentWidth)
                child = child.next
            }

            session.finishCurrentPage()
            FileOutputStream(outputFile).use { session.pdfDocument.writeTo(it) }
            return outputFile
        } finally {
            session.pdfDocument.close()
        }
    }

    private inner class PdfRenderSession(
        val pageWidthPt: Int,
        val pageHeightPt: Int,
        val marginLeft: Float,
        val marginTop: Float,
        val marginBottom: Float,
        val contentWidth: Float,
        val baseFontPt: Float,
        val preprocessed: PreprocessedObsidianMarkdown,
        val assetResolver: VaultAssetResolver?
    ) {
        val pdfDocument = PdfDocument()
        private var currentPage: PdfDocument.Page? = null
        private var canvas: Canvas? = null
        private var pageNumber = 0
        private var currentY = marginTop

        private val maxContentY = pageHeightPt - marginBottom

        private val baseTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(24, 24, 27)
            textSize = baseFontPt
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        private val codeTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 41, 59)
            textSize = (baseFontPt * 0.86f).coerceAtLeast(8f)
            typeface = Typeface.MONOSPACE
        }

        private val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(120, 128, 140)
            textSize = 8.5f
            textAlign = Paint.Align.RIGHT
        }

        fun startFirstPage() {
            startNewPage()
        }

        private fun startNewPage() {
            finishCurrentPage()
            pageNumber++
            val info = PdfDocument.PageInfo.Builder(pageWidthPt, pageHeightPt, pageNumber).create()
            currentPage = pdfDocument.startPage(info)
            canvas = currentPage!!.canvas.apply {
                drawColor(Color.WHITE)
            }
            currentY = marginTop
        }

        fun finishCurrentPage() {
            val page = currentPage ?: return
            val c = canvas ?: return
            c.drawText("Seite $pageNumber", pageWidthPt - marginLeft, pageHeightPt - 10f, footerPaint)
            pdfDocument.finishPage(page)
            currentPage = null
            canvas = null
        }

        private fun ensureSpace(heightNeeded: Float) {
            if (currentY + heightNeeded > maxContentY && currentY > marginTop + 2f) {
                startNewPage()
            }
        }

        fun drawDocumentTitle(title: String) {
            val paint = TextPaint(baseTextPaint).apply {
                textSize = baseFontPt * 1.75f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                color = Color.rgb(15, 23, 42)
            }
            val layout = buildStaticLayout(title, paint, contentWidth.roundToInt())
            ensureSpace(layout.height + 14f)
            canvas?.save()
            canvas?.translate(marginLeft, currentY)
            layout.draw(canvas)
            canvas?.restore()
            currentY += layout.height + 6f

            val dividerPaint = Paint().apply {
                color = Color.rgb(203, 213, 225)
                strokeWidth = 1f
            }
            canvas?.drawLine(marginLeft, currentY, marginLeft + contentWidth, currentY, dividerPaint)
            currentY += 12f
        }

        fun drawFrontmatterTable(entries: List<Pair<String, String>>) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(248, 250, 252)
            }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(226, 232, 240)
                style = Paint.Style.STROKE
                strokeWidth = 0.8f
            }
            val keyPaint = TextPaint(baseTextPaint).apply {
                textSize = baseFontPt * 0.85f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                color = Color.rgb(71, 85, 105)
            }
            val valPaint = TextPaint(baseTextPaint).apply {
                textSize = baseFontPt * 0.85f
                color = Color.rgb(30, 41, 59)
            }

            val keyWidth = (contentWidth * 0.30f).roundToInt()
            val valWidth = (contentWidth * 0.66f).roundToInt()
            val rows = entries.map { (k, v) ->
                val kl = buildStaticLayout(k, keyPaint, keyWidth)
                val vl = buildStaticLayout(v, valPaint, valWidth)
                Triple(kl, vl, max(kl.height, vl.height) + 8f)
            }
            val totalHeight = rows.sumOf { it.third.toDouble() }.toFloat() + 10f
            ensureSpace(totalHeight)

            val rect = RectF(marginLeft, currentY, marginLeft + contentWidth, currentY + totalHeight)
            canvas?.drawRoundRect(rect, 4f, 4f, bgPaint)
            canvas?.drawRoundRect(rect, 4f, 4f, borderPaint)

            var y = currentY + 6f
            for ((kl, vl, rowH) in rows) {
                canvas?.save()
                canvas?.translate(marginLeft + 8f, y)
                kl.draw(canvas)
                canvas?.restore()

                canvas?.save()
                canvas?.translate(marginLeft + keyWidth + 14f, y)
                vl.draw(canvas)
                canvas?.restore()
                y += rowH
            }
            currentY += totalHeight + 12f
        }

        fun renderBlock(node: Node, indentPt: Float, widthPt: Float) {
            when (node) {
                is Heading -> renderHeading(node, indentPt, widthPt)
                is Paragraph -> renderParagraph(node, indentPt, widthPt)
                is BulletList -> renderBulletList(node, indentPt, widthPt)
                is OrderedList -> renderOrderedList(node, indentPt, widthPt)
                is FencedCodeBlock -> renderCodeBlock(node.literal, node.info, indentPt, widthPt)
                is IndentedCodeBlock -> renderCodeBlock(node.literal, null, indentPt, widthPt)
                is BlockQuote -> renderBlockQuoteOrCallout(node, indentPt, widthPt)
                is TableBlock -> renderTable(node, indentPt, widthPt)
                is ThematicBreak -> renderThematicBreak(indentPt, widthPt)
                else -> {
                    var child = node.firstChild
                    while (child != null) {
                        if (child is Block) renderBlock(child, indentPt, widthPt)
                        child = child.next
                    }
                }
            }
        }

        private fun renderHeading(heading: Heading, indentPt: Float, widthPt: Float) {
            val scale = when (heading.level) {
                1 -> 1.55f
                2 -> 1.32f
                3 -> 1.16f
                4 -> 1.06f
                else -> 0.98f
            }
            val paint = TextPaint(baseTextPaint).apply {
                textSize = baseFontPt * scale
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                color = if (heading.level <= 2) Color.rgb(15, 23, 42) else Color.rgb(30, 41, 59)
            }
            val span = buildInlineSpannable(heading, paint)
            val layout = buildStaticLayout(span, paint, widthPt.roundToInt().coerceAtLeast(40))
            // Keep-with-next protection: leave room for heading + ~2 lines of following block
            ensureSpace(layout.height + baseFontPt * 3.5f)
            currentY += if (heading.level <= 2) 6f else 4f
            drawStaticLayoutPaginated(layout, marginLeft + indentPt)
            if (heading.level <= 2) {
                val linePaint = Paint().apply {
                    color = Color.rgb(226, 232, 240)
                    strokeWidth = 0.8f
                }
                canvas?.drawLine(
                    marginLeft + indentPt,
                    currentY + 2f,
                    marginLeft + indentPt + widthPt,
                    currentY + 2f,
                    linePaint
                )
                currentY += 6f
            }
            currentY += 4f
        }

        private fun renderParagraph(paragraph: Paragraph, indentPt: Float, widthPt: Float) {
            val soleChild = paragraph.firstChild
            if (soleChild != null && soleChild.next == null) {
                if (soleChild is Text) {
                    val trimmed = soleChild.literal.trim()
                    val displayLatex = preprocessed.displayMathBlocks[trimmed]
                    if (displayLatex != null) {
                        renderDisplayMathBlock(displayLatex, indentPt, widthPt)
                        return
                    }
                } else if (soleChild is Image) {
                    renderImageNode(soleChild, indentPt, widthPt)
                    return
                }
            }

            val span = buildInlineSpannable(paragraph, baseTextPaint)
            if (span.isBlank()) return
            val layout = buildStaticLayout(span, baseTextPaint, widthPt.roundToInt().coerceAtLeast(40))
            drawStaticLayoutPaginated(layout, marginLeft + indentPt)
            currentY += baseFontPt * 0.55f
        }

        private fun renderDisplayMathBlock(latex: String, indentPt: Float, widthPt: Float) {
            val drawable = buildLatexDrawable(latex, textSizePx = baseFontPt * 1.45f, centered = true)
            if (drawable == null) {
                renderCodeBlock("$$ $latex $$", "latex", indentPt, widthPt)
                return
            }

            val intrinsicW = drawable.intrinsicWidth.toFloat().coerceAtLeast(1f)
            val intrinsicH = drawable.intrinsicHeight.toFloat().coerceAtLeast(1f)
            val maxW = widthPt - 16f
            val scale = if (intrinsicW > maxW) maxW / intrinsicW else 1f
            val drawW = (intrinsicW * scale).roundToInt()
            val drawH = (intrinsicH * scale).roundToInt()

            ensureSpace(drawH + 14f)
            val left = (marginLeft + indentPt + (widthPt - drawW) / 2f).roundToInt()
            val top = (currentY + 4f).roundToInt()
            drawable.setBounds(left, top, left + drawW, top + drawH)
            canvas?.let { drawable.draw(it) }
            currentY += drawH + 12f
        }

        private fun renderImageNode(image: Image, indentPt: Float, widthPt: Float) {
            val bmp = loadEmbeddedImage(image.destination) ?: run {
                val fallback = TextPaint(codeTextPaint).apply { color = Color.rgb(100, 116, 139) }
                val layout = buildStaticLayout("[Bild nicht gefunden: ${image.destination}]", fallback, widthPt.roundToInt())
                drawStaticLayoutPaginated(layout, marginLeft + indentPt)
                currentY += 6f
                return
            }

            try {
                val widthHint = image.title?.toIntOrNull()
                    ?: image.firstChild?.let { (it as? Text)?.literal }?.substringAfter('|', "")?.substringBefore('x')?.toIntOrNull()

                val targetMaxW = if (widthHint != null && widthHint > 20) {
                    min(widthPt, widthHint * 0.75f)
                } else {
                    widthPt
                }

                val aspect = bmp.height.toFloat() / bmp.width.toFloat().coerceAtLeast(1f)
                var drawW = min(targetMaxW, bmp.width.toFloat())
                if (drawW < 60f) drawW = min(widthPt, bmp.width.toFloat())
                var drawH = drawW * aspect

                val maxPageUsableH = (maxContentY - marginTop) * 0.88f
                if (drawH > maxPageUsableH) {
                    drawH = maxPageUsableH
                    drawW = drawH / aspect
                }

                ensureSpace(drawH + 10f)
                val left = marginLeft + indentPt + ((widthPt - drawW) / 2f).coerceAtLeast(0f)
                val destRect = RectF(left, currentY, left + drawW, currentY + drawH)
                canvas?.drawBitmap(bmp, null, destRect, Paint(Paint.FILTER_BITMAP_FLAG))
                currentY += drawH + 10f
            } finally {
                bmp.recycle()
            }
        }

        private fun renderBulletList(list: BulletList, indentPt: Float, widthPt: Float) {
            val stepIndent = 16f
            var item = list.firstChild
            while (item != null) {
                if (item is ListItem) {
                    renderListItem(item, bulletText = null, indentPt + stepIndent, (widthPt - stepIndent).coerceAtLeast(60f))
                }
                item = item.next
            }
            currentY += 3f
        }

        private fun renderOrderedList(list: OrderedList, indentPt: Float, widthPt: Float) {
            val stepIndent = 18f
            var number = list.markerStartNumber ?: 1
            var item = list.firstChild
            while (item != null) {
                if (item is ListItem) {
                    renderListItem(item, bulletText = "${number++}.", indentPt + stepIndent, (widthPt - stepIndent).coerceAtLeast(60f))
                }
                item = item.next
            }
            currentY += 3f
        }

        private fun renderListItem(
            item: ListItem,
            bulletText: String?,
            indentPt: Float,
            widthPt: Float
        ) {
            val taskMarker = item.firstChild as? TaskListItemMarker
            ensureSpace(baseFontPt * 1.6f)

            val markerX = marginLeft + indentPt - 12f
            val markerY = currentY + baseFontPt * 0.72f

            if (taskMarker != null) {
                drawCheckbox(markerX, currentY + baseFontPt * 0.18f, baseFontPt * 0.82f, taskMarker.isChecked)
            } else if (bulletText != null) {
                val numPaint = Paint(baseTextPaint).apply {
                    textAlign = Paint.Align.RIGHT
                }
                canvas?.drawText(bulletText, marginLeft + indentPt - 4f, currentY + baseFontPt * 0.95f, numPaint)
            } else {
                val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(51, 65, 85)
                }
                canvas?.drawCircle(markerX + 3f, markerY - 1.5f, 2.2f, dotPaint)
            }

            var child = item.firstChild
            while (child != null) {
                if (child !is TaskListItemMarker) {
                    renderBlock(child, indentPt, widthPt)
                }
                child = child.next
            }
        }

        private fun drawCheckbox(x: Float, y: Float, size: Float, checked: Boolean) {
            val boxRect = RectF(x, y, x + size, y + size)
            if (checked) {
                val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(11, 94, 215) }
                canvas?.drawRoundRect(boxRect, 2f, 2f, fill)
                val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    strokeWidth = 1.4f
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                canvas?.drawLine(x + size * 0.22f, y + size * 0.52f, x + size * 0.44f, y + size * 0.75f, checkPaint)
                canvas?.drawLine(x + size * 0.44f, y + size * 0.75f, x + size * 0.80f, y + size * 0.26f, checkPaint)
            } else {
                val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(100, 116, 139)
                    style = Paint.Style.STROKE
                    strokeWidth = 1.1f
                }
                canvas?.drawRoundRect(boxRect, 2f, 2f, stroke)
            }
        }

        private fun renderCodeBlock(literal: String, info: String?, indentPt: Float, widthPt: Float) {
            val cleaned = literal.trimEnd('\n')
            val pad = 8f
            val innerWidth = (widthPt - pad * 2f).roundToInt().coerceAtLeast(40)
            val layout = buildStaticLayout(cleaned, codeTextPaint, innerWidth)

            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(241, 245, 249) }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(148, 163, 184) }

            if (currentY + layout.height + pad * 2f <= maxContentY) {
                val rect = RectF(
                    marginLeft + indentPt,
                    currentY,
                    marginLeft + indentPt + widthPt,
                    currentY + layout.height + pad * 2f
                )
                canvas?.drawRoundRect(rect, 4f, 4f, bgPaint)
                canvas?.drawRect(rect.left, rect.top, rect.left + 3f, rect.bottom, borderPaint)
                canvas?.save()
                canvas?.translate(rect.left + pad, currentY + pad)
                layout.draw(canvas)
                canvas?.restore()
                currentY = rect.bottom + 8f
            } else {
                // Paginated line-by-line fallback for long code blocks
                var lineIdx = 0
                while (lineIdx < layout.lineCount) {
                    val startLine = lineIdx
                    var sliceHeight = 0f
                    while (lineIdx < layout.lineCount) {
                        val lh = (layout.getLineBottom(lineIdx) - layout.getLineTop(lineIdx)).toFloat()
                        if (currentY + pad * 2f + sliceHeight + lh > maxContentY && lineIdx > startLine) {
                            break
                        }
                        sliceHeight += lh
                        lineIdx++
                    }
                    val rect = RectF(
                        marginLeft + indentPt,
                        currentY,
                        marginLeft + indentPt + widthPt,
                        currentY + sliceHeight + pad * 2f
                    )
                    canvas?.drawRoundRect(rect, 4f, 4f, bgPaint)
                    canvas?.drawRect(rect.left, rect.top, rect.left + 3f, rect.bottom, borderPaint)

                    val c = canvas
                    if (c != null) {
                        c.save()
                        val topClip = layout.getLineTop(startLine).toFloat()
                        c.clipRect(rect.left + pad, rect.top + pad, rect.right - pad, rect.bottom - pad)
                        c.translate(rect.left + pad, rect.top + pad - topClip)
                        layout.draw(c)
                        c.restore()
                    }
                    currentY = rect.bottom + 4f
                    if (lineIdx < layout.lineCount) {
                        startNewPage()
                    }
                }
                currentY += 4f
            }
        }

        private fun renderBlockQuoteOrCallout(quote: BlockQuote, indentPt: Float, widthPt: Float) {
            val firstPara = quote.firstChild as? Paragraph
            val firstTextNode = firstPara?.firstChild as? Text
            val calloutParsed = firstTextNode?.literal?.let { ObsidianSyntaxPreprocessor.parseCalloutHeader(it) }

            val accentColor = calloutParsed?.first?.accentColorHex?.toInt() ?: Color.rgb(100, 116, 139)
            val bgColor = calloutParsed?.first?.backgroundColorHex?.toInt() ?: Color.rgb(248, 250, 252)

            val pad = 10f
            val innerWidth = (widthPt - pad * 2f - 4f).coerceAtLeast(60f)

            if (calloutParsed != null) {
                val (callout, remainder) = calloutParsed
                ensureSpace(baseFontPt * 3.2f)
                val startPage = pageNumber
                val startY = currentY

                val headerPaint = TextPaint(baseTextPaint).apply {
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    color = accentColor
                }
                val headerLayout = buildStaticLayout(
                    "${callout.iconGlyph}  ${callout.title}",
                    headerPaint,
                    innerWidth.roundToInt()
                )
                val headerBoxH = headerLayout.height + 10f
                val bgRect = RectF(marginLeft + indentPt, currentY, marginLeft + indentPt + widthPt, currentY + headerBoxH)
                canvas?.drawRect(bgRect, Paint().apply { color = bgColor })
                canvas?.drawRect(bgRect.left, bgRect.top, bgRect.left + 3.5f, bgRect.bottom, Paint().apply { color = accentColor })
                canvas?.save()
                canvas?.translate(marginLeft + indentPt + pad + 2f, currentY + 5f)
                headerLayout.draw(canvas)
                canvas?.restore()
                currentY += headerBoxH + 4f

                if (remainder.isNotBlank()) {
                    firstTextNode.literal = remainder
                } else {
                    firstTextNode.unlink()
                    val nextNode = firstPara.firstChild
                    if (nextNode is SoftLineBreak || nextNode is HardLineBreak) {
                        nextNode.unlink()
                    }
                }
            }

            var child = quote.firstChild
            while (child != null) {
                val beforeY = currentY
                val beforePage = pageNumber
                if (child is Block) {
                    renderBlock(child, indentPt + pad + 2f, innerWidth)
                }
                // Draw subtle left border next to child slice on current page if single-page
                if (pageNumber == beforePage && currentY > beforeY) {
                    canvas?.drawRect(
                        marginLeft + indentPt,
                        beforeY,
                        marginLeft + indentPt + 3.5f,
                        currentY - 2f,
                        Paint().apply { color = accentColor }
                    )
                }
                child = child.next
            }
            currentY += 6f
        }

        private fun renderTable(table: TableBlock, indentPt: Float, widthPt: Float) {
            val headerRows = mutableListOf<List<TableCell>>()
            val bodyRows = mutableListOf<List<TableCell>>()

            var section = table.firstChild
            while (section != null) {
                var row = section.firstChild
                while (row != null) {
                    if (row is TableRow) {
                        val cells = mutableListOf<TableCell>()
                        var cell = row.firstChild
                        while (cell != null) {
                            if (cell is TableCell) cells.add(cell)
                            cell = cell.next
                        }
                        if (section is TableHead) headerRows.add(cells) else bodyRows.add(cells)
                    }
                    row = row.next
                }
                section = section.next
            }

            val colCount = max(
                headerRows.maxOfOrNull { it.size } ?: 0,
                bodyRows.maxOfOrNull { it.size } ?: 0
            ).coerceAtLeast(1)
            val colWidth = widthPt / colCount.toFloat()
            val cellPad = 5f
            val cellTextWidth = (colWidth - cellPad * 2f).roundToInt().coerceAtLeast(24)

            val headerPaint = TextPaint(baseTextPaint).apply {
                textSize = baseFontPt * 0.92f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val cellPaint = TextPaint(baseTextPaint).apply {
                textSize = baseFontPt * 0.92f
            }
            val gridPaint = Paint().apply {
                color = Color.rgb(203, 213, 225)
                style = Paint.Style.STROKE
                strokeWidth = 0.7f
            }
            val headerBgPaint = Paint().apply { color = Color.rgb(241, 245, 249) }

            fun drawRow(cells: List<TableCell>, isHeader: Boolean) {
                val paint = if (isHeader) headerPaint else cellPaint
                val layouts = (0 until colCount).map { idx ->
                    val cell = cells.getOrNull(idx)
                    val span = if (cell != null) buildInlineSpannable(cell, paint) else ""
                    buildStaticLayout(span, paint, cellTextWidth)
                }
                val rowHeight = (layouts.maxOfOrNull { it.height } ?: baseFontPt.roundToInt()) + cellPad * 2f
                if (currentY + rowHeight > maxContentY) {
                    startNewPage()
                    if (!isHeader && headerRows.isNotEmpty()) {
                        headerRows.forEach { drawRow(it, isHeader = true) }
                    }
                }
                for (col in 0 until colCount) {
                    val left = marginLeft + indentPt + col * colWidth
                    val rect = RectF(left, currentY, left + colWidth, currentY + rowHeight)
                    if (isHeader) canvas?.drawRect(rect, headerBgPaint)
                    canvas?.drawRect(rect, gridPaint)
                    canvas?.save()
                    canvas?.translate(left + cellPad, currentY + cellPad)
                    layouts[col].draw(canvas)
                    canvas?.restore()
                }
                currentY += rowHeight
            }

            headerRows.forEach { drawRow(it, isHeader = true) }
            bodyRows.forEach { drawRow(it, isHeader = false) }
            currentY += 8f
        }

        private fun renderThematicBreak(indentPt: Float, widthPt: Float) {
            ensureSpace(14f)
            val y = currentY + 6f
            canvas?.drawLine(
                marginLeft + indentPt,
                y,
                marginLeft + indentPt + widthPt,
                y,
                Paint().apply {
                    color = Color.rgb(203, 213, 225)
                    strokeWidth = 1f
                }
            )
            currentY += 14f
        }

        private fun drawStaticLayoutPaginated(layout: StaticLayout, x: Float) {
            if (currentY + layout.height <= maxContentY) {
                canvas?.save()
                canvas?.translate(x, currentY)
                layout.draw(canvas)
                canvas?.restore()
                currentY += layout.height
                return
            }

            var lineIdx = 0
            while (lineIdx < layout.lineCount) {
                val startLine = lineIdx
                var sliceHeight = 0f
                while (lineIdx < layout.lineCount) {
                    val lh = (layout.getLineBottom(lineIdx) - layout.getLineTop(lineIdx)).toFloat()
                    if (currentY + sliceHeight + lh > maxContentY && lineIdx > startLine) {
                        break
                    }
                    sliceHeight += lh
                    lineIdx++
                }
                val c = canvas
                if (c != null) {
                    c.save()
                    val topClip = layout.getLineTop(startLine).toFloat()
                    c.clipRect(x - 2f, currentY, x + layout.width + 2f, currentY + sliceHeight)
                    c.translate(x, currentY - topClip)
                    layout.draw(c)
                    c.restore()
                }
                currentY += sliceHeight
                if (lineIdx < layout.lineCount) {
                    startNewPage()
                }
            }
        }

        private fun buildInlineSpannable(parent: Node, paint: TextPaint): SpannableStringBuilder {
            val sb = SpannableStringBuilder()

            fun appendNode(node: Node) {
                when (node) {
                    is Text -> {
                        appendTextWithTokens(sb, node.literal, paint)
                    }
                    is Code -> {
                        val start = sb.length
                        sb.append(" ${node.literal} ")
                        val end = sb.length
                        sb.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(RelativeSizeSpan(0.88f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(BackgroundColorSpan(Color.rgb(241, 245, 249)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    is StrongEmphasis -> {
                        val start = sb.length
                        var c = node.firstChild
                        while (c != null) {
                            appendNode(c)
                            c = c.next
                        }
                        sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    is Emphasis -> {
                        val start = sb.length
                        var c = node.firstChild
                        while (c != null) {
                            appendNode(c)
                            c = c.next
                        }
                        sb.setSpan(StyleSpan(Typeface.ITALIC), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    is Strikethrough -> {
                        val start = sb.length
                        var c = node.firstChild
                        while (c != null) {
                            appendNode(c)
                            c = c.next
                        }
                        sb.setSpan(StrikethroughSpan(), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    is Link -> {
                        val start = sb.length
                        var c = node.firstChild
                        while (c != null) {
                            appendNode(c)
                            c = c.next
                        }
                        sb.setSpan(
                            ForegroundColorSpan(Color.rgb(11, 94, 215)),
                            start,
                            sb.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                    is SoftLineBreak -> sb.append(" ")
                    is HardLineBreak -> sb.append("\n")
                    else -> {
                        var c = node.firstChild
                        while (c != null) {
                            appendNode(c)
                            c = c.next
                        }
                    }
                }
            }

            var child = parent.firstChild
            while (child != null) {
                appendNode(child)
                child = child.next
            }
            return sb
        }

        private fun appendTextWithTokens(sb: SpannableStringBuilder, raw: String, paint: TextPaint) {
            var i = 0
            while (i < raw.length) {
                val ch = raw[i]
                if (ch == '\u001E') {
                    val endIdx = raw.indexOf('\u001F', i + 1)
                    if (endIdx > i) {
                        val start = sb.length
                        sb.append(raw.substring(i + 1, endIdx))
                        sb.setSpan(
                            BackgroundColorSpan(Color.rgb(254, 240, 138)),
                            start,
                            sb.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                        i = endIdx + 1
                        continue
                    }
                }

                if (raw.startsWith("ECO_LATEX_INLINE_", i)) {
                    val tokenEnd = raw.indexOf("_TOKEN", i)
                    if (tokenEnd > i) {
                        val token = raw.substring(i, tokenEnd + 6)
                        val latex = preprocessed.inlineMathExpressions[token]
                        if (latex != null) {
                            val drawable = buildLatexDrawable(latex, paint.textSize * 1.05f, centered = false)
                            if (drawable != null) {
                                drawable.setBounds(0, 0, drawable.intrinsicWidth, drawable.intrinsicHeight)
                                val start = sb.length
                                sb.append("\uFFFC")
                                sb.setSpan(
                                    ImageSpan(drawable, ImageSpan.ALIGN_BASELINE),
                                    start,
                                    sb.length,
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                                )
                            } else {
                                sb.append("$$latex$")
                            }
                            i = tokenEnd + 6
                            continue
                        }
                    }
                }

                sb.append(ch)
                i++
            }
        }

        private fun buildLatexDrawable(latex: String, textSizePx: Float, centered: Boolean): Drawable? {
            return runCatching {
                JLatexMathDrawable.builder(latex)
                    .textSize(textSizePx)
                    .color(Color.rgb(24, 24, 27))
                    .align(if (centered) JLatexMathDrawable.ALIGN_CENTER else JLatexMathDrawable.ALIGN_LEFT)
                    .build()
            }.getOrNull()
        }

        private fun loadEmbeddedImage(destination: String): Bitmap? {
            val resolvedUri: Uri? = if (destination.startsWith("obsidian-vault://")) {
                val encoded = destination.removePrefix("obsidian-vault://")
                val decoded = runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded)
                assetResolver?.resolveImageUri(decoded)
            } else {
                assetResolver?.resolveImageUri(destination)
                    ?: runCatching { Uri.parse(destination) }.getOrNull()?.takeIf { it.scheme == "content" || it.scheme == "file" }
            }

            if (resolvedUri == null) return null

            return runCatching {
                val optsBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(resolvedUri)?.use {
                    BitmapFactory.decodeStream(it, null, optsBounds)
                }
                if (optsBounds.outWidth <= 0 || optsBounds.outHeight <= 0) return null

                var sample = 1
                while (optsBounds.outWidth / sample > 2000 || optsBounds.outHeight / sample > 2000) {
                    sample *= 2
                }
                val optsDecode = BitmapFactory.Options().apply { inSampleSize = sample }
                val rawBmp = context.contentResolver.openInputStream(resolvedUri)?.use {
                    BitmapFactory.decodeStream(it, null, optsDecode)
                } ?: return null

                val rotation = context.contentResolver.openInputStream(resolvedUri)?.use {
                    val exif = ExifInterface(it)
                    when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f

                if (rotation == 0f) {
                    rawBmp
                } else {
                    val matrix = Matrix().apply { postRotate(rotation) }
                    val rotated = Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.width, rawBmp.height, matrix, true)
                    if (rotated != rawBmp) rawBmp.recycle()
                    rotated
                }
            }.getOrNull()
        }

        private fun buildStaticLayout(text: CharSequence, paint: TextPaint, widthPx: Int): StaticLayout {
            return StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.22f)
                .setIncludePad(false)
                .build()
        }
    }
}
