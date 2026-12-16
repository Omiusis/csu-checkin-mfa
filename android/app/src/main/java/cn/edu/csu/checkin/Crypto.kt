package cn.edu.csu.checkin

import android.util.Base64
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 与仓库 crypto_utils.py 逐字节对齐的实现。
 *
 * - AES-128-CBC：key = pwdEncryptSalt[:16].ljust(16, '\0')，iv = 16 位随机（_AES_CHARS），
 *   明文 = 64 位随机字母数字 + 密码，PKCS7，Base64。
 * - DES-ECB：key = casual[:8].ljust(8, '\0')，JSON 紧凑序列化（UTF-8，不转义中文），
 *   PKCS7，输出小写 hex。
 */
object Crypto {

    private const val AES_CHARS = "ABCDEFGHJKMNPQRSTWXYZabcdefhijkmnprstwxyz2345678"
    private const val ALNUM = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private val rnd = SecureRandom()

    fun randomString(n: Int, alphabet: String = ALNUM): String {
        val sb = StringBuilder(n)
        for (i in 0 until n) sb.append(alphabet[rnd.nextInt(alphabet.length)])
        return sb.toString()
    }

    private fun keyPad(src: String, len: Int): ByteArray {
        val out = ByteArray(len)
        val bytes = src.toByteArray(Charsets.UTF_8)
        System.arraycopy(bytes, 0, out, 0, minOf(len, bytes.size))
        return out
    }

    /** 加密 CAS 登录密码。 */
    fun encryptCasPassword(password: String, salt: String): String {
        val key = keyPad(salt, 16)
        val iv = randomString(16, AES_CHARS).toByteArray(Charsets.UTF_8)
        val plain = (randomString(64) + password).toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return Base64.encodeToString(cipher.doFinal(plain), Base64.NO_WRAP)
    }

    /** DES-ECB 加密请求体，返回小写 hex。 */
    fun desEncrypt(json: String, casual: String): String {
        val key = keyPad(casual, 8)
        val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "DES"))
        val out = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(out.size * 2)
        for (b in out) {
            val v = b.toInt() and 0xFF
            sb.append(Character.forDigit(v shr 4, 16))
            sb.append(Character.forDigit(v and 0x0F, 16))
        }
        return sb.toString()
    }

    // ---------- JWT ----------

    private fun b64Url(seg: String): ByteArray {
        var s = seg.replace('-', '+').replace('_', '/')
        val pad = (4 - s.length % 4) % 4
        if (pad > 0) s += "=".repeat(pad)
        return Base64.decode(s, Base64.NO_WRAP)
    }

    fun jwtPayload(token: String?): JSONObject? {
        if (token.isNullOrBlank()) return null
        return try {
            val parts = token.split(".")
            if (parts.size < 2) null else JSONObject(String(b64Url(parts[1]), Charsets.UTF_8))
        } catch (e: Exception) {
            null
        }
    }

    /** token 的 exp（Unix 秒）；无法解析时返回 0。 */
    fun jwtExp(token: String?): Long = try {
        jwtPayload(token)?.optLong("exp", 0L) ?: 0L
    } catch (e: Exception) {
        0L
    }

    /**
     * 从业务 token 里取 API 请求体 DES 密钥。
     * user_info 可能是对象，也可能是被二次序列化的字符串，两种都处理。
     */
    fun jwtUserToken(token: String?): String? {
        val payload = jwtPayload(token) ?: return null
        var ui = payload.opt("user_info")
        if (ui is String) {
            ui = try {
                JSONObject(ui)
            } catch (e: Exception) {
                null
            }
        }
        val obj = ui as? JSONObject ?: return null
        val v = obj.optString("userToken", "")
        return v.ifBlank { null }
    }
}
