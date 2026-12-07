package it.huaweiband.manager.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HuaweiCryptoTest {

    @Test
    fun encodePasswordType4_matchesHuaweiSpec() {
        val encoded = HuaweiCrypto.encodePasswordType4("admin", "secret", "tok123")
        // Expected: base64(sha256hex("admin" + base64(sha256hex("secret")) + "tok123"))
        val inner = HuaweiCrypto.base64(HuaweiCrypto.sha256Hex("secret"))
        val expected = HuaweiCrypto.base64(HuaweiCrypto.sha256Hex("admin${inner}tok123"))
        assertEquals(expected, encoded)
        assertTrue(encoded.isNotEmpty())
    }

    @Test
    fun scramClientProof_produces64CharHex() {
        val proof = HuaweiCrypto.computeScramClientProof(
            password = "myRouterPassword",
            saltHex = "0102030405060708090a0b0c0d0e0f10",
            iterations = 100,
            firstNonce = "a".repeat(64),
            serverNonce = "b".repeat(64)
        )
        assertEquals(
            "6b240c918ec6c7025f460f104e28dcad91794caa5c3449b3daf031403757b230",
            proof
        )
    }
}
