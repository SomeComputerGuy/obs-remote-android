package io.github.somecomputerguy.obsremote.data

data class ConnectionSettings(
    val url: String,
    val password: String,
    val passwordUnreadable: Boolean = false,
) {
    override fun toString(): String {
        val sep = url.indexOf("://")
        val authority = if (sep >= 0) url.substring(sep + 3).takeWhile { it != '/' && it != '?' && it != '#' }.substringAfterLast('@') else ""
        val shown = if (sep > 0 && authority.isNotEmpty()) "${url.substring(0, sep)}://$authority" else "***"
        return "ConnectionSettings(url=$shown, password=***, passwordUnreadable=$passwordUnreadable)"
    }
}
