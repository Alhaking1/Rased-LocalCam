package com.localcam.viewer.net

import android.content.Context
import android.net.wifi.WifiManager
import com.localcam.viewer.security.LanGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

object KnownPorts {
    const val RTSP = 554
    const val ONVIF_XM = 8899
    const val DVRIP = 34567

    /** Ports that confirm a device is actually an IP camera (never plain routers with HTTP 80 only). */
    val CAMERA_SIGNATURE = setOf(DVRIP, RTSP, 8554, ONVIF_XM)

    /** Ports used when sweeping the subnet (kept short for speed). */
    val DISCOVERY = listOf(DVRIP, RTSP, 8554, ONVIF_XM)

    /** Ports checked in a full diagnostic of one camera. */
    val ALL = listOf(554, 8554, 80, 8080, 8000, 8899, 34567, 34599, 6668, 5000, 23, 9530)

    fun label(p: Int): String = when (p) {
        554, 8554 -> "RTSP"
        80, 8080, 8000 -> "HTTP / ONVIF"
        8899 -> "ONVIF (Xiongmai)"
        34567 -> "DVRIP / Sofia (Xiongmai — محلي)"
        34599 -> "Xiongmai media"
        6668 -> "Tuya (سحابي/محلي)"
        5000 -> "RTSP/HTTP بديل"
        23 -> "Telnet ⚠"
        9530 -> "منفذ تصحيح XM ⚠"
        else -> "?"
    }
}

object PortScanner {
    suspend fun isOpen(addr: InetAddress, port: Int, timeoutMs: Int = 400): Boolean =
        withContext(Dispatchers.IO) {
            try {
                Socket().use { it.connect(InetSocketAddress(addr, port), timeoutMs); true }
            } catch (e: Exception) {
                false
            }
        }

    suspend fun scan(addr: InetAddress, ports: List<Int>, timeoutMs: Int = 600): Map<Int, Boolean> =
        coroutineScope {
            ports.distinct().map { p -> async { p to isOpen(addr, p, timeoutMs) } }.awaitAll().toMap()
        }
}

data class DiscoveredHost(
    val ip: String,
    val openPorts: List<Int> = emptyList(),
    val onvifXaddrs: List<String> = emptyList(),
) {
    val likelyXiongmai get() = KnownPorts.DVRIP in openPorts
    fun merge(o: DiscoveredHost) = copy(
        openPorts = (openPorts + o.openPorts).distinct().sorted(),
        onvifXaddrs = (onvifXaddrs + o.onvifXaddrs).distinct(),
    )
}

sealed interface ScanEvent {
    data class Progress(val done: Int, val total: Int) : ScanEvent
    data class Found(val host: DiscoveredHost) : ScanEvent
}

class LanDiscovery(private val ctx: Context, private val binder: WifiNetworkBinder) {

    fun localSubnet(): Pair<InetAddress, Int>? = binder.localIpv4()

    /** Checks the Wi-Fi gateway first (instant discovery when connected to a camera's own AP). */
    suspend fun probeGateway(ports: List<Int> = KnownPorts.DISCOVERY): DiscoveredHost? = withContext(Dispatchers.IO) {
        val gw = binder.gatewayIpv4() ?: return@withContext null
        if (!LanGuard.isLanAddress(gw)) return@withContext null
        val open = coroutineScope {
            ports.map { p -> async { if (PortScanner.isOpen(gw, p, 450)) p else null } }
                .awaitAll().filterNotNull().sorted()
        }
        // Ignore ordinary Wi-Fi routers that do not expose any camera protocol port.
        if (open.none { it in KnownPorts.CAMERA_SIGNATURE }) null else DiscoveredHost(gw.hostAddress!!, open)
    }

    /** Sweeps the local /24 for camera-like ports. Only private ranges are ever scanned. */
    fun scanSubnet(ports: List<Int> = KnownPorts.DISCOVERY): Flow<ScanEvent> = channelFlow {
        val self = localSubnet()?.first ?: return@channelFlow
        if (!LanGuard.isLanAddress(self)) return@channelFlow
        val b = self.address
        val selfLast = b[3].toInt() and 0xFF
        val targets = (1..254).filter { it != selfLast }
            .map { InetAddress.getByAddress(byteArrayOf(b[0], b[1], b[2], it.toByte())) }
        val sem = Semaphore(48)
        val done = AtomicInteger()
        targets.map { addr ->
            launch(Dispatchers.IO) {
                sem.withPermit {
                    val open = ports.map { p -> async { if (PortScanner.isOpen(addr, p, 350)) p else null } }
                        .awaitAll().filterNotNull()
                    if (open.isNotEmpty()) send(ScanEvent.Found(DiscoveredHost(addr.hostAddress!!, open.sorted())))
                    send(ScanEvent.Progress(done.incrementAndGet(), targets.size))
                }
            }
        }.joinAll()
    }

    /** ONVIF WS-Discovery probe (UDP multicast). Returns responding LAN devices. */
    suspend fun wsDiscovery(timeoutMs: Int = 3000): List<DiscoveredHost> = withContext(Dispatchers.IO) {
        val wifi = ctx.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("localcam-wsd")?.apply { setReferenceCounted(false); acquire() }
        val found = linkedMapOf<String, DiscoveredHost>()
        try {
            DatagramSocket().use { sock ->
                sock.soTimeout = 500
                val probe = """<?xml version="1.0" encoding="UTF-8"?><e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope" xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:dn="http://www.onvif.org/ver10/network/wsdl"><e:Header><w:MessageID>uuid:${UUID.randomUUID()}</w:MessageID><w:To e:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To><w:Action e:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header><e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body></e:Envelope>"""
                    .toByteArray()
                val group = InetAddress.getByName("239.255.255.250")
                repeat(2) { sock.send(DatagramPacket(probe, probe.size, group, 3702)) }
                val buf = ByteArray(16 * 1024)
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(pkt)
                    } catch (e: SocketTimeoutException) {
                        continue
                    }
                    val src = pkt.address ?: continue
                    if (!LanGuard.isLanAddress(src)) continue
                    val text = String(pkt.data, 0, pkt.length)
                    val xaddrs = SoapXml.text(text, "XAddrs")?.split(' ')?.filter { it.isNotBlank() } ?: emptyList()
                    val ip = src.hostAddress ?: continue
                    val h = DiscoveredHost(ip, onvifXaddrs = xaddrs)
                    found[ip] = found[ip]?.merge(h) ?: h
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { lock?.release() }
        }
        found.values.toList()
    }
}
