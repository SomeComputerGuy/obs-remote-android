package io.github.somecomputerguy.obsremote.data

import java.util.Base64
import java.util.Locale

internal fun mergeSceneOrder(savedOrder: List<String>, obsScenes: List<String>): List<String> {
    val obsSet = obsScenes.toSet()
    val savedSet = savedOrder.toSet()
    return savedOrder.filter { it in obsSet }.distinct() + obsScenes.filter { it !in savedSet }
}

internal fun encodeSceneOrder(order: List<String>): String =
    order.joinToString("\n") { Base64.getEncoder().encodeToString(it.toByteArray(Charsets.UTF_8)) }

internal fun decodeSceneOrder(stored: String?): List<String> {
    if (stored.isNullOrBlank()) return emptyList()
    val decoder = Base64.getDecoder()
    return stored.split("\n").mapNotNull { segment ->
        if (segment.isEmpty()) null
        else try {
            String(decoder.decode(segment), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }
}

internal const val SCENE_ORDER_PREFIX = "scene_order:"

internal fun normalizeServerKey(url: String): String {
    val base = ObsUrl.normalize(url) ?: url.trim()
    val schemeEnd = base.indexOf("://")
    val scheme = if (schemeEnd >= 0) base.substring(0, schemeEnd).lowercase(Locale.ROOT) else ""
    val rest = if (schemeEnd >= 0) base.substring(schemeEnd + 3) else base
    val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
    var authority = rest.substring(0, authorityEnd).substringAfterLast('@')
    val defaultPort = when (scheme) {
        "ws" -> ":4455"
        "wss" -> ":443"
        else -> ""
    }
    if (defaultPort.isNotEmpty()) authority = authority.removeSuffix(defaultPort)
    val path = rest.substring(authorityEnd).substringBefore('?').substringBefore('#')
    val keptPath = if (path == "/") "" else path
    return if (scheme.isNotEmpty()) scheme + "://" + authority + keptPath else authority + keptPath
}

internal fun legacyNormalizeServerKey(url: String): String {
    val normalized = ObsUrl.normalize(url) ?: return url
    val schemeEnd = normalized.indexOf("://")
    if (schemeEnd < 0) return normalized
    val scheme = normalized.substring(0, schemeEnd)
    val defaultPort = when (scheme) {
        "ws" -> ":4455"
        "wss" -> ":443"
        else -> return normalized
    }
    val rest = normalized.substring(schemeEnd + 3)
    val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' }.let { if (it < 0) rest.length else it }
    val authority = rest.substring(0, authorityEnd).removeSuffix(defaultPort)
    val remainder = rest.substring(authorityEnd)
    val path = if (remainder.startsWith("/")) remainder.substringBefore("?") else ""
    val keptRemainder = if (path == "/") remainder.substring(1) else remainder
    return scheme + "://" + authority + keptRemainder
}

internal fun sceneOrderKey(serverUrl: String): String = SCENE_ORDER_PREFIX + normalizeServerKey(serverUrl)

internal fun legacySceneOrderKey(serverUrl: String): String = SCENE_ORDER_PREFIX + legacyNormalizeServerKey(serverUrl)
