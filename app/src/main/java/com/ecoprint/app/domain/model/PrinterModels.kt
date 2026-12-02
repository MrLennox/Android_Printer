package com.ecoprint.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class PrintProtocol(val label: String) {
    AUTO("Automatisch (IPP / ESC/P-R)"),
    IPP("IPP / AirPrint (Port 631)"),
    ESCPR_RAW("Epson ESC/P-R (Port 9100)")
}

@Serializable
data class InkLevel(
    val name: String,
    val colorHex: Long,
    val percent: Int
)

@Serializable
data class PrinterCapabilities(
    val supportsIpp: Boolean = false,
    val supportsEscprRaw: Boolean = false,
    val supportsPdfDirect: Boolean = false,
    val supportsPwgRaster: Boolean = true,
    val supportsDuplex: Boolean = false,
    val supportsBorderless: Boolean = true,
    val supportsColor: Boolean = true,
    val ippPath: String = "/ipp/print",
    val useTls: Boolean = false,
    val supportedMedia: List<PaperSize> = PaperSize.entries
)

@Serializable
data class DiscoveredPrinter(
    val id: String,
    val name: String,
    val ipAddress: String,
    val port: Int,
    val protocol: PrintProtocol,
    val capabilities: PrinterCapabilities = PrinterCapabilities(),
    val isOnline: Boolean = true,
    val inkLevels: List<InkLevel> = emptyList(),
    val lastSeenEpochMs: Long = System.currentTimeMillis()
) {
    fun effectiveProtocol(): PrintProtocol {
        return when (protocol) {
            PrintProtocol.IPP -> PrintProtocol.IPP
            PrintProtocol.ESCPR_RAW -> PrintProtocol.ESCPR_RAW
            PrintProtocol.AUTO -> if (capabilities.supportsIpp) PrintProtocol.IPP else PrintProtocol.ESCPR_RAW
        }
    }
}
