package io.github.somecomputerguy.obsremote.obs

import org.junit.Assert.assertEquals
import org.junit.Test

class AuthTest {
    @Test
    fun authVectorMatchesIndependentPython() {
        // Vector from python3 hashlib.sha256: base64(sha256(password+salt)), then base64(sha256(secret+challenge)).
        assertEquals(
            "dcZqJ2YGSFz3S+FGqE35p+YQicfUQd4MxuGZgkBqz+w=",
            authResponse("testpassword", "mysalt123=", "mychallenge456="),
        )
    }

    @Test
    fun authVectorMatchesProtocolDocInputs() {
        assertEquals(
            "1Ct943GAT+6YQUUX47Ia/ncufilbe6+oD6lY+5kaCu4=",
            authResponse(
                "supersecretpassword",
                "lM1GncleQOaCu9lT1yeUZhFYnqhsLLP1G5lAGo3ixaI=",
                "+IxH4CnCiqpX1rM9scsNynZzbOe4KhDeYcTNS3PDaeY=",
            ),
        )
    }
}
