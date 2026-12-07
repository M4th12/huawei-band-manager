package it.huaweiband.manager.huawei

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object HuaweiCrypto {
    private val secureRandom = SecureRandom()
    private const val BASE64_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun sha256Hex(input: String): String =
        bytesToHex(sha256Bytes(input.toByteArray(StandardCharsets.UTF_8)))

    fun sha256Bytes(input: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(input)

    fun base64(input: String): String =
        base64Bytes(input.toByteArray(StandardCharsets.UTF_8))

    fun base64Bytes(bytes: ByteArray): String {
        val sb = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            val triplet = (b0 shl 16) or (b1 shl 8) or b2

            sb.append(BASE64_ALPHABET[(triplet ushr 18) and 0x3F])
            sb.append(BASE64_ALPHABET[(triplet ushr 12) and 0x3F])
            sb.append(if (i + 1 < bytes.size) BASE64_ALPHABET[(triplet ushr 6) and 0x3F] else '=')
            sb.append(if (i + 2 < bytes.size) BASE64_ALPHABET[triplet and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    /**
     * Standard Huawei HiLink password_type=4 encoding:
     * base64(sha256_hex(username + base64(sha256_hex(password)) + token))
     */
    fun encodePasswordType4(username: String, password: String, token: String): String {
        val pwdHashBase64 = base64(sha256Hex(password))
        val combined = username + pwdHashBase64 + token
        return base64(sha256Hex(combined))
    }

    fun generateClientNonce(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return bytesToHex(bytes)
    }

    /**
     * Huawei HiLink SCRAM-SHA256 client proof for newer 4G+/5G CPE routers (/api/user/challenge_login).
     */
    fun computeScramClientProof(
        password: String,
        saltHex: String,
        iterations: Int,
        firstNonce: String,
        serverNonce: String
    ): String {
        val saltBytes = hexToBytes(saltHex)
        val spec = PBEKeySpec(password.toCharArray(), saltBytes, iterations, 256)
        val saltedPassword = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded

        // Huawei firmware uses CryptoJS.HmacSHA256(saltedPassword, "Client Key") and
        // CryptoJS.HmacSHA256(storedKey, authMessage), where CryptoJS takes (message, key) —
        // swapping key and message relative to RFC 5802.
        val clientKey = hmacSha256(
            key = "Client Key".toByteArray(StandardCharsets.UTF_8),
            data = saltedPassword
        )
        val storedKey = sha256Bytes(clientKey)
        val authMessage = "$firstNonce,$serverNonce,$serverNonce".toByteArray(StandardCharsets.UTF_8)
        val clientSignature = hmacSha256(key = authMessage, data = storedKey)

        val proof = ByteArray(clientKey.size)
        for (i in clientKey.indices) {
            proof[i] = (clientKey[i].toInt() xor clientSignature[i].toInt()).toByte()
        }
        return bytesToHex(proof)
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun bytesToHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "Invalid hex length" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}
