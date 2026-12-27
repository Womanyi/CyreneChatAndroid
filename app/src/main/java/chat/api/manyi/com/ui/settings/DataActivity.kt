package chat.api.manyi.com.ui.settings

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.R
import chat.api.manyi.com.core.security.ApiKeyVault
import chat.api.manyi.com.core.store.ConversationStore
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.core.store.StorageStats
import chat.api.manyi.com.core.export.SettingsExporter
import chat.api.manyi.com.core.export.SettingsImporter
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp

/**
 * 数据与迁移页
 *
 * 清单第 12 项后半：存储占用显示与清理
 *  · 总占用大字 + 按比例分配的条形图（纯 LinearLayout 权重，不引三方图表）
 *  · 每项一行：名称 / 大小 / 清理
 *  · 底部「清空全部数据」二次确认
 *  · 清理后立刻刷新数字，并用 WeilianToast.ok() 报告释放量
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class DataActivity : ScaledActivity() {

    private companion object {
        const val REQ_AUTH = 9201
        const val REQ_IMPORT = 9202
    }

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var settings: SettingsStore
    private lateinit var vault: ApiKeyVault

    /** 存储区容器：每次刷新整体重建，避免逐个子项 diff */
    private lateinit var storageHost: LinearLayout
    private var report: StorageStats.Report = StorageStats.Report(emptyList())

    private var pendingExportKeys = false
    private var pendingExportPwd = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        applyEdgeToEdge()
        settings = SettingsStore(this)
        vault = ApiKeyVault(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        root.addView(weilianTopBar(this, colors, "数据与迁移", onBack = { finish() }))

        val host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(WeilianTokens.Space.PAGE_H), 0,
                dp(WeilianTokens.Space.PAGE_H), dp(WeilianTokens.Space.XXXL))
        }

        // ---- 存储占用 ----
        host.addView(section("存储占用"))
        storageHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        host.addView(storageHost)

        // ---- 用量 ----
        host.addView(section("用量"))
        host.addView(card {
            it.addView(navRow("用量统计", "Token 与费用明细 · CSV 导出") {
                startActivity(Intent(this, UsageActivity::class.java))
            })
        })

        // ---- 备份与恢复 ----
        host.addView(section("备份与恢复"))
        host.addView(card {
            it.addView(navRow("导出全部数据", "设置 · 密钥 · 第三方登录 · 会话") {
                showExportDialog()
            })
            it.addView(weilianDivider(this, colors))
            it.addView(navRow("导入数据", "从导出的备份文件恢复") {
                pickImportFile()
            })
        })

        // ---- 危险操作 ----
        host.addView(section("危险操作"))
        host.addView(card {
            it.addView(navRow("清空全部数据", "对话 / 附件 / 背景 / 字体 / 缓存，不可撤销") {
                confirmClearAll()
            })
            it.addView(weilianDivider(this, colors))
            it.addView(navRow("清空全部对话", "仅删除对话记录，不可撤销") {
                confirmClearConversations()
            })
        })

        root.addView(ScrollView(this).apply { addView(host) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        refreshStorage()
    }

    // ---------------- 存储占用 ----------------

    /** 后台扫描一遍再回填，目录大时不会卡主线程 */
    private fun refreshStorage() {
        Thread {
            val r = runCatching { StorageStats.scan(this) }.getOrDefault(
                StorageStats.Report(emptyList())
            )
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                report = r
                renderStorage()
            }
        }.start()
    }

    private fun renderStorage() {
        storageHost.removeAllViews()
        storageHost.addView(storageCard())
    }

    /** 存储卡片：总占用 + 条形图 + 逐项列表 */
    private fun storageCard(): View {
        val total = report.total
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surface, dp(WeilianTokens.Shape.LG.toInt()).toFloat(),
                dp(1).toFloat(), colors.outlineVariant
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(WeilianTokens.Space.CARD_GAP) }
            setPadding(dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.CARD_PAD_V),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.CARD_PAD_V))
        }

        // 总占用大字
        card.addView(TextView(this).apply {
            text = StorageStats.formatSize(total)
            textSize = WeilianTokens.Type.DISPLAY
            setTextColor(colors.onSurface)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            includeFontPadding = false
        })
        card.addView(TextView(this).apply {
            text = "应用私有目录合计 · 卸载即清除"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setPadding(0, dp(WeilianTokens.Space.XS), 0, dp(WeilianTokens.Space.L))
        })

        // 条形图
        card.addView(buildBar(total))

        // 图例
        card.addView(buildLegend(total))

        // 逐项行
        report.buckets.forEach { b ->
            card.addView(weilianDivider(this, colors, startDp = 0))
            card.addView(storageRow(b))
        }

        return card
    }

    /**
     * 条形图：按字节比例分配 LinearLayout 权重。
     *
     * 全为 0 时给一条占位底色，避免出现空条。
     */
    private fun buildBar(total: Long): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = weilianBg(
                colors.surfaceContainerHigh,
                dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
            )
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10)
            ).apply { bottomMargin = dp(WeilianTokens.Space.M) }
        }

        if (total <= 0L) {
            bar.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            })
            return bar
        }

        report.buckets.forEachIndexed { idx, b ->
            if (b.bytes <= 0L) return@forEachIndexed
            bar.addView(View(this).apply {
                setBackgroundColor(barColor(idx))
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, b.bytes.toFloat()
                )
            })
        }
        return bar
    }

    /** 图例：颜色点 + 名称 + 百分比 */
    private fun buildLegend(total: Long): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(WeilianTokens.Space.S) }
        }

        var row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        var count = 0
        report.buckets.forEachIndexed { idx, b ->
            if (b.bytes <= 0L) return@forEachIndexed
            val pct = if (total > 0) b.bytes * 100.0 / total else 0.0
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), dp(12), dp(2))
                addView(View(this@DataActivity).apply {
                    setBackgroundColor(barColor(idx))
                    layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(5) }
                })
                addView(TextView(this@DataActivity).apply {
                    text = "${b.name} ${"%.0f".format(pct)}%"
                    textSize = WeilianTokens.Type.CAPTION
                    setTextColor(colors.onSurfaceVariant)
                })
            })
            count++
            if (count % 2 == 0) {
                wrap.addView(row)
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            }
        }
        if (row.childCount > 0) wrap.addView(row)
        return wrap
    }

    /** 颜色轮换：主色 / 第三色 / 次色 交替，主题变了一起变 */
    private fun barColor(idx: Int): Int = when (idx % 3) {
        0 -> colors.primary
        1 -> colors.tertiary
        else -> colors.secondary
    }

    /** 单项：名称 + 大小 + 清理按钮 */
    private fun storageRow(b: StorageStats.Bucket): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(WeilianTokens.Space.ROW_GAP / 2), 0,
                dp(WeilianTokens.Space.ROW_GAP / 2))
        }

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(TextView(this).apply {
            text = b.name
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
        })
        info.addView(TextView(this).apply {
            text = buildString {
                append(StorageStats.formatSize(b.bytes))
                if (b.items > 0) append(" · ${b.items} 个文件")
            }
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.85f))
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(info)

        val clearable = b.bytes > 0L
        row.addView(TextView(this).apply {
            text = "清理"
            textSize = WeilianTokens.Type.LABEL
            setTextColor(if (clearable) colors.primary else colors.outline)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = weilianBg(
                if (clearable) colors.primaryContainer.alpha(0.55f) else colors.surfaceContainer,
                dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
            )
            isEnabled = clearable
            setOnClickListener { if (clearable) confirmClearBucket(b) }
        })

        return row
    }

    /** 单项清理确认 */
    private fun confirmClearBucket(b: StorageStats.Bucket) {
        val danger = b.key == "conversation" || b.key == "font" || b.key == "background"
        val msg = when (b.key) {
            "conversation" -> "将删除全部对话记录，无法恢复。确定吗？"
            "attachment" -> "将删除聊天里已发送的图片附件。历史消息里的图片会变得无法查看。"
            // 【12.3】工作区是模型生成的文件，删了对话里那些「打开」按钮就点不开了，
            // 所以文案要说清这个后果，而不是干巴巴一句「删除文件」。
            "workspace" -> "将删除模型写进工作区的全部文件（含回收站）。\n\n" +
                "对话记录会保留，但消息里那些交付文件卡片将无法再打开。"
            "background" -> "将清除已设置的聊天背景图，并恢复为默认背景。"
            "font" -> "将删除已导入的自定义字体，界面回到系统字体。"
            "speech" -> "将清空语音朗读的临时音频文件，不影响设置。"
            "crash" -> "将删除上次崩溃留下的日志文件。"
            else -> "将清空除语音外的临时缓存，不影响对话与设置。"
        }

        WeilianSheetDialog.showDialog(
            this,
            title = "清理「${b.name}」",
            message = msg,
            confirmText = "清理",
            cancelText = "取消",
            danger = danger,
        ) {
            val key = b.key
            Thread {
                val released = runCatching { StorageStats.clear(this, key) }.getOrDefault(0)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (released > 0) {
                        WeilianToast.ok(this, "已释放 ${StorageStats.formatSize(released.toLong())}")
                    } else {
                        WeilianToast.show(this, "没有可清理的内容")
                    }
                    refreshStorage()
                }
            }.start()
        }
    }

    /** 清空全部数据（二次确认，必须再点一次） */
    private fun confirmClearAll() {
        WeilianSheetDialog.showDialog(
            this,
            title = "清空全部数据",
            message = "将删除：对话记录、附件、聊天背景、自定义字体、语音缓存与崩溃日志。\n\n" +
                    "设置本身（主题、API 配置、模型参数）会保留。此操作不可撤销。",
            confirmText = "继续",
            cancelText = "取消",
            danger = true,
        ) {
            // 二次确认：危险操作不做单次点击就执行
            WeilianSheetDialog.showDialog(
                this,
                title = "真的要清空吗？",
                message = "这一步之后数据无法找回。建议先到「备份与恢复」导出一次。",
                confirmText = "清空",
                cancelText = "我再想想",
                danger = true,
            ) {
                Thread {
                    val released = runCatching { StorageStats.clearAllData(this) }.getOrDefault(0)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        WeilianToast.ok(
                            this,
                            "已清空，释放 ${StorageStats.formatSize(released.toLong())}"
                        )
                        refreshStorage()
                    }
                }.start()
            }
        }
    }

    private fun confirmClearConversations() {
        WeilianSheetDialog.showDialog(
            this,
            title = "清空全部对话",
            message = "所有对话记录将被永久删除，无法恢复。确定继续吗？",
            confirmText = "清空",
            cancelText = "取消",
            danger = true,
        ) {
            Thread {
                val released = runCatching { StorageStats.clearConversations(this) }.getOrDefault(0)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    WeilianToast.ok(this, "已清空，释放 ${StorageStats.formatSize(released.toLong())}")
                    refreshStorage()
                }
            }.start()
        }
    }

    // ---------------- 导出 / 导入 ----------------

    private fun showExportDialog() {
        val includeKeys = android.widget.CheckBox(this).apply {
            text = "包含密钥与第三方登录凭据"
            textSize = WeilianTokens.Type.LABEL
            setTextColor(colors.onSurface)
            // 默认勾上：备份的目的就是完整还原，默认不勾等于默认残缺
            isChecked = true
        }
        val pwdInput = weilianEditText(this, colors, "加密口令（留空则直接导出，不加密）").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), 0)
            addView(TextView(this@DataActivity).apply {
                text = "完整导出应用数据：\n" +
                        "· 个性化设置（主题、字号、缩放、思考强度）\n" +
                        "· API 配置与自定义模型、别名\n" +
                        "· 第三方账号（昵称、状态、过期时间）\n" +
                        "· 全部会话记录\n" +
                        "勾选上面那项还会带上 API 密钥与渠道凭据。"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                setLineSpacing(0f, 1.5f)
            })
            addView(includeKeys)
            addView(pwdInput)
        }

        WeilianSheetDialog.showDialog(
            this,
            title = "导出全部数据",
            contentCustom = box,
            confirmText = "导出",
            cancelText = "取消",
        ) {
            val keys = includeKeys.isChecked
            val pwd = pwdInput.text.toString()
            // 口令为空就**直接导出**，不做任何拦截 —— 用户明确表示了不加密
            if (keys) requestKeyguardThenExport(keys, pwd) else doExport(keys, pwd)
        }
    }

    /**
     * 导出前验证身份。
     *
     * ## 设备没有锁屏时**直接导出**，不再拦截
     *
     * 以前的逻辑是「没有锁屏 → 弹窗拒绝」，理由是「含密钥的备份应该
     * 先证明是机主本人」。但那套逻辑在真机上很别扭：
     *
     *   · 很多人的主力机根本没设锁屏（或者用的是无密码的指纹）；
     *   · 备份文件本来就落在**本机私有目录**，只有拿到这台手机的人
     *     才碰得到 —— 威胁模型上并没有多一层保护；
     *   · 被拦住的结果是用户完全无法备份，比「少一道验证」糟得多。
     *
     * 所以现在的策略：能验证就验证（多一道保险），不能就放行。
     * 密码本身已经由用户决定（留空即不加密），不再二次强制。
     */
    private fun requestKeyguardThenExport(includeKeys: Boolean, password: String) {
        // 没有锁屏 → 直接导出
        if (!chat.api.manyi.com.core.security.KeyguardGate.isSecure(this)) {
            doExport(includeKeys, password)
            return
        }
        val intent = chat.api.manyi.com.core.security.KeyguardGate.createIntent(
            this, "验证身份", "导出包含 API 密钥的配置需要验证"
        )
        // 拿不到验证 Intent 也放行 —— 不能因为系统限制让用户导不出数据
        if (intent == null) {
            doExport(includeKeys, password)
            return
        }
        pendingExportKeys = includeKeys
        pendingExportPwd = password
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_AUTH)
    }

    @Deprecated("兼容 API 25+")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_AUTH -> {
                if (resultCode == Activity.RESULT_OK) {
                    doExport(pendingExportKeys, pendingExportPwd)
                } else {
                    WeilianToast.warn(this, "验证未通过，导出已取消")
                }
                pendingExportPwd = ""
            }
            REQ_IMPORT -> {
                if (resultCode != Activity.RESULT_OK) return
                val uri = data?.data ?: return
                Thread {
                    // ⚠️ 必须读**字节**而不是字符串：v2 格式是二进制 zip，
                    // 以前 toString(Charsets.UTF_8) 会把 zip 二进制弄坏，
                    // 于是永远「文件读取失败」。
                    val bytes = runCatching {
                        contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    }.getOrNull()
                    runOnUiThread {
                        if (bytes == null || bytes.isEmpty()) {
                            WeilianToast.error(this, "文件读取失败")
                        } else {
                            doImport(bytes)
                        }
                    }
                }.start()
            }
        }
    }

    private fun pickImportFile() {
        // 只挑 zip：任意类型会让用户误选聊天记录导出之类的文件
        val i = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/octet-stream"))
        }
        @Suppress("DEPRECATION")
        startActivityForResult(Intent.createChooser(i, "选择备份文件"), REQ_IMPORT)
    }

    /**
     * 导入第一步：填口令 → 看摘要 → 选模式。
     *
     * 之所以分两步：冲突策略必须在**任何改动发生之前**定下来。
     * 边导边问的话，用户选错时数据已经动了一半，回退不了。
     */
    private fun doImport(bytes: ByteArray) {
        val input = backupPasswordInput()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), 0)
            addView(TextView(this@DataActivity).apply {
                text = "若备份设了口令，请在下面填写；没设就留空。"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                setLineSpacing(0f, 1.5f)
            })
            addView(input)
        }

        WeilianSheetDialog.showDialog(
            this,
            title = "导入数据",
            contentCustom = box,
            confirmText = "下一步",
            cancelText = "取消",
        ) {
            val pwd = input.text.toString()

            // 先扫摘要 + 冲突，再让用户决定怎么处理
            Thread {
                val importer = SettingsImporter(this)
                val summary = importer.summarize(bytes)
                // 加密包在没口令时会抛异常，这里先探一次
                val conflicts = runCatching { importer.scan(bytes, pwd) }.getOrElse {
                    runOnUiThread {
                        WeilianToast.error(this, "读取失败：${it.message?.take(60)}")
                    }
                    return@Thread
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    showImportModeDialog(importer, bytes, pwd, summary, conflicts)
                }
            }.start()
        }
    }

    /**
     * 导入第二步：摘要 + 模式 + 冲突策略。
     *
     * 三选一的模式直接摆在一屏里，不用再点两层：
     *   · 合并（保留现有）—— 日常增量恢复
     *   · 合并 + 备份优先 —— 同名时用备份里的覆盖
     *   · 清除后覆盖 —— 换机正解
     */
    private fun showImportModeDialog(
        importer: SettingsImporter,
        bytes: ByteArray,
        password: String,
        summary: SettingsImporter.Summary,
        conflicts: SettingsImporter.Conflicts,
    ) {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), 0)
        }

        body.addView(TextView(this).apply {
            text = buildString {
                append("备份内容：")
                if (summary.conversations > 0) append("\n· ${summary.conversations} 个会话")
                if (summary.apiKeys > 0) append("\n· ${summary.apiKeys} 个 API 密钥")
                if (summary.channelAccounts > 0) append("\n· ${summary.channelAccounts} 个渠道账号")
                if (summary.profiles > 0) append("\n· ${summary.profiles} 个服务商")
                if (summary.version.isNotBlank()) append("\n\n来自版本 ${summary.version}")
            }
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setLineSpacing(0f, 1.6f)
        })

        // 冲突提示
        if (conflicts.hasAny) {
            body.addView(TextView(this).apply {
                text = "⚠️ 检测到冲突：${conflicts.describe()}\n" +
                        "这些条目在本地已存在，请选择处理方式。"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.error)
                setLineSpacing(0f, 1.5f)
                setPadding(0, dp(10), 0, dp(4))
            })
        } else {
            body.addView(TextView(this).apply {
                text = "✓ 没有冲突，可直接导入"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.primary)
                setPadding(0, dp(10), 0, dp(4))
            })
        }

        // 模式选择（单选）
        val modes = arrayOf(
            Triple("合并（保留现有数据）", "同名条目按下面的策略处理", SettingsImporter.Mode.MERGE),
            Triple("清除后覆盖", "先删除本机会话、密钥与账号，再整体导入", SettingsImporter.Mode.REPLACE),
        )
        var chosenMode = SettingsImporter.Mode.MERGE
        val modeBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        val modeRadios = ArrayList<android.widget.RadioButton>()
        modes.forEachIndexed { idx, (title, desc, m) ->
            val rb = android.widget.RadioButton(this).apply {
                text = title
                textSize = WeilianTokens.Type.BODY
                setTextColor(colors.onSurface)
                isChecked = idx == 0
                setPadding(0, dp(4), 0, 0)
                setOnClickListener {
                    chosenMode = m
                    modeRadios.forEach { it.isChecked = it === this }
                }
            }
            modeRadios.add(rb)
            modeBox.addView(rb)
            modeBox.addView(TextView(this).apply {
                text = desc
                textSize = WeilianTokens.Type.CAPTION - 1
                setTextColor(colors.onSurfaceVariant)
                setPadding(dp(28), 0, 0, dp(2))
            })
        }
        body.addView(modeBox)

        // 冲突策略（仅在合并模式有意义）
        var policy = SettingsImporter.ConflictPolicy.KEEP_LOCAL
        if (conflicts.hasAny) {
            body.addView(TextView(this).apply {
                text = "冲突处理"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.primary)
                setPadding(0, dp(12), 0, dp(2))
            })
            val policies = arrayOf(
                Triple("保留本地（推荐）", "跳过备份里的同名项", SettingsImporter.ConflictPolicy.KEEP_LOCAL),
                Triple("用备份覆盖", "同名的用备份里的替换", SettingsImporter.ConflictPolicy.REPLACE_LOCAL),
                Triple("两者都留", "会话与服务商换 id 保留两份", SettingsImporter.ConflictPolicy.KEEP_BOTH),
            )
            val policyRadios = ArrayList<android.widget.RadioButton>()
            policies.forEachIndexed { idx, (title, desc, p) ->
                val rb = android.widget.RadioButton(this).apply {
                    text = title
                    textSize = WeilianTokens.Type.BODY
                    setTextColor(colors.onSurface)
                    isChecked = idx == 0
                    setPadding(0, dp(4), 0, 0)
                    setOnClickListener {
                        policy = p
                        policyRadios.forEach { it.isChecked = it === this }
                    }
                }
                policyRadios.add(rb)
                body.addView(rb)
                body.addView(TextView(this).apply {
                    text = desc
                    textSize = WeilianTokens.Type.CAPTION - 1
                    setTextColor(colors.onSurfaceVariant)
                    setPadding(dp(28), 0, 0, dp(2))
                })
            }
        }

        WeilianSheetDialog.showDialog(
            this,
            title = "确认导入",
            contentCustom = body,
            confirmText = "开始导入",
            cancelText = "取消",
        ) {
            WeilianToast.show(this, "正在导入…")
            Thread {
                val r = importer.import(
                    bytes = bytes,
                    password = password,
                    mode = chosenMode,
                    policy = policy,
                )
                runOnUiThread {
                    if (r.ok) {
                        val sb = StringBuilder("导入完成")
                        if (r.profiles > 0) sb.append(" · 服务商 ${r.profiles}")
                        if (r.keys > 0) sb.append(" · 密钥 ${r.keys}")
                        if (r.channelAccounts > 0) sb.append(" · 账号 ${r.channelAccounts}")
                        if (r.conversations > 0) sb.append(" · 会话 ${r.conversations}")
                        if (r.settings) sb.append(" · 设置已恢复")
                        WeilianToast.ok(this, sb.toString())
                        refreshStorage()
                    } else {
                        WeilianToast.error(this, "导入失败：${r.error}")
                    }
                }
            }.start()
        }
    }

    private fun backupPasswordInput() = weilianEditText(this, colors, "备份口令（可留空）").apply {
        inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    private fun doExport(includeKeys: Boolean, password: String) {
        WeilianToast.show(this, "正在导出…")
        Thread {
            val result = runCatching {
                SettingsExporter(this).export(
                    settings = settings,
                    vault = vault,
                    conversations = ConversationStore(this).list().mapNotNull {
                        ConversationStore(this).load(it.id)
                    },
                    options = SettingsExporter.Options(
                        includeSecrets = includeKeys,
                        password = password,
                    )
                )
            }
            runOnUiThread {
                result.fold(
                    onSuccess = { r ->
                        val msg = buildString {
                            append("已导出 ${r.entryCount} 项")
                            if (r.summary.isNotBlank()) {
                                append("\n").append(r.summary)
                            }
                            if (r.encrypted) {
                                append("\n\n已用口令加密（AES-256-GCM）")
                            } else {
                                append("\n\n未加密 —— 请妥善保管")
                            }
                            // 把**完整路径**摆出来。
                            // 之前只显示文件名，而 Android 11+ 的
                            // Android/data/... 第三方文件管理器进不去，
                            // 用户根本找不到文件 —— 必须给出可点可达的路径。
                            append("\n\n")
                            if (r.publicDir) {
                                append("保存位置：\n")
                            } else {
                                append("⚠️ 系统限制，未能写入下载目录。\n")
                                append("请点下方「分享」把文件发出去。\n\n")
                            }
                            append(r.file.absolutePath)
                        }
                        WeilianSheetDialog.showDialog(
                            this,
                            title = "导出完成",
                            message = msg,
                            confirmText = "分享",
                            cancelText = "关闭",
                        ) { shareFile(r.file) }
                    },
                    onFailure = {
                        WeilianToast.error(this, "导出失败：${it.message?.take(80)}")
                    }
                )
            }
        }.start()
    }

    private fun shareFile(f: java.io.File) {
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                this, getString(R.string.file_provider_authority), f
            )
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(i, "分享备份"))
        }.onFailure { WeilianToast.error(this, "分享失败：${it.message}") }
    }

    // ---------------- 通用组件 ----------------

    private fun section(t: String): View = TextView(this).apply {
        text = t
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        setTypeface(typeface, Typeface.BOLD)
        letterSpacing = 0.06f
        setPadding(0, dp(WeilianTokens.Space.PAGE_SECTION), 0,
            dp(WeilianTokens.Space.SECTION_GAP))
    }

    private fun card(build: (LinearLayout) -> Unit): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surface, dp(WeilianTokens.Shape.LG.toInt()).toFloat(),
                dp(1).toFloat(), colors.outlineVariant
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(WeilianTokens.Space.CARD_GAP) }
        }
        build(c)
        return c
    }

    private fun navRow(title: String, subtitle: String, onClick: (() -> Unit)?): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2))
            if (onClick != null) {
                background = rippleBg(this@DataActivity, weilianBg(0, 0f), colors.ripple)
                setOnClickListener { onClick() }
            }
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = title
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
        })
        if (subtitle.isNotBlank()) {
            col.addView(TextView(this).apply {
                text = subtitle
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                setPadding(0, dp(3), 0, 0)
            })
        }
        row.addView(col)
        if (onClick != null) {
            row.addView(android.widget.ImageView(this).apply {
                setImageResource(R.drawable.ic_chevron_right)
                setColorFilter(colors.onSurfaceVariant)
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
            })
        }
        return row
    }
}
