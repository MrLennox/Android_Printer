package com.ecoprint.app.document

import com.ecoprint.app.domain.model.PageRangeMode

object PageRangeParser {

    data class ParseResult(
        val zeroBasedPages: List<Int>,
        val errorMessage: String? = null
    )

    fun parse(
        totalPages: Int,
        mode: PageRangeMode,
        customExpr: String = "",
        reverseOrder: Boolean = false
    ): ParseResult {
        if (totalPages <= 0) {
            return ParseResult(emptyList(), "Dokument hat keine Seiten.")
        }

        val baseIndices: List<Int> = when (mode) {
            PageRangeMode.ALL -> (0 until totalPages).toList()
            PageRangeMode.ODD -> (0 until totalPages).filter { (it + 1) % 2 == 1 }
            PageRangeMode.EVEN -> (0 until totalPages).filter { (it + 1) % 2 == 0 }
            PageRangeMode.CUSTOM -> {
                val parsed = parseCustomExpression(totalPages, customExpr)
                if (parsed.errorMessage != null) return parsed
                parsed.zeroBasedPages
            }
        }

        val ordered = if (reverseOrder) baseIndices.reversed() else baseIndices
        return ParseResult(ordered)
    }

    private fun parseCustomExpression(totalPages: Int, expr: String): ParseResult {
        val trimmed = expr.trim()
        if (trimmed.isEmpty()) {
            return ParseResult(emptyList(), "Bitte Seitenbereich angeben (z. B. 1-3, 5).")
        }

        val selected = LinkedHashSet<Int>()
        val tokens = trimmed.split(',')
        for (rawToken in tokens) {
            val token = rawToken.trim()
            if (token.isEmpty()) continue

            if ('-' in token) {
                val parts = token.split('-')
                if (parts.size != 2) {
                    return ParseResult(emptyList(), "Ungültiger Bereich: \"$token\"")
                }
                val start = parts[0].trim().toIntOrNull()
                val end = parts[1].trim().toIntOrNull()
                if (start == null || end == null || start < 1 || end < 1) {
                    return ParseResult(emptyList(), "Ungültige Seitenzahl in \"$token\"")
                }
                val clampedStart = start.coerceAtMost(totalPages)
                val clampedEnd = end.coerceAtMost(totalPages)
                if (start > totalPages && end > totalPages) continue
                if (clampedStart <= clampedEnd) {
                    for (p in clampedStart..clampedEnd) selected.add(p - 1)
                } else {
                    for (p in clampedStart downTo clampedEnd) selected.add(p - 1)
                }
            } else {
                val pageNum = token.toIntOrNull()
                    ?: return ParseResult(emptyList(), "Ungültige Seitenzahl: \"$token\"")
                if (pageNum < 1) {
                    return ParseResult(emptyList(), "Seitenzahlen beginnen bei 1.")
                }
                if (pageNum <= totalPages) {
                    selected.add(pageNum - 1)
                }
            }
        }

        if (selected.isEmpty()) {
            return ParseResult(emptyList(), "Keine Seite im Bereich 1–$totalPages ausgewählt.")
        }
        return ParseResult(selected.toList())
    }
}
