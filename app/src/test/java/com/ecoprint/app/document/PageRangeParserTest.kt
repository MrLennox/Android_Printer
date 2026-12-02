package com.ecoprint.app.document

import com.ecoprint.app.domain.model.PageRangeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PageRangeParserTest {

    @Test
    fun parsesAllOddEvenAndReversed() {
        assertEquals(listOf(0, 1, 2, 3, 4), PageRangeParser.parse(5, PageRangeMode.ALL).zeroBasedPages)
        assertEquals(listOf(0, 2, 4), PageRangeParser.parse(5, PageRangeMode.ODD).zeroBasedPages)
        assertEquals(listOf(1, 3), PageRangeParser.parse(5, PageRangeMode.EVEN).zeroBasedPages)
        assertEquals(listOf(4, 2, 0), PageRangeParser.parse(5, PageRangeMode.ODD, reverseOrder = true).zeroBasedPages)
    }

    @Test
    fun parsesCustomRangesAndValidatesErrors() {
        val ok = PageRangeParser.parse(10, PageRangeMode.CUSTOM, "1-3, 5, 9-8")
        assertNull(ok.errorMessage)
        assertEquals(listOf(0, 1, 2, 4, 8, 7), ok.zeroBasedPages)

        val clamped = PageRangeParser.parse(4, PageRangeMode.CUSTOM, "2-9")
        assertNull(clamped.errorMessage)
        assertEquals(listOf(1, 2, 3), clamped.zeroBasedPages)

        val invalid = PageRangeParser.parse(5, PageRangeMode.CUSTOM, "1-abc")
        assertNotNull(invalid.errorMessage)

        val empty = PageRangeParser.parse(5, PageRangeMode.CUSTOM, "  ")
        assertNotNull(empty.errorMessage)
    }
}
