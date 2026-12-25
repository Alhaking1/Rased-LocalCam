package com.localcam.viewer.net

/** Tiny namespace-agnostic XML helpers, sufficient for ONVIF SOAP responses. */
object SoapXml {
    private const val P = "(?:[A-Za-z0-9_\\-]+:)?"

    fun text(xml: String, name: String): String? = texts(xml, name).firstOrNull()

    fun texts(xml: String, name: String): List<String> =
        Regex("<$P$name(?:\\s[^>]*)?>([^<]*)</$P$name>").findAll(xml)
            .map { unescape(it.groupValues[1].trim()) }.toList()

    fun section(xml: String, name: String): String? =
        Regex("<$P$name(?:\\s[^>]*)?>(.*?)</$P$name>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.get(1)

    fun attrs(xml: String, element: String, attr: String): List<String> =
        Regex("<$P$element\\s[^>]*?\\b$attr=\"([^\"]*)\"").findAll(xml)
            .map { unescape(it.groupValues[1]) }.toList()

    fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")
}
