package cn.edu.csu.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CryptoTest {

    /**
     * 与仓库 Python 侧 `des_encrypt` 对齐的向量：
     * key = casual[:8].ljust(8, '\0')，DES/ECB/PKCS5，输出小写 hex。
     * 参考值用 docs/04-协议笔记.md 里记录的 Python 实现算出。
     */
    @Test
    fun desEncrypt_matchesPythonVectors() {
        assertEquals("ca376193fb1affcd", Crypto.desEncrypt("{}", "abcdefgh"))
        assertEquals("d1922be5a1adbcda", Crypto.desEncrypt("{\"a\":1}", "abcdefgh"))
    }

    @Test
    fun desEncrypt_truncatesKeyToEightChars() {
        // casual 是 16 位随机串，只有前 8 位参与密钥
        assertEquals(
            Crypto.desEncrypt("{\"a\":1}", "abcdefgh"),
            Crypto.desEncrypt("{\"a\":1}", "abcdefghZZZZZZZZ")
        )
    }

    @Test
    fun desEncrypt_keyShorterThanEightIsZeroPadded() {
        assertNotEquals(
            Crypto.desEncrypt("{\"a\":1}", "abc"),
            Crypto.desEncrypt("{\"a\":1}", "abcd")
        )
        // 不抛异常即可，长度仍是 8 的倍数（hex 长度 16 * 块数 * ...）
        assertEquals(16, Crypto.desEncrypt("{}", "a").length)
    }

    @Test
    fun desEncrypt_outputIsLowercaseHexAndBlockAligned() {
        val out = Crypto.desEncrypt("{\"paramsData\":{\"dklb\":\"PA\"}}", "Kj3f9Qm2")
        assertTrue("不是 hex：$out", out.matches(Regex("[0-9a-f]+")))
        assertEquals(0, out.length % 16)
        // 同样输入多次结果一致（ECB 无随机）
        assertEquals(out, Crypto.desEncrypt("{\"paramsData\":{\"dklb\":\"PA\"}}", "Kj3f9Qm2"))
    }

    @Test
    fun randomString_hasRequestedLength() {
        assertEquals(16, Crypto.randomString(16).length)
        assertTrue(Crypto.randomString(32).matches(Regex("[A-Za-z0-9]{32}")))
    }
}
