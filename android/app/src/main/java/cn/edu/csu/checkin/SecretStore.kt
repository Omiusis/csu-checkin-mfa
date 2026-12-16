package cn.edu.csu.checkin

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 敏感配置加密存储：Android Keystore AES-256-GCM，随机 IV，密文带版本前缀。
 * 旧版本明文键在首次读取或 migrateAll() 时迁移；迁移失败绝不降级写成明文。
 */
internal class SecretStore(
    context: Context,
    private val sp: SharedPreferences,
) {
    private val app = context.applicationContext

    @Volatile
    private var cachedKey: SecretKey? = null

    fun migrateAll() {
        for (name in PLAIN_KEYS) {
            if (sp.contains(name)) runCatching { get(name) }
        }
    }

    fun get(name: String): String? {
        val encrypted = sp.getString(encKey(name), null)
        if (encrypted != null) {
            return runCatching { SecretCodec.decrypt(key(), encrypted) }
                .onFailure {
                    // 密钥失效（如系统清除了 Keystore）时丢弃无法解密的密文，让用户重新认证。
                    sp.edit().remove(encKey(name)).remove(name).commit()
                }
                .getOrNull()
        }
        val legacy = sp.all[name] ?: return null
        val text = when (legacy) {
            is String -> legacy
            is Long -> if (name in DOUBLE_BITS_KEYS) Double.fromBits(legacy).toString() else legacy.toString()
            else -> legacy.toString()
        }
        return runCatching {
            put(name, text)
            sp.edit().remove(name).commit()
            text
        }.getOrElse { text }
    }

    fun put(name: String, value: String) {
        if (value.isEmpty()) {
            remove(name)
            return
        }
        val enc = SecretCodec.encrypt(key(), value)
        sp.edit().putString(encKey(name), enc).remove(name).apply()
    }

    fun remove(name: String) {
        sp.edit().remove(encKey(name)).remove(name).apply()
    }

    private fun encKey(name: String): String = "enc_v1_$name"

    private fun key(): SecretKey {
        cachedKey?.let { return it }
        synchronized(this) {
            cachedKey?.let { return it }
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
            if (existing != null) {
                cachedKey = existing
                return existing
            }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            generator.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            val generated = generator.generateKey()
            cachedKey = generated
            return generated
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "csu_checkin_secret_v1"
        private val PLAIN_KEYS = setOf(
            "username", "password", "token", "casual", "name", "device",
            "lng", "lat", "center_lng", "center_lat",
        )
        private val DOUBLE_BITS_KEYS = setOf("lng", "lat", "center_lng", "center_lat")
    }
}

/** 便于 JVM 单测的 AES-GCM 编解码器；生产密钥由 Android Keystore 提供且不可导出。 */
internal object SecretCodec {
    private const val PREFIX = "v1:"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    fun encrypt(key: SecretKey, plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        // AndroidKeyStore 密钥默认 setRandomizedEncryptionRequired(true)：
        // 加密时必须让 Keystore 自己生成 IV，传入 GCMParameterSpec 会抛
        // "Caller-provided IV not permitted"。软件 JCE 不生成 IV 时再自行生成。
        var iv: ByteArray? = null
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key)
            iv = cipher.iv
        } catch (_: GeneralSecurityException) {
            // 下面的回退只用于不支持无参数 init 的软件 provider；AndroidKeyStore 不会走到这里。
        }
        if (iv == null) {
            iv = ByteArray(IV_BYTES).also { SecureRandom().nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        }
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val enc = Base64.getEncoder()
        return PREFIX + enc.encodeToString(iv) + "." + enc.encodeToString(ct)
    }

    fun decrypt(key: SecretKey, payload: String): String {
        require(payload.startsWith(PREFIX)) { "未知密文版本" }
        val parts = payload.removePrefix(PREFIX).split('.')
        require(parts.size == 2) { "密文格式错误" }
        val dec = Base64.getDecoder()
        val iv = dec.decode(parts[0])
        val ct = dec.decode(parts[1])
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }
}
