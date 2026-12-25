package com.localcam.viewer.security

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * Enforces the "LAN only" rule: every outgoing connection (RTSP, ONVIF, DVRIP, scans)
 * must resolve to a private / link-local address. Anything public (e.g. a vendor cloud) is refused.
 * Must be called off the main thread (may perform a local DNS lookup for hostnames).
 */
object LanGuard {
    class NotLanException(message: String) : SecurityException(message)

    fun isLanAddress(addr: InetAddress): Boolean {
        if (addr.isSiteLocalAddress || addr.isLinkLocalAddress || addr.isLoopbackAddress) return true
        // Note: 100.64.0.0/10 (CGNAT) and all public IPv4 are NOT treated as LAN on purpose.
        if (addr is Inet4Address) return false
        if (addr is Inet6Address) {
            val first = addr.address[0].toInt() and 0xFE
            return first == 0xFC // fc00::/7 unique-local
        }
        return false
    }

    fun resolveLan(host: String): InetAddress {
        val h = host.trim().removePrefix("[").removeSuffix("]")
        if (h.isEmpty()) throw NotLanException("لم يتم تحديد عنوان الكاميرا")
        val all = InetAddress.getAllByName(h)
        return all.firstOrNull { it is Inet4Address && isLanAddress(it) }
            ?: all.firstOrNull { isLanAddress(it) }
            ?: throw NotLanException("العنوان $h ليس ضمن الشبكة المحلية — تم رفض الاتصال (لا اتصالات سحابية)")
    }

    fun requireLanUrl(url: String): InetAddress {
        val host = try {
            URI(url).host
        } catch (e: Exception) {
            null
        } ?: Regex("^[a-zA-Z]+://(?:[^@/]*@)?([^:/?]+)").find(url)?.groupValues?.get(1)
        ?: throw NotLanException("رابط غير صالح")
        return resolveLan(host)
    }
}
