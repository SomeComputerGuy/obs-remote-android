package io.github.somecomputerguy.obsremote.data

data class ConnectionSettings(
    val url: String,
    val password: String,
    val passwordUnreadable: Boolean = false,
) {
    override fun toString(): String =
        "ConnectionSettings(url=$url, password=***, passwordUnreadable=$passwordUnreadable)"
}
