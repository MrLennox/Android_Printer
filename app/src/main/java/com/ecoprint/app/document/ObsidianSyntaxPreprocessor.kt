package com.ecoprint.app.document

import java.net.URLEncoder

data class PreprocessedObsidianMarkdown(
    val frontmatter: List<Pair<String, String>>,
    val commonMarkSource: String,
    val displayMathBlocks: Map<String, String>,
    val inlineMathExpressions: Map<String, String>
)

data class ObsidianCallout(
    val type: String,
    val title: String,
    val accentColorHex: Long,
    val backgroundColorHex: Long,
    val iconGlyph: String
)

object ObsidianSyntaxPreprocessor {

    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

    private val FENCE_OPEN_REGEX = Regex("""^(\s*)(`{3,}|~{3,})(.*)$""")
    private val INLINE_CODE_REGEX = Regex("""(`+)([^`]*?)\1""")
    private val DISPLAY_MATH_REGEX = Regex("""\$\$(.+?)\$\$""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val INLINE_MATH_REGEX = Regex("""(?<!\\)\$(?!\s)([^$\n]+?)(?<!\s)(?<!\\)\$""")
    private val IMAGE_EMBED_REGEX = Regex("""!\[\[([^\]|#]+)(?:#[^\]|]*)?(?:\|([^\]]+))?\]\]""")
    private val NOTE_EMBED_REGEX = Regex("""!\[\[([^\]|]+)(?:\|([^\]]+))?\]\]""")
    private val WIKILINK_REGEX = Regex("""\[\[([^\]|]+)(?:\|([^\]]+))?\]\]""")
    private val HIGHLIGHT_REGEX = Regex("""==([^=\n]+?)==""")
    private val CALLOUT_HEADER_REGEX = Regex("""^\[!([A-Za-z0-9_-]+)\]([+-])?\s*(.*)$""")

    fun preprocess(rawMarkdown: String): PreprocessedObsidianMarkdown {
        val normalized = rawMarkdown.replace("\r\n", "\n").replace("\r", "\n")
        val (frontmatter, bodyWithoutFm) = extractYamlFrontmatter(normalized)

        val protectedBlocks = HashMap<String, String>()
        var blockCounter = 0

        // 1. Protect fenced code blocks line-by-line so Obsidian/LaTeX regexes never touch code.
        val fencedMasked = maskFencedCodeBlocks(bodyWithoutFm) { fencedBlock ->
            val token = "%%CODE_FENCE_${blockCounter++}%%"
            protectedBlocks[token] = fencedBlock
            token
        }

        // 2. Protect inline code spans.
        val inlineProtected = HashMap<String, String>()
        var inlineCodeCounter = 0
        val codeMasked = INLINE_CODE_REGEX.replace(fencedMasked) { match ->
            val token = "%%INLINE_CODE_${inlineCodeCounter++}%%"
            inlineProtected[token] = match.value
            token
        }

        // 3. Extract display math blocks ($$...$$).
        val displayMathBlocks = LinkedHashMap<String, String>()
        var displayMathCounter = 0
        var processed = DISPLAY_MATH_REGEX.replace(codeMasked) { match ->
            val latex = match.groupValues[1].trim()
            val token = "ECO_LATEX_BLOCK_${displayMathCounter++}_TOKEN"
            displayMathBlocks[token] = latex
            "\n\n$token\n\n"
        }

        // 4. Extract inline math ($...$), respecting Pandoc/Obsidian spacing rules & escaped \$.
        val inlineMathExpressions = LinkedHashMap<String, String>()
        var inlineMathCounter = 0
        processed = INLINE_MATH_REGEX.replace(processed) { match ->
            val latex = match.groupValues[1].trim()
            if (latex.isEmpty()) {
                match.value
            } else {
                val token = "ECO_LATEX_INLINE_${inlineMathCounter++}_TOKEN"
                inlineMathExpressions[token] = latex
                token
            }
        }

        // 5. Convert Obsidian image embeds ![[path/image.png|400]] -> Markdown image syntax.
        processed = IMAGE_EMBED_REGEX.replace(processed) { match ->
            val target = match.groupValues[1].trim()
            val ext = target.substringAfterLast('.', "").lowercase()
            if (ext in IMAGE_EXTENSIONS) {
                val hint = match.groupValues[2].trim()
                val alt = if (hint.isNotEmpty()) "obs-img|$hint" else "obs-img"
                val encoded = URLEncoder.encode(target, "UTF-8").replace("+", "%20")
                "![$alt](obsidian-vault://$encoded)"
            } else {
                match.value
            }
        }

        // 6. Convert remaining note transclusions ![[Other Note|Alias]] into clean callout-style text.
        processed = NOTE_EMBED_REGEX.replace(processed) { match ->
            val target = match.groupValues[1].trim()
            val alias = match.groupValues[2].trim()
            val label = if (alias.isNotEmpty()) alias else target
            "\n> [!NOTE] Eingebettete Notiz: $label\n"
        }

        // 7. Convert WikiLinks [[Page#Section|Alias]] or [[Page]].
        processed = WIKILINK_REGEX.replace(processed) { match ->
            val target = match.groupValues[1].trim()
            val alias = match.groupValues[2].trim()
            val display = when {
                alias.isNotEmpty() -> alias
                '#' in target -> {
                    val page = target.substringBefore('#').trim()
                    val heading = target.substringAfter('#').trim()
                    if (page.isEmpty()) heading else "$page › $heading"
                }
                else -> target
            }
            "[$display](obsidian-link://internal)"
        }

        // 8. Convert ==highlight== to recognizable inline markers for our PDF span renderer.
        processed = HIGHLIGHT_REGEX.replace(processed) { match ->
            "\u001E${match.groupValues[1]}\u001F"
        }

        // 9. Restore inline code spans and fenced code blocks.
        for ((token, code) in inlineProtected) {
            processed = processed.replace(token, code)
        }
        for ((token, block) in protectedBlocks) {
            processed = processed.replace(token, block)
        }

        return PreprocessedObsidianMarkdown(
            frontmatter = frontmatter,
            commonMarkSource = processed,
            displayMathBlocks = displayMathBlocks,
            inlineMathExpressions = inlineMathExpressions
        )
    }

    fun parseCalloutHeader(firstLine: String): Pair<ObsidianCallout, String>? {
        val trimmed = firstLine.trimStart()
        val headerLine = trimmed.substringBefore('\n')
        val remainder = if ('\n' in trimmed) trimmed.substringAfter('\n').trimStart() else ""
        val match = CALLOUT_HEADER_REGEX.find(headerLine) ?: return null
        val type = match.groupValues[1].lowercase()
        val rawTitle = match.groupValues[3].trim()
        val defaultTitle = type.replaceFirstChar { it.uppercase() }
        val title = if (rawTitle.isNotEmpty()) rawTitle else defaultTitle

        val spec = when (type) {
            "note", "info" -> Triple(0xFF2563EB, 0xFFEFF6FF, "ℹ")
            "tip", "hint", "important" -> Triple(0xFF0D9488, 0xFFF0FDFA, "✦")
            "warning", "caution", "attention" -> Triple(0xFFD97706, 0xFFFFFBEB, "▲")
            "danger", "error", "failure", "fail", "bug" -> Triple(0xFFDC2626, 0xFFFEF2F2, "✖")
            "success", "check", "done" -> Triple(0xFF16A34A, 0xFFF0FDF4, "✔")
            "question", "help", "faq" -> Triple(0xFF7C3AED, 0xFFF5F3FF, "?")
            "example" -> Triple(0xFF4F46E5, 0xFFEEF2FF, "◈")
            "abstract", "summary", "tldr", "todo" -> Triple(0xFF0284C7, 0xFFF0F9FF, "☰")
            else -> Triple(0xFF475569, 0xFFF8FAFC, "❝")
        }

        val callout = ObsidianCallout(
            type = type,
            title = title,
            accentColorHex = spec.first,
            backgroundColorHex = spec.second,
            iconGlyph = spec.third
        )
        return callout to remainder
    }

    private fun extractYamlFrontmatter(text: String): Pair<List<Pair<String, String>>, String> {
        if (!text.startsWith("---\n")) return emptyList<Pair<String, String>>() to text
        val endIdx = text.indexOf("\n---", startIndex = 4)
        if (endIdx < 0) return emptyList<Pair<String, String>>() to text

        val afterClose = endIdx + 4
        if (afterClose < text.length && text[afterClose] != '\n') {
            return emptyList<Pair<String, String>>() to text
        }

        val yamlRaw = text.substring(4, endIdx)
        val properties = mutableListOf<Pair<String, String>>()
        var currentKey: String? = null
        val listAccumulator = mutableListOf<String>()

        fun flushPendingList() {
            val k = currentKey
            if (k != null && listAccumulator.isNotEmpty()) {
                properties.add(k to listAccumulator.joinToString(", "))
                listAccumulator.clear()
            }
            currentKey = null
        }

        for (line in yamlRaw.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            if (trimmed.startsWith("- ") && currentKey != null) {
                listAccumulator.add(trimmed.removePrefix("- ").trim().trim('"', '\''))
                continue
            }
            val colonIdx = line.indexOf(':')
            if (colonIdx > 0) {
                flushPendingList()
                val key = line.substring(0, colonIdx).trim()
                val value = line.substring(colonIdx + 1).trim().trim('"', '\'')
                if (value.isEmpty()) {
                    currentKey = key
                } else {
                    properties.add(key to value)
                }
            }
        }
        flushPendingList()

        val body = text.substring((afterClose + 1).coerceAtMost(text.length))
        return properties to body
    }

    private fun maskFencedCodeBlocks(
        text: String,
        tokenGenerator: (String) -> String
    ): String {
        val lines = text.split('\n')
        val out = StringBuilder(text.length)
        var inFence = false
        var fenceChar = '`'
        var fenceLen = 0
        val fenceBuffer = StringBuilder()

        for ((index, line) in lines.withIndex()) {
            if (!inFence) {
                val m = FENCE_OPEN_REGEX.find(line)
                if (m != null) {
                    val marker = m.groupValues[2]
                    fenceChar = marker[0]
                    fenceLen = marker.length
                    inFence = true
                    fenceBuffer.clear()
                    fenceBuffer.append(line)
                } else {
                    if (index > 0) out.append('\n')
                    out.append(line)
                }
            } else {
                fenceBuffer.append('\n').append(line)
                val trimmed = line.trim()
                if (trimmed.length >= fenceLen && trimmed.all { it == fenceChar }) {
                    inFence = false
                    if (out.isNotEmpty()) out.append('\n')
                    out.append(tokenGenerator(fenceBuffer.toString()))
                }
            }
        }

        if (inFence) {
            if (out.isNotEmpty()) out.append('\n')
            out.append(fenceBuffer.toString())
        }
        return out.toString()
    }
}
