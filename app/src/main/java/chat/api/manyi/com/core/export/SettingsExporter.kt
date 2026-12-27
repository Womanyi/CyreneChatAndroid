package chat.api.manyi.com.core.export

import android.content.Context
import chat.api.manyi.com.core.auth.ChannelAccount
import chat.api.manyi.com.core.auth.ChannelManager
import chat.api.manyi.com.core.auth.ChannelVault
import chat.api.manyi.com.core.auth.Channels
import chat.api.manyi.com.core.model.*
import chat.api.manyi.com.core.security.ApiKeyVault
import chat.api.manyi.com.core.store.SettingsStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 完整应用数据导出
 *
 * ## 为什么是「整份导出」而不是「选几项」
 *
 * 备份的唯一目的是**换机后完整还原**。让用户勾选「要不要带密钥」
 * 只会产生「以为备份了、还原时才发现少了东西」这种事 ——
 * 而那一刻原始数据往往已经不在了。
 *
 * 所以这里默认全量：
 *   · 全部 API 密钥（内置预设 + 用户自定义，从 Vault 按 ref 枚举）
 *   · 第三方账号凭据（Loomy / Raccoon / Qoder … 每个账号一份完整凭据 JSON）
 *   · 账号元数据（昵称、启用状态、过期时间、限流标记）
 *   · 个性化设置（主题、字号、缩放、思考强度、网关…）
 *   · 会话记录、自定义模型、别名、文件夹、用量统计
 *   · 网关设置（含局域网开关与密钥）
 *
 * ## 加密策略
 *
 * 口令**可留空**：留空就直接导出明文 zip（用户自己承担存放风险）。
 * 填了就用 AES-256-GCM 加密每个敏感文件。
 *
 * 不强制口令的理由：这是**本地**备份，用户可能只是想导到电脑上存着。
 * 强制设密码的结果是很多人在密码框里随手敲一个，事后必然想不起来 ——
 * 那比明文更糟，因为数据看起来「有保护」其实只是被锁死了。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class SettingsExporter(private val context: Context) {

    companion object {
        const val AUTHOR = "ManYi（LuLu）"
        const val EMAIL = "womanyi2023@outlook.com"

        /** 备份格式版本。加字段时递增，导入侧据此判断能否读 */
        const val FORMAT_VERSION = 2
    }

    data class Options(
        /** 是否包含密钥与凭据（默认 true —— 完整备份） */
        val includeSecrets: Boolean = true,
        /** 口令，非空则敏感内容 AES-256 加密 */
        val password: String = "",
    )

    data class Result(
        val file: File,
        val encrypted: Boolean,
        val entryCount: Int,
        /** 简要统计，用于导完提示 */
        val summary: String = "",
        /**
         * 是否写进了公共目录（Download/Cyrene）。
         *
         * false 表示回落到了应用私有目录 —— 那时第三方文件管理器
         * 看不到文件，界面必须提示「用分享按钮导出」，否则用户
         * 会以为导出失败了。
         */
        val publicDir: Boolean = true,
    )

    /**
     * 执行导出。
     *
     * 调用前若 [Options.includeSecrets] 为 true，应当已通过锁屏验证
     * （见 DataActivity 的 KeyguardGate 流程）。
     */
    fun export(
        settings: SettingsStore,
        vault: ApiKeyVault,
        conversations: List<Conversation>,
        options: Options,
        /**
         * 账号元数据。为空则内部自己读 —— 保留这个重载是为了让
         * 调用方能传入快照（避免导出过程中账号列表被后台改动）。
         */
        accounts: List<ChannelAccount>? = null,
    ): Result {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        /**
         * 输出目录。
         *
         * ⚠️ **必须放公共目录**，不能只用 `getExternalFilesDir`。
         *
         * `Android/data/<包名>/files/` 在 Android 11+ 上被系统隔离了：
         * 第三方文件管理器（包括大多数自带「文件管理」）根本进不去，
         * 用户看到的就是「导出了但找不到文件」。
         *
         * 所以优先写 `Download/Cyrene/`（公共下载目录，任何文件管理器可见），
         * 失败才回落到私有目录 —— 至少还能通过「分享」按钮发出去。
         */
        val dir = publicExportDir()
        dir.mkdirs()
        val out = File(dir, "cyrene-backup-$stamp.zip")

        val encrypted = options.password.isNotBlank()
        var entries = 0

        // 先算好统计，manifest 与提示都要用
        val accountList = accounts ?: runCatching {
            ChannelManager(context).allAccounts()
        }.getOrDefault(emptyList())
        val keyRefs = if (options.includeSecrets) vault.refs() else emptyList()
        val channelVault = ChannelVault(context)

        ZipOutputStream(FileOutputStream(out)).use { zos ->

            /**
             * 写一个条目。敏感内容按口令决定是否加密。
             *
             * ⚠️ **这个名字必须叫 `write`，不能叫 `put`。**
             *
             * 踩过的坑：原来它叫 `put`，而下面每个 `JSONObject().apply { put(...) }`
             * 里的 `put` 会**优先解析到这个局部函数**（内层作用域比 JSONObject
             * 的成员优先），于是每个 JSON 字段都被当成一个 zip 条目写出去 ——
             * 最终 zip 里是一堆 `app` / `package` / `systemPrompt` 这样的散条目，
             * 而 `manifest.json` 之类反而只有零散内容。
             *
             * 改成 `write` 后，`apply { put(...) }` 才正确落到 JSONObject.put。
             */
            fun write(name: String, content: String, sensitive: Boolean = false) {
                val finalName = if (sensitive && encrypted) "$name.enc" else name
                val body = if (sensitive && encrypted) {
                    ExportCrypto.encrypt(content, options.password)
                } else {
                    content
                }
                zos.putNextEntry(ZipEntry(finalName))
                zos.write(body.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
                entries++
            }

            // ================= manifest =================
            write("manifest.json", JSONObject().apply {
                put("app", "DeepSeekxCyrene")
                put("package", context.packageName)
                put("formatVersion", FORMAT_VERSION)
                put("version", chat.api.manyi.com.App.VERSION_NAME)
                put("author", AUTHOR)
                put("email", EMAIL)
                put("exportedAt", System.currentTimeMillis())
                put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                put("android", android.os.Build.VERSION.RELEASE)
                put("encrypted", encrypted)
                put("containsSecrets", options.includeSecrets)
                // 统计
                put("counts", JSONObject().apply {
                    put("conversations", conversations.size)
                    put("apiKeys", keyRefs.size)
                    put("channelAccounts", accountList.size)
                    put("customModels", settings.loadProfiles().sumOf { it.models.size })
                })
            }.toString(2))

            // ================= 个性化设置 =================
            write("settings.json", JSONObject().apply {
                // 对话
                put("systemPrompt", settings.systemPrompt)
                put("temperature", settings.temperature)
                put("maxTokens", settings.maxTokens)
                put("contextLimit", settings.contextLimit)
                // 思考强度
                put("thinkingEnabled", settings.thinkingEnabled)
                put("thinkingEffort", settings.thinkingEffort)
                // 外观
                put("themeColor", settings.themeColor)
                put("themeMode", settings.themeMode)
                put("fontSize", settings.fontSize)
                put("uiScale", settings.uiScale)
                put("haptic", settings.haptic)
                put("showUsage", settings.showUsage)
                put("showCost", settings.showCost)
                put("showContext", settings.showContext)
                put("liveReasoning", settings.liveReasoning)
                // 语音
                put("speechRate", settings.speechRate)
                // 当前选择
                put("activePresetId", settings.activePresetId)
            }.toString(2))

            // ================= API 配置（不含 Key） =================
            val profilesArr = JSONArray()
            settings.loadProfiles().forEach { p ->
                profilesArr.put(JSONObject().apply {
                    put("id", p.id)
                    put("presetId", p.presetId)
                    put("displayName", p.displayName)
                    put("baseUrl", p.baseUrl)
                    put("sortOrder", p.sortOrder)
                    // ⚠️ 这里存的是**还原后要用的 ref**，不是 "exported:xxx" 占位。
                    // 早期版本写占位，导入后 Key 找不到 —— 因为 ref 变了。
                    put("apiKeyRef", p.apiKeyRef)
                    // 模型清单也一起带，否则自定义配置还原出来没有模型
                    put("models", JSONArray().apply {
                        p.models.forEach { m ->
                            put(JSONObject().apply {
                                put("id", m.id)
                                put("note", m.note)
                                put("contextWindow", m.contextWindow)
                                put("vision", m.vision)
                                put("kind", m.kind.name)
                                put("displayName", m.displayName)
                                put("priceFactor", m.priceFactor ?: JSONObject.NULL)
                                put("effortCount", m.effortCount)
                            })
                        }
                    })
                })
            }
            write("providers.json", profilesArr.toString(2))

            // ================= 自定义模型 / 别名 =================
            val aliasObj = JSONObject()
            settings.loadAliases().forEach { (k, v) -> aliasObj.put(k, v) }
            write("models.json", JSONObject().apply {
                put("alias", aliasObj)
                // 按预设 id 收集用户添加的自定义模型
                val custom = JSONObject()
                settings.loadProfiles().forEach { p ->
                    val list = settings.loadCustomModels(p.id)
                    if (list.isNotEmpty()) {
                        custom.put(p.id, JSONArray().apply {
                            list.forEach { m ->
                                put(JSONObject().apply {
                                    put("id", m.id)
                                    put("note", m.note)
                                    put("contextWindow", m.contextWindow)
                                    put("vision", m.vision)
                                    put("kind", m.kind.name)
                                })
                            }
                        })
                    }
                }
                put("custom", custom)
            }.toString(2))

            // ================= 第三方账号元数据 =================
            write("channels.json", JSONObject().apply {
                put("accounts", JSONArray().apply {
                    accountList.forEach { a -> put(accountJson(a)) }
                })
                put("channelIds", JSONArray().apply {
                    Channels.ALL.forEach { put(it.id) }
                })
            }.toString(2))

            // ================= 密钥与凭据（敏感） =================
            if (options.includeSecrets) {
                // ---- API 密钥（内置预设 + 自定义，全部按 ref 枚举）----
                val keys = JSONObject()
                keyRefs.forEach { ref ->
                    val v = vault.get(ref)
                    if (v.isNotBlank()) keys.put(ref, v)
                }
                write("secrets/api-keys.json", keys.toString(), sensitive = true)

                // ---- 第三方账号凭据 ----
                val creds = JSONObject()
                accountList.forEach { a ->
                    val secret = runCatching { channelVault.get(a.credentialRef) }
                        .getOrDefault("")
                    if (secret.isNotBlank()) creds.put(a.id, secret)
                }
                write("secrets/channel-credentials.json", creds.toString(), sensitive = true)
            }

            // ================= 会话 =================
            if (conversations.isNotEmpty()) {
                write("conversations/_index.json", JSONObject().apply {
                    put("count", conversations.size)
                    put("ids", JSONArray().apply { conversations.forEach { put(it.id) } })
                }.toString(2))
                for (c in conversations) {
                    write("conversations/${c.id}.json", conversationJson(c).toString())
                }
            }
        }

        val summary = buildString {
            append("${conversations.size} 个会话")
            if (options.includeSecrets) {
                append(" · ${keyRefs.size} 个 API 密钥")
                append(" · ${accountList.size} 个渠道账号")
            }
        }

        // 判断是不是写进了公共目录：私有目录路径里一定含 /Android/data/
        val isPublic = !out.absolutePath.contains("/Android/data/")
        return Result(out, encrypted, entries, summary, isPublic)
    }

    /**
     * 导出目录：优先公共 Download/Cyrene，失败回落私有目录。
     *
     * Android 10+ 的分区存储下，直接 `File("/sdcard/Download")` 仍可写
     * （Download 是少数几个不需要 SAF 的公共目录），所以不需要申请权限。
     */
    private fun publicExportDir(): File {
        // 1. 公共下载目录（用户在任何文件管理器里都看得到）
        runCatching {
            val pub = android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS
            )
            val d = File(pub, "Cyrene")
            if (d.exists() || d.mkdirs()) return d
        }
        // 2. 应用专属外部目录（Android 11+ 对第三方不可见，但应用自己能读写）
        runCatching {
            context.getExternalFilesDir(null)?.let { d ->
                val sub = File(d, "export")
                if (sub.exists() || sub.mkdirs()) return sub
            }
        }
        // 3. 最后回落内部目录
        return File(context.filesDir, "export").apply { mkdirs() }
    }

    /** 账号元数据 → JSON（不含凭据本身） */
    private fun accountJson(a: ChannelAccount): JSONObject = JSONObject().apply {
        put("id", a.id)
        put("channelId", a.channelId)
        put("nickname", a.nickname)
        put("credentialRef", a.credentialRef)
        put("enabled", a.enabled)
        put("state", a.state.name)
        put("expiresAt", a.expiresAt)
        put("refreshable", a.refreshable)
        put("createdAt", a.createdAt)
        put("lastUsedAt", a.lastUsedAt)
        put("lastCheckinAt", a.lastCheckinAt)
        put("cooldownUntil", a.cooldownUntil)
        put("note", a.note)
    }

    private fun conversationJson(c: Conversation): JSONObject = JSONObject().apply {
        put("id", c.id)
        put("title", c.title)
        put("createdAt", c.createdAt)
        put("updatedAt", c.updatedAt)
        put("presetId", c.presetId)
        put("model", c.model)
        put("folderId", c.folderId)
        put("pinned", c.pinned)
        val msgs = JSONArray()
        c.messages.forEach { m ->
            msgs.put(JSONObject().apply {
                put("id", m.id)
                put("role", m.role)
                put("content", m.content)
                put("reasoning", m.reasoning)
                put("createdAt", m.createdAt)
                put("model", m.model)
                put("promptTokens", m.promptTokens)
                put("completionTokens", m.completionTokens)
                if (m.attachments.isNotEmpty()) {
                    val as_ = JSONArray()
                    m.attachments.forEach { a ->
                        as_.put(JSONObject().apply {
                            put("kind", a.kind); put("name", a.name); put("mime", a.mime)
                        })
                    }
                    put("attachments", as_)
                }
            })
        }
        put("messages", msgs)
    }
}

/**
 * 导出加密（AES-256-GCM + PBKDF2）
 *
 * 口令为空时**不调用本类** —— 直接明文写盘，见 [SettingsExporter.Options]。
 */
object ExportCrypto {

    private const val ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val GCM_TAG = 128

    fun encrypt(plain: String, password: String): String {
        val salt = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return listOf(b64(salt), b64(iv), b64(enc)).joinToString(":")
    }

    fun decrypt(packed: String, password: String): String {
        val parts = packed.split(":")
        require(parts.size == 3) { "密文格式错误" }
        val salt = unb64(parts[0])
        val iv = unb64(parts[1])
        val enc = unb64(parts[2])
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG, iv))
        return String(cipher.doFinal(enc), Charsets.UTF_8)
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_BITS)
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(f.generateSecret(spec).encoded, "AES")
    }

    private fun b64(b: ByteArray) = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)
    private fun unb64(s: String) = android.util.Base64.decode(s, android.util.Base64.NO_WRAP)
}
