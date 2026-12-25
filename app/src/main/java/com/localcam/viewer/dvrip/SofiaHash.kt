package com.localcam.viewer.dvrip

import java.security.MessageDigest

/** Xiongmai "Sofia" password hash used by the DVRIP login (8 chars derived from MD5). */
object SofiaHash {
    fun hash(password: String): String {
        val d = MessageDigest.getInstance("MD5").digest(password.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(8)
        for (i in 0 until 8) {
            val n = ((d[2 * i].toInt() and 0xFF) + (d[2 * i + 1].toInt() and 0xFF)) % 62
            sb.append(
                when {
                    n < 10 -> '0' + n
                    n < 36 -> 'A' + (n - 10)
                    else -> 'a' + (n - 36)
                }
            )
        }
        return sb.toString()
    }
}
