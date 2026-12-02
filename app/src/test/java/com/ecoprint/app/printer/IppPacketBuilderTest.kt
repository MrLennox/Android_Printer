package com.ecoprint.app.printer

import com.hp.jipp.encoding.IppPacket
import com.hp.jipp.encoding.Tag
import com.hp.jipp.model.Operation
import com.hp.jipp.model.PrintColorMode
import com.hp.jipp.model.Sides
import com.hp.jipp.model.Types
import com.hp.jipp.pdl.ColorSpace
import com.hp.jipp.pdl.OutputSettings
import com.hp.jipp.pdl.RenderableDocument
import com.hp.jipp.pdl.RenderablePage
import com.hp.jipp.pdl.pwg.PwgSettings
import com.hp.jipp.pdl.pwg.PwgWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.URI

class IppPacketBuilderTest {

    @Test
    fun buildsValidIppAttributesAndPrintJobPackets() {
        val uri = URI.create("ipp://192.168.178.45:631/ipp/print")
        val attrsPacket = IppPacket.getPrinterAttributes(uri)
            .putOperationAttributes(Types.requestedAttributes.of("printer-name", "marker-levels"))
            .build()
        assertEquals(Operation.getPrinterAttributes, attrsPacket.operation)

        val printPacket = IppPacket.printJob(uri)
            .putOperationAttributes(
                Types.requestingUserName.of("EcoPrint"),
                Types.documentFormat.of("image/pwg-raster")
            )
            .putJobAttributes(
                Types.copies.of(2),
                Types.sides.of(Sides.oneSided),
                Types.printColorMode.of(PrintColorMode.color)
            )
            .build()
        assertEquals(Operation.printJob, printPacket.operation)
        assertEquals(2, printPacket.getValue(Tag.jobAttributes, Types.copies))
    }

    @Test
    fun pwgWriterProducesValidRaS2HeaderStream() {
        val doc = object : RenderableDocument() {
            override val dpi: Int = 300
            override fun iterator(): Iterator<RenderablePage> = listOf(
                object : RenderablePage(64, 64) {
                    override fun render(
                        yOffset: Int,
                        swathHeight: Int,
                        colorSpace: ColorSpace,
                        byteArray: ByteArray
                    ) {
                        byteArray.fill(0xFF.toByte())
                    }
                }
            ).iterator()
        }

        val out = ByteArrayOutputStream()
        val settings = PwgSettings(
            output = OutputSettings(colorSpace = ColorSpace.Rgb, sides = Sides.oneSided)
        )
        PwgWriter(out, settings).use { it.write(doc) }
        val bytes = out.toByteArray()

        assertTrue(bytes.size > 1800)
        assertEquals("RaS2", String(bytes, 0, 4, Charsets.US_ASCII))
    }
}
