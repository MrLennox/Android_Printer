package com.ecoprint.app.printer

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.ecoprint.app.domain.model.DiscoveredPrinter
import com.ecoprint.app.domain.model.PrintProtocol
import com.ecoprint.app.domain.model.PrinterCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import kotlin.coroutines.resume

class PrinterDiscoveryManager(
    private val context: Context,
    private val ippPrintClient: IppPrintClient
) {

    private val resolveMutex = Mutex()

    fun discoverPrinters(): Flow<DiscoveredPrinter> = channelFlow {
        val seenIps = HashSet<String>()
        val seenMutex = Mutex()
        val pendingResolve = Channel<Pair<NsdServiceInfo, String>>(capacity = 64)

        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = runCatching {
            wifiManager?.createMulticastLock("ecoprint_mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        suspend fun emitPrinter(printer: DiscoveredPrinter) {
            val shouldSend = seenMutex.withLock { seenIps.add(printer.ipAddress) }
            if (shouldSend) send(printer)
        }

        // 1. Sequential NSD service resolver worker
        val resolverJob = launch(Dispatchers.IO) {
            for ((info, serviceType) in pendingResolve) {
                if (nsdManager == null) continue
                val resolved = resolveServiceSafe(nsdManager, info) ?: continue
                val hostIp = resolved.host?.hostAddress ?: continue
                val port = resolved.port
                val friendlyName = resolved.serviceName

                val printer = buildPrinterForHost(
                    ip = hostIp,
                    preferredPort = port,
                    knownName = friendlyName,
                    isPdlService = serviceType.contains("pdl-datastream")
                )
                if (printer != null) {
                    emitPrinter(printer)
                }
            }
        }

        // 2. Register mDNS discovery listeners
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()
        if (nsdManager != null) {
            for (serviceType in listOf("_ipp._tcp.", "_ipps._tcp.", "_pdl-datastream._tcp.")) {
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
                    override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
                    override fun onDiscoveryStarted(serviceType: String?) {}
                    override fun onDiscoveryStopped(serviceType: String?) {}
                    override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}
                    override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                        if (serviceInfo != null) {
                            pendingResolve.trySend(serviceInfo to serviceType)
                        }
                    }
                }
                runCatching {
                    nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                    listeners.add(listener)
                }
            }
        }

        // 3. Parallel /24 Subnet IP Sweep (finds ET-1810/ET-2710/ET-2810 without mDNS/AirPrint!)
        val subnetJob = launch(Dispatchers.IO) {
            scanLocalSubnet { printer ->
                emitPrinter(printer)
            }
        }

        subnetJob.join()
        // Keep mDNS running briefly after subnet scan if needed, then close cleanly
        withTimeoutOrNull(1_500L) {
            kotlinx.coroutines.delay(1_500L)
        }

        listeners.forEach { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        pendingResolve.close()
        resolverJob.cancel()
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock.release()
        }
    }

    suspend fun probeManualIp(
        ipInput: String,
        preferredProtocol: PrintProtocol = PrintProtocol.AUTO
    ): DiscoveredPrinter? = withContext(Dispatchers.IO) {
        val cleanIp = ipInput.trim()
        if (cleanIp.isBlank()) return@withContext null

        val supports631 = isPortOpen(cleanIp, 631, timeoutMs = 1_200)
        val supports9100 = isPortOpen(cleanIp, 9100, timeoutMs = 1_200)

        if (!supports631 && !supports9100) return@withContext null

        val ippPrinter = if (supports631 && preferredProtocol != PrintProtocol.ESCPR_RAW) {
            ippPrintClient.probePrinter(cleanIp, 631)
        } else {
            null
        }

        if (ippPrinter != null) {
            return@withContext ippPrinter.copy(
                protocol = preferredProtocol,
                capabilities = ippPrinter.capabilities.copy(
                    supportsEscprRaw = supports9100
                )
            )
        }

        val httpModel = fetchPrinterWebTitle(cleanIp)
        DiscoveredPrinter(
            id = "escpr:$cleanIp:9100",
            name = httpModel ?: "Epson EcoTank ($cleanIp)",
            ipAddress = cleanIp,
            port = if (preferredProtocol == PrintProtocol.IPP && supports631) 631 else 9100,
            protocol = if (preferredProtocol == PrintProtocol.IPP) PrintProtocol.IPP else PrintProtocol.ESCPR_RAW,
            capabilities = PrinterCapabilities(
                supportsIpp = supports631,
                supportsEscprRaw = supports9100,
                supportsPdfDirect = false,
                supportsPwgRaster = supports631,
                supportsDuplex = false,
                supportsBorderless = true,
                supportsColor = true
            ),
            isOnline = true
        )
    }

    private suspend fun scanLocalSubnet(onFound: suspend (DiscoveredPrinter) -> Unit) = coroutineScope {
        val localIp = findLocalIpv4Address() ?: return@coroutineScope
        val prefix = localIp.substringBeforeLast('.')
        val semaphore = Semaphore(32)

        (1..254).map { host ->
            async(Dispatchers.IO) {
                val targetIp = "$prefix.$host"
                if (targetIp == localIp) return@async
                semaphore.withPermit {
                    val has631 = isPortOpen(targetIp, 631, timeoutMs = 350)
                    val has9100 = isPortOpen(targetIp, 9100, timeoutMs = 350)
                    if (!has631 && !has9100) return@withPermit

                    val printer = buildPrinterForHost(
                        ip = targetIp,
                        preferredPort = if (has631) 631 else 9100,
                        knownName = null,
                        isPdlService = !has631,
                        known9100 = has9100
                    )
                    if (printer != null) {
                        onFound(printer)
                    }
                }
            }
        }.awaitAll()
    }

    private suspend fun buildPrinterForHost(
        ip: String,
        preferredPort: Int,
        knownName: String?,
        isPdlService: Boolean,
        known9100: Boolean? = null
    ): DiscoveredPrinter? {
        if (!isPdlService) {
            val ippPrinter = ippPrintClient.probePrinter(ip, if (preferredPort > 0) preferredPort else 631, knownName)
            if (ippPrinter != null) {
                val has9100 = known9100 ?: isPortOpen(ip, 9100, timeoutMs = 400)
                return ippPrinter.copy(
                    capabilities = ippPrinter.capabilities.copy(supportsEscprRaw = has9100)
                )
            }
        }

        val has9100 = known9100 ?: isPortOpen(ip, 9100, timeoutMs = 500)
        if (!has9100) return null

        val webTitle = fetchPrinterWebTitle(ip)
        return DiscoveredPrinter(
            id = "escpr:$ip:9100",
            name = webTitle ?: knownName?.takeIf { it.isNotBlank() } ?: "Epson EcoTank ($ip)",
            ipAddress = ip,
            port = 9100,
            protocol = PrintProtocol.ESCPR_RAW,
            capabilities = PrinterCapabilities(
                supportsIpp = false,
                supportsEscprRaw = true,
                supportsPdfDirect = false,
                supportsPwgRaster = false,
                supportsDuplex = false,
                supportsBorderless = true,
                supportsColor = true
            ),
            isOnline = true
        )
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveServiceSafe(
        nsdManager: NsdManager,
        serviceInfo: NsdServiceInfo
    ): NsdServiceInfo? = resolveMutex.withLock {
        withTimeoutOrNull(2_500L) {
            suspendCancellableCoroutine { cont ->
                nsdManager.resolveService(
                    serviceInfo,
                    object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }

                        override fun onServiceResolved(info: NsdServiceInfo?) {
                            if (cont.isActive) cont.resume(info)
                        }
                    }
                )
            }
        }
    }

    private fun isPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun fetchPrinterWebTitle(ip: String): String? {
        return runCatching {
            val conn = (URL("http://$ip:80/").openConnection() as HttpURLConnection).apply {
                connectTimeout = 600
                readTimeout = 800
                instanceFollowRedirects = true
            }
            try {
                if (conn.responseCode !in 200..399) return null
                val html = conn.inputStream.bufferedReader().readText().take(8192)
                val match = Regex("<title>\\s*(.*?)\\s*</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .find(html)
                val title = match?.groupValues?.getOrNull(1)
                    ?.replace(Regex("\\s+"), " ")
                    ?.trim()
                if (!title.isNullOrBlank() && title.length in 3..64) title else null
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun findLocalIpv4Address(): String? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNetwork = cm?.activeNetwork
        val linkProps = if (activeNetwork != null) cm.getLinkProperties(activeNetwork) else null
        linkProps?.linkAddresses?.forEach { linkAddr ->
            val addr = linkAddr.address
            if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                return addr.hostAddress
            }
        }

        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return null
        while (interfaces.hasMoreElements()) {
            val nif = interfaces.nextElement()
            if (!nif.isUp || nif.isLoopback) continue
            val addrs = nif.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    return addr.hostAddress
                }
            }
        }
        return null
    }
}
