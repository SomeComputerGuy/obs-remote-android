package io.github.somecomputerguy.obsremote.obs

import java.security.MessageDigest
import java.util.Base64

internal fun authResponse(password: String, salt: String, challenge: String): String {
    val secret = sha256Base64(password + salt)
    return sha256Base64(secret + challenge)
}

private fun sha256Base64(input: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
    return Base64.getEncoder().encodeToString(digest)
}
