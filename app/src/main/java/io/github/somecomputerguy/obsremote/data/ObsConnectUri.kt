package io.github.somecomputerguy.obsremote.data
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.*
object ObsConnectUri {
    fun parse(text: String): ConnectionSettings? {
        val t = text.trim()
        if (t.isEmpty() || t.any { it.isWhitespace() || it.isISOControl() }) return null
        val sep = t.indexOf("://")
        if (sep <= 0 || !t.substring(0, sep).equals("obsws", ignoreCase = true)) return null
        val rest = t.substring(sep + 3)
        if (rest.isEmpty() || '?' in rest || '#' in rest) return null
        val slash = rest.indexOf('/')
        val authority = if (slash >= 0) rest.substring(0, slash) else rest
        val path = if (slash >= 0) rest.substring(slash + 1) else null
        if (authority.isEmpty() || '@' in authority || '%' in authority || (path != null && '/' in path)) return null
        val portText = if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close < 0 || !authority.substring(close + 1).startsWith(":")) return null
            authority.substring(close + 2)
        } else {
            if (':' !in authority) return null
            val host = authority.substringBeforeLast(':')
            if (host.isEmpty() || '[' in host || ']' in host) return null
            authority.substringAfterLast(':')
        }
        val port = portText.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        val bracketed = if (!authority.startsWith("[") && authority.substringBeforeLast(':').contains(':')) "[${authority.substringBeforeLast(':')}]:${authority.substringAfterLast(':')}" else authority
        val url = ObsUrl.normalize("ws://$bracketed") ?: return null
        val password = if (path.isNullOrEmpty()) "" else percentDecode(path) ?: return null
        return ConnectionSettings(url = url, password = password)
    }
    private fun percentDecode(s: String): String? {
        val out = ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%') {
                if (i + 2 >= s.length) return null
                val hi = hexVal(s[i + 1]) ?: return null
                val lo = hexVal(s[i + 2]) ?: return null
                out.write(hi * 16 + lo); i += 3
            } else {
                val cp = s.codePointAt(i)
                if (cp in 0xD800..0xDFFF) return null
                out.write(String(Character.toChars(cp)).toByteArray(StandardCharsets.UTF_8))
                i += Character.charCount(cp)
            }
        }
        return try { StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(out.toByteArray())).toString() } catch (e: Exception) { null }
    }
    private fun hexVal(c: Char): Int? = when (c) { in '0'..'9' -> c - '0'; in 'a'..'f' -> c - 'a' + 10; in 'A'..'F' -> c - 'A' + 10; else -> null }
}
