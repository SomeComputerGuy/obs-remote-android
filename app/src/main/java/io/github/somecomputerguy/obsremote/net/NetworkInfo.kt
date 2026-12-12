package io.github.somecomputerguy.obsremote.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.util.Locale

enum class PhoneConnectionType { WIFI, MOBILE, NONE }

data class PhoneNetwork(
    val type: PhoneConnectionType = PhoneConnectionType.NONE,
    val ipv4: String? = null,
    val prefixLength: Int? = null,
)

fun parseIpv4(value: String): Long? {
    val parts = value.split('.')
    if (parts.size != 4) return null
    var packed = 0L
    for (part in parts) {
        if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
        if (part.length > 1 && part[0] == '0') return null
        val octet = part.toInt()
        if (octet > 255) return null
        packed = (packed shl 8) or octet.toLong()
    }
    return packed
}

fun isPrivateIpv4(value: String): Boolean {
    val packed = parseIpv4(value) ?: return false
    val first = (packed shr 24) and 0xFF
    val second = (packed shr 16) and 0xFF
    return first == 10L || (first == 172L && second in 16..31) || (first == 192L && second == 168L)
}

fun obsHost(urlOrHost: String): String? {
    val trimmed = urlOrHost.trim()
    if (trimmed.isEmpty()) return null
    val schemeEnd = trimmed.indexOf("://")
    val authority = (if (schemeEnd >= 0) trimmed.substring(schemeEnd + 3) else trimmed)
        .takeWhile { it != '/' && it != '?' && it != '#' && it != '\\' }
        .substringAfterLast('@')
    if (authority.isEmpty()) return null
    if (authority.startsWith("[")) {
        val close = authority.indexOf(']')
        return if (close > 1) authority.substring(1, close) else null
    }
    return authority.substringBefore(':').takeIf { it.isNotEmpty() }
}

fun isDifferentNetwork(phoneIpv4: String?, phonePrefixLength: Int?, obsUrlOrHost: String?): Boolean {
    if (phoneIpv4 == null || obsUrlOrHost == null) return false
    val scheme = obsUrlOrHost.trim().substringBefore("://", "").lowercase(Locale.ROOT)
    if (scheme == "wss") return false
    if (!isPrivateIpv4(phoneIpv4)) return false
    val host = obsHost(obsUrlOrHost) ?: return false
    if (!isPrivateIpv4(host)) return false
    val phone = parseIpv4(phoneIpv4) ?: return false
    val obs = parseIpv4(host) ?: return false
    val prefix = phonePrefixLength?.takeIf { it in 1..32 } ?: 24
    val mask = if (prefix == 32) 0xFFFF_FFFFL else (0xFFFF_FFFFL shl (32 - prefix)) and 0xFFFF_FFFFL
    return (phone and mask) != (obs and mask)
}

fun normalizeSsid(raw: String?): String? {
    var value = raw?.trim() ?: return null
    if (value.length >= 2 && value.first() == '"' && value.last() == '"') value = value.substring(1, value.length - 1).trim()
    if (value.isEmpty() || value.equals("<unknown ssid>", ignoreCase = true)) return null
    return value
}

fun isLocationEnabled(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val manager = context.getSystemService(android.location.LocationManager::class.java)
        return manager?.isLocationEnabled == true
    }
    @Suppress("DEPRECATION")
    return Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_OFF) != Settings.Secure.LOCATION_MODE_OFF
}

fun readWifiSsid(context: Context): String? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = manager.activeNetwork ?: return null
        val info = manager.getNetworkCapabilities(network)?.transportInfo as? WifiInfo ?: return null
        return normalizeSsid(info.ssid)
    }
    @Suppress("DEPRECATION")
    val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return null
    @Suppress("DEPRECATION")
    return normalizeSsid(wifi.connectionInfo?.ssid)
}

class PhoneNetworkObserver(context: Context) {
    private val appContext = context.applicationContext
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
    private val _state = MutableStateFlow(readCurrent())
    val state: StateFlow<PhoneNetwork> = _state.asStateFlow()
    private var registered = false
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { refresh() }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { refresh() }
        override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) { refresh() }
        override fun onLost(network: Network) { refresh() }
    }

    fun start() {
        if (registered || connectivity == null) return
        _state.value = readCurrent()
        runCatching { connectivity.registerDefaultNetworkCallback(callback) }.onSuccess { registered = true }
    }

    fun stop() {
        if (!registered) return
        registered = false
        runCatching { connectivity?.unregisterNetworkCallback(callback) }
    }

    private fun refresh() { _state.value = readCurrent() }

    private fun readCurrent(): PhoneNetwork {
        val manager = connectivity ?: return PhoneNetwork()
        val network = manager.activeNetwork ?: return PhoneNetwork()
        val caps = manager.getNetworkCapabilities(network) ?: return PhoneNetwork()
        val type = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> PhoneConnectionType.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> PhoneConnectionType.MOBILE
            else -> PhoneConnectionType.NONE
        }
        if (type == PhoneConnectionType.NONE) return PhoneNetwork()
        val link = manager.getLinkProperties(network)?.linkAddresses?.firstOrNull { it.address is Inet4Address }
        return PhoneNetwork(type, link?.address?.hostAddress, link?.prefixLength)
    }
}
