package com.ecoprint.app

import android.app.Application
import com.ecoprint.app.data.ObsidianVaultRepository
import com.ecoprint.app.data.PrinterRepository
import com.ecoprint.app.printer.EscprPrintClient
import com.ecoprint.app.printer.IppPrintClient
import com.ecoprint.app.printer.PrintTransportEngine
import com.ecoprint.app.printer.PrinterDiscoveryManager

class EcoPrintApplication : Application() {

    lateinit var printerRepository: PrinterRepository
        private set

    lateinit var obsidianVaultRepository: ObsidianVaultRepository
        private set

    lateinit var ippPrintClient: IppPrintClient
        private set

    lateinit var escprPrintClient: EscprPrintClient
        private set

    lateinit var printTransportEngine: PrintTransportEngine
        private set

    lateinit var printerDiscoveryManager: PrinterDiscoveryManager
        private set

    override fun onCreate() {
        super.onCreate()
        printerRepository = PrinterRepository(this)
        obsidianVaultRepository = ObsidianVaultRepository(this)
        ippPrintClient = IppPrintClient(this)
        escprPrintClient = EscprPrintClient(this)
        printTransportEngine = PrintTransportEngine(ippPrintClient, escprPrintClient)
        printerDiscoveryManager = PrinterDiscoveryManager(this, ippPrintClient)
    }
}
