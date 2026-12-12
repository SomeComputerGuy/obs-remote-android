package io.github.somecomputerguy.obsremote.data
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.AEADBadTagException
class SettingsStoreTest {
    @Test fun badKeyChain() {
        assertTrue(isBadKeyError(InvalidKeyException("x")))
        assertTrue(isBadKeyError(ProviderException("x", InvalidKeyException("y"))))
        assertTrue(isBadKeyError(ProviderException("x")))
        assertTrue(isBadKeyError(KeyStoreException("x")))
        assertTrue(isBadKeyError(RuntimeException(KeyStoreException("x"))))
        assertTrue(isBadKeyError(RuntimeException(InvalidKeyException("x"))))
        assertFalse(isBadKeyError(IllegalStateException("x")))
        assertFalse(isBadKeyError(RuntimeException("x", IllegalArgumentException())))
    }
    @Test fun transientKeystoreError() {
        assertTrue(isTransientKeystoreError(KeyStoreException("x")))
        assertTrue(isTransientKeystoreError(ProviderException("x")))
        assertTrue(isTransientKeystoreError(RuntimeException(KeyStoreException("x"))))
        assertFalse(isTransientKeystoreError(ProviderException("x", InvalidKeyException("y"))))
        assertFalse(isTransientKeystoreError(AEADBadTagException("x")))
        assertFalse(isTransientKeystoreError(IllegalArgumentException("x")))
        assertFalse(isTransientKeystoreError(IllegalStateException("no keystore key")))
    }
}
