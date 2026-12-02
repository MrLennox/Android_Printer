package com.ecoprint.app.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObsidianSyntaxPreprocessorTest {

    @Test
    fun extractsAndStripsYamlFrontmatter() {
        val raw = """
            ---
            title: Analysis I
            tags:
              - uni
              - mathe
            date: "2026-12-02"
            ---
            # Kapitel 1
            Hallo Welt
        """.trimIndent()

        val result = ObsidianSyntaxPreprocessor.preprocess(raw)
        assertEquals(3, result.frontmatter.size)
        assertEquals("title" to "Analysis I", result.frontmatter[0])
        assertEquals("tags" to "uni, mathe", result.frontmatter[1])
        assertEquals("date" to "2026-12-02", result.frontmatter[2])
        assertFalse(result.commonMarkSource.contains("title: Analysis I"))
        assertTrue(result.commonMarkSource.startsWith("# Kapitel 1"))
    }

    @Test
    fun convertsImageEmbedsWikiLinksAndHighlights() {
        val raw = """
            Siehe ![[Attachments/diagram.png|450]] und ![[foto.jpg]].
            Verweis auf [[Lineare Algebra#Eigenwerte|Eigenwerte]] sowie [[Notiz 2]].
            Das ist ==sehr wichtig==!
        """.trimIndent()

        val result = ObsidianSyntaxPreprocessor.preprocess(raw)
        assertTrue(result.commonMarkSource.contains("![obs-img|450](obsidian-vault://Attachments%2Fdiagram.png)"))
        assertTrue(result.commonMarkSource.contains("![obs-img](obsidian-vault://foto.jpg)"))
        assertTrue(result.commonMarkSource.contains("[Eigenwerte](obsidian-link://internal)"))
        assertTrue(result.commonMarkSource.contains("[Notiz 2](obsidian-link://internal)"))
        assertTrue(result.commonMarkSource.contains("\u001Esehr wichtig\u001F"))
    }

    @Test
    fun protectsCodeBlocksFromObsidianAndLatexParsing() {
        val raw = """
            ```kotlin
            val link = "[[Notiz]]"
            val math = "${'$'}x + y${'$'}"
            val img = "![[pic.png]]"
            ```

            Inline `[[kept]]` und `${'$'}kept${'$'}` bleiben erhalten.
        """.trimIndent()

        val result = ObsidianSyntaxPreprocessor.preprocess(raw)
        assertTrue(result.commonMarkSource.contains("\"[[Notiz]]\""))
        assertTrue(result.commonMarkSource.contains("`[[kept]]`"))
        assertTrue(result.inlineMathExpressions.isEmpty())
    }

    @Test
    fun extractsLatexMathAndIgnoresCurrencyValues() {
        val raw = """
            Inline Formel: ${'$'}E = mc^2${'$'} und Preis \$100 oder $50 und $100 im Text.

            $$
            \int_0^1 x^2 \, dx = \frac{1}{3}
            $$
        """.trimIndent()

        val result = ObsidianSyntaxPreprocessor.preprocess(raw)
        assertEquals(1, result.inlineMathExpressions.size)
        assertEquals("E = mc^2", result.inlineMathExpressions.values.first())
        assertEquals(1, result.displayMathBlocks.size)
        assertTrue(result.displayMathBlocks.values.first().contains("\\int_0^1"))
        assertTrue(result.commonMarkSource.contains("\\$100"))
    }

    @Test
    fun parsesObsidianCalloutHeaders() {
        val note = ObsidianSyntaxPreprocessor.parseCalloutHeader("[!NOTE] Wichtiger Hinweis\nInhalt")
        assertNotNull(note)
        assertEquals("note", note!!.first.type)
        assertEquals("Wichtiger Hinweis", note.first.title)
        assertEquals("Inhalt", note.second)

        val warn = ObsidianSyntaxPreprocessor.parseCalloutHeader("[!WARNING]-")
        assertNotNull(warn)
        assertEquals("warning", warn!!.first.type)
        assertEquals("Warning", warn.first.title)
    }
}
