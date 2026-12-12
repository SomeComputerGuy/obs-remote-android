package io.github.somecomputerguy.obsremote.data

import java.util.Base64

internal fun mergeSceneOrder(savedOrder: List<String>, obsScenes: List<String>): List<String> =
    savedOrder.filter { it in obsScenes.toSet() }.distinct() +
        obsScenes.filter { it !in savedOrder.toSet() }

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

internal fun normalizeServerKey(url: String): String = ObsUrl.normalize(url) ?: url

internal fun sceneOrderKey(serverUrl: String): String = "scene_order:" + normalizeServerKey(serverUrl)
