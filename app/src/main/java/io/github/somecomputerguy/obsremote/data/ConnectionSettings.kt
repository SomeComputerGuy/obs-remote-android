package io.github.somecomputerguy.obsremote.data

data class ConnectionSettings(val url: String, val password: String) {
    override fun toString(): String = "ConnectionSettings(url=$url, password=***)"
}
