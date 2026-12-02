package com.ecoprint.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class PaperSize(
    val displayName: String,
    val shortLabel: String,
    val widthMm: Float,
    val heightMm: Float,
    val escprId: Int,
    val pwgMediaName: String
) {
    A4("DIN A4 (210 × 297 mm)", "A4", 210f, 297f, 0x00, "iso_a4_210x297mm"),
    A5("DIN A5 (148 × 210 mm)", "A5", 148f, 210f, 0x03, "iso_a5_148x210mm"),
    A6("DIN A6 (105 × 148 mm)", "A6", 105f, 148f, 0x04, "iso_a6_105x148mm"),
    PHOTO_10X15("Foto 10 × 15 cm (4 × 6\")", "10×15", 101.6f, 152.4f, 0x0A, "na_index-4x6_4x6in"),
    PHOTO_13X18("Foto 13 × 18 cm (5 × 7\" / 2L)", "13×18", 127f, 177.8f, 0x1C, "oe_photo-2l_5x7in"),
    LETTER("US Letter (216 × 279 mm)", "Letter", 215.9f, 279.4f, 0x01, "na_letter_8.5x11in"),
    B5("JIS B5 (182 × 257 mm)", "B5", 182f, 257f, 0x05, "jis_b5_182x257mm");

    val widthPoints: Float get() = widthMm * 72f / 25.4f
    val heightPoints: Float get() = heightMm * 72f / 25.4f
}

@Serializable
enum class MediaType(
    val displayName: String,
    val escprId: Int,
    val ippKeyword: String
) {
    PLAIN("Normalpapier", 0x00, "stationery"),
    PHOTO_GLOSSY("Fotopapier Glänzend", 0x0B, "photographic-glossy"),
    PHOTO_SEMI_GLOSS("Fotopapier Seidenglanz", 0x29, "photographic-semi-gloss"),
    PHOTO_MATTE("Fotopapier Matt", 0x05, "photographic-matte"),
    THICK("Dickes Papier / Umschlag", 0xA1, "cardstock")
}

@Serializable
enum class PaperTray(
    val displayName: String,
    val escprPpByte5: Byte,
    val escprPpByte6: Byte,
    val ippSource: String
) {
    AUTO("Automatisch", 0x01, 0xFF.toByte(), "auto"),
    REAR("Hinterer Einzug", 0x01, 0x00, "rear"),
    FRONT("Kassette (Vorne)", 0x01, 0x01, "main")
}

@Serializable
enum class ColorModeOption(val displayName: String) {
    COLOR("Farbe"),
    MONOCHROME("Schwarz-Weiß (Graustufen)")
}

@Serializable
enum class DuplexOption(val displayName: String, val shortLabel: String) {
    NONE("Einseitig", "Aus"),
    LONG_EDGE("Beidseitig (Lange Kante)", "Lang"),
    SHORT_EDGE("Beidseitig (Kurze Kante)", "Kurz"),
    MANUAL_DUPLEX("Manueller Duplexdruck (Wende-Assistent)", "Manuell")
}

@Serializable
enum class PrintQualityOption(val displayName: String, val escprCode: Byte) {
    DRAFT("Entwurf (Schnell)", 0),
    NORMAL("Standard", 1),
    HIGH("Hoch (Beste Qualität)", 2)
}

@Serializable
enum class OrientationOption(val displayName: String) {
    AUTO("Automatisch"),
    PORTRAIT("Hochformat"),
    LANDSCAPE("Querformat")
}

@Serializable
enum class MarginPreset(val displayName: String, val mm: Float) {
    STANDARD("Standard (3 mm)", 3f),
    BORDERLESS("Randlos (0 mm)", 0f),
    NARROW("Schmal (6 mm)", 6f),
    WIDE("Breit (15 mm)", 15f),
    CUSTOM("Benutzerdefiniert", 10f)
}

@Serializable
enum class PageRangeMode(val displayName: String) {
    ALL("Alle Seiten"),
    ODD("Nur ungerade Seiten"),
    EVEN("Nur gerade Seiten"),
    CUSTOM("Bereich (z. B. 1-3, 5)")
}

@Serializable
enum class ImageScaleMode(val displayName: String) {
    FIT("Einpassen (Ganzes Bild)"),
    FILL("Ausfüllen (Zuschneiden)")
}

@Serializable
enum class MarkdownFontScale(val displayName: String, val basePt: Float) {
    SMALL("Klein (10 pt)", 10f),
    MEDIUM("Mittel (11.5 pt)", 11.5f),
    LARGE("Groß (13.5 pt)", 13.5f)
}

@Serializable
data class PrintJobConfig(
    val copies: Int = 1,
    val collate: Boolean = true,
    val pageRangeMode: PageRangeMode = PageRangeMode.ALL,
    val customPageRange: String = "",
    val reverseOrder: Boolean = false,
    val orientation: OrientationOption = OrientationOption.AUTO,
    val pagesPerSheet: Int = 1,
    val imageScaleMode: ImageScaleMode = ImageScaleMode.FIT,
    val marginPreset: MarginPreset = MarginPreset.STANDARD,
    val customMarginTopMm: Float = 10f,
    val customMarginBottomMm: Float = 10f,
    val customMarginLeftMm: Float = 10f,
    val customMarginRightMm: Float = 10f,
    val duplex: DuplexOption = DuplexOption.NONE,
    val colorMode: ColorModeOption = ColorModeOption.COLOR,
    val paperSize: PaperSize = PaperSize.A4,
    val mediaType: MediaType = MediaType.PLAIN,
    val paperTray: PaperTray = PaperTray.AUTO,
    val quality: PrintQualityOption = PrintQualityOption.NORMAL,
    val showYamlFrontmatter: Boolean = false,
    val markdownFontScale: MarkdownFontScale = MarkdownFontScale.MEDIUM,
    val showMarkdownHeaderTitle: Boolean = true
) {
    fun effectiveMarginMm(): MarginRectMm {
        return when (marginPreset) {
            MarginPreset.CUSTOM -> MarginRectMm(
                top = customMarginTopMm.coerceIn(0f, 50f),
                bottom = customMarginBottomMm.coerceIn(0f, 50f),
                left = customMarginLeftMm.coerceIn(0f, 50f),
                right = customMarginRightMm.coerceIn(0f, 50f)
            )
            else -> MarginRectMm(
                top = marginPreset.mm,
                bottom = marginPreset.mm,
                left = marginPreset.mm,
                right = marginPreset.mm
            )
        }
    }

    val isBorderless: Boolean
        get() = marginPreset == MarginPreset.BORDERLESS
}

data class MarginRectMm(
    val top: Float,
    val bottom: Float,
    val left: Float,
    val right: Float
) {
    fun toPoints(): MarginRectPt {
        val factor = 72f / 25.4f
        return MarginRectPt(
            top = top * factor,
            bottom = bottom * factor,
            left = left * factor,
            right = right * factor
        )
    }
}

data class MarginRectPt(
    val top: Float,
    val bottom: Float,
    val left: Float,
    val right: Float
)
