package cn.edu.csu.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class SecretStoreTest {

    private fun key(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test fun encryptsAndDecryptsRoundTrip() {
        val k = key()
        val plain = "password-中文-123"
        val enc = SecretCodec.encrypt(k, plain)
        assertTrue(enc.startsWith("v1:"))
        assertNotEquals(plain, enc)
        assertEquals(plain, SecretCodec.decrypt(k, enc))
    }

    @Test fun randomIvMakesCiphertextDifferent() {
        val k = key()
        assertNotEquals(SecretCodec.encrypt(k, "same"), SecretCodec.encrypt(k, "same"))
    }

    @Test fun rejectsTamperedCiphertext() {
        val k = key()
        val enc = SecretCodec.encrypt(k, "secret")
        val tampered = enc.dropLast(1) + if (enc.last() == 'A') 'B' else 'A'
        var failed = false
        try {
            SecretCodec.decrypt(k, tampered)
        } catch (e: Exception) {
            failed = true
        }
        assertTrue(failed)
    }
}
