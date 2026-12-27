package chat.api.manyi.com.core.security

import android.content.Context
import android.content.Intent
import android.app.KeyguardManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * API Key 加密存储（Android Keystore）
 * Key 不落地明文，由系统密钥库保护
 */
class ApiKeyVault(context: Context) {

    private val prefs = context.getSharedPreferences("chatsuper_vault", Context.MODE_PRIVATE)

    companion object {
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "chatsuper_api_key"
        private const val GCM_TAG = 128
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    /** 保存 API Key（加密） */
    fun put(ref: String, plain: String) {
        if (plain.isBlank()) {
            prefs.edit().remove(ref).apply()
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val packed = Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(enc, Base64.NO_WRAP)
        prefs.edit().putString(ref, packed).apply()
    }

    /** 读取 API Key */
    fun get(ref: String): String {
        val packed = prefs.getString(ref, null) ?: return ""
        return runCatching {
            val parts = packed.split(":")
            if (parts.size != 2) return ""
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val enc = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG, iv))
            String(cipher.doFinal(enc), Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun remove(ref: String) = prefs.edit().remove(ref).apply()

    fun clearAll() = prefs.edit().clear().apply()

    /**
     * 列出所有已保存的引用名。
     *
     * 导出功能需要它：以前只能遍历「用户自定义配置」的 `apiKeyRef`，
     * 于是**内置预设的 Key（`key_deepseek` 这种）全部漏掉**，
     * 导出的备份在新机器上还原出来是「一堆没配 Key 的供应商」。
     *
     * @return 引用名列表（不含密文）
     */
    fun refs(): List<String> = runCatching {
        prefs.all.keys.toList()
    }.getOrDefault(emptyList())
}

/**
 * 锁屏验证门（功能 6 必需）
 * 导出含 API Key 的设置前，必须先通过系统锁屏验证
 */
object KeyguardGate {

    /** 设备是否设置了锁屏（PIN/密码/图案/生物） */
    fun isSecure(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) km.isDeviceSecure
        else km.isKeyguardSecure
    }

    /**
     * 构造验证 Intent
     * @return null 表示设备未设锁屏，调用方应拒绝操作
     */
    fun createIntent(context: Context, title: String, subtitle: String): Intent? {
        if (!isSecure(context)) return null
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        return km.createConfirmDeviceCredentialIntent(title, subtitle)
    }

    /** 拒绝原因 */
    fun refusalMessage(): String =
        "请先在系统设置中设置锁屏密码（PIN / 图案 / 密码）。\n导出包含 API 密钥的配置需要验证身份。"
}
