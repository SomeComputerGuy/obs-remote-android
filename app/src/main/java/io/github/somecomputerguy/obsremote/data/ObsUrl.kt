package io.github.somecomputerguy.obsremote.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

object ObsUrl {
    private const val DEFAULT_WS_PORT = 4455

    fun normalize(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.any { it.isWhitespace() || it.isISOControl() } || '#' in trimmed) return null
        val withScheme = if ("://" in trimmed) trimmed else "ws://$trimmed"
        val scheme = withScheme.substringBefore("://").lowercase(Locale.ROOT)
        if (scheme != "ws" && scheme != "wss") return null
        val afterScheme = withScheme.substringAfter("://")
        if (afterScheme.startsWith('/')) return null
        val mapped = (if (scheme == "ws") "http://" else "https://") + afterScheme
        val url = mapped.toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if (url.host.isEmpty()) return null

        val authority = afterScheme.takeWhile { it != '/' && it != '?' && it != '#' }
        if ('\\' in authority || '%' in authority) return null
        if (authority.any { val t = Character.getType(it); t == Character.FORMAT.toInt() || t == Character.LINE_SEPARATOR.toInt() || t == Character.PARAGRAPH_SEPARATOR.toInt() || it == '⁄' || it == '∕' }) return null
        if ('@' in authority) return null
        val hostPort = authority.substringAfterLast('@')
        val mappedHost = url.host
        if (':' in mappedHost) {
            if (!hostPort.startsWith("[")) return null
            if (mappedHost.any { it in "/\\@?#%[]" || it.isWhitespace() || it.isISOControl() }) return null
        } else if (mappedHost.any { it in "/\\@:?#%[]" || it.isWhitespace() || it.isISOControl() }) return null
        if (hostPort.startsWith("[") && ']' !in hostPort) return null
        if (!hostPort.startsWith("[") && hostPort.count { it == ':' } > 1) return null
        if (hostPort.startsWith("[") && hostPort.substringAfter(']', "").let { it.isNotEmpty() && !it.startsWith(":") }) return null
        val portText = when {
            hostPort.startsWith("[") -> hostPort.substringAfter(']', "").removePrefix(":")
                .takeIf { hostPort.substringAfter(']', "").startsWith(":") }
            ':' in hostPort -> hostPort.substringAfterLast(':')
            else -> null
        }
        if (portText != null && (portText.isEmpty() || !portText.all { it in '0'..'9' } || (portText.toIntOrNull() ?: 0) !in 1..65535)) return null
        val hasExplicitPort = portText != null

        val effectivePort = when {
            hasExplicitPort -> url.port
            scheme == "ws" -> DEFAULT_WS_PORT
            else -> null
        }
        val host = if (':' in url.host) "[${url.host}]" else url.host
        val hasPath = afterScheme.length > authority.length && afterScheme[authority.length] == '/'
        return buildString {
            append(scheme).append("://").append(host)
            if (effectivePort != null) append(':').append(effectivePort)
            val path = url.encodedPath
            if (path != "/" || hasPath) append(path)
            url.encodedQuery?.let { append('?').append(it) }
        }
    }
}
