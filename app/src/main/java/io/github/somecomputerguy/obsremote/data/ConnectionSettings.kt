package io.github.somecomputerguy.obsremote.data

import java.util.Locale

data class ConnectionSettings(
    val url: String,
    val password: String,
    val passwordUnreadable: Boolean = false,
) {
    override fun toString(): String {
        val sep = url.indexOf("://")
        val scheme = if (sep > 0) url.substring(0, sep).lowercase(Locale.ROOT) else ""
        val authority = if (sep >= 0) url.substring(sep + 3).takeWhile { it != '/' && it != '?' && it != '#' && it != '\\' && it != ';' }.substringAfterLast('@') else ""
        val normalized = if ((scheme == "ws" || scheme == "wss") && authority.isNotEmpty()) runCatching { ObsUrl.normalize("$scheme://$authority") }.getOrNull() else null
        val shown = normalized?.let {
            val nsep = it.indexOf("://")
            if (nsep < 0) "***" else {
                val auth = it.substring(nsep + 3).takeWhile { c -> c != '/' && c != '?' && c != '#' && c != '\\' && c != ';' }.substringAfterLast('@')
                if (auth.isEmpty()) "***" else it.substring(0, nsep + 3) + auth
            }
        } ?: "***"
        return "ConnectionSettings(url=$shown, password=***, passwordUnreadable=$passwordUnreadable)"
    }
}
