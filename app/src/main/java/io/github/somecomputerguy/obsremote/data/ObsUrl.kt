package io.github.somecomputerguy.obsremote.data

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

object ObsUrl {
    private const val DEFAULT_WS_PORT = 4455

    fun normalize(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if ("://" in trimmed) trimmed else "ws://$trimmed"
        val uri = try {
            URI(withScheme)
        } catch (e: URISyntaxException) {
            return null
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "ws" && scheme != "wss") return null
        if (uri.rawUserInfo != null) return null
        uri.host?.takeIf { it.isNotEmpty() } ?: return null
        val port = uri.port
        if (port != -1 && port !in 1..65535) return null

        val authority = uri.rawAuthority ?: return null
        val hostPart = if (authority.startsWith("[")) {
            authority.substringBefore(']') + "]"
        } else {
            authority.substringBefore(':')
        }
        if (hostPart.isEmpty()) return null

        val effectivePort = when {
            port != -1 -> port
            scheme == "ws" -> DEFAULT_WS_PORT
            else -> null
        }
        return buildString {
            append(scheme).append("://").append(hostPart)
            if (effectivePort != null) append(':').append(effectivePort)
            append(uri.rawPath.orEmpty())
            uri.rawQuery?.let { append('?').append(it) }
        }
    }
}
