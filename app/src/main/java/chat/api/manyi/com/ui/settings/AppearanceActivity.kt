package chat.api.manyi.com.ui.settings

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.R
import chat.api.manyi.com.core.font.FontStore
import chat.api.manyi.com.core.store.BackgroundStore
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.ui.design.PageBackground
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp

/**
 * 外观设置
 * 背景 / 主题色 / 字号 / 界面缩放
 */
class AppearanceActivity : ScaledActivity() {

    private companion object {
        const val REQ_PICK_BG = 9101
        const val REQ_PICK_FONT = 9102

        /** recreate() 时保住当前编辑的 slot，否则会跳回「聊天页」 */
        const val KEY_SLOT = "appearance_slot"

        /** recreate() 时保住未提交的界面缩放值 */
        const val KEY_SCALE = "appearance_scale"

        /** recreate() 时保住壁纸网格的展开状态 */
        const val KEY_WALLPAPER_OPEN = "appearance_wp_open"
    }

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var settings: SettingsStore
    private lateinit var bg: BackgroundStore

    private lateinit var bgPreview: ImageView
    private lateinit var blurBar: SeekBar
    private lateinit var dimBar: SeekBar
    private lateinit var fontBar: SeekBar
    private lateinit var scaleBar: SeekBar
    private lateinit var fontLabel: TextView
    private lateinit var scaleLabel: TextView
    private var pendingScale: Int = 100

    /** 当前编辑哪个页面的背景（清单第 21 项） */
    private var curSlot: PageBackground.Slot = PageBackground.Slot.CHAT

    /**
     * 壁纸网格是否展开。
     *
     * 15 张壁纸展开时有 5 行格子，会把「自定义图片」入口和所有滑块
     * 顶到两屏以外。默认折叠，点标题才展开。
     * 用 recreate() 切换，所以要存进 Bundle（见 onSaveInstanceState）。
     */
    private var wallpaperExpanded: Boolean = false

    /** Tab 容器，切换时重建下方全部控件 */
    private lateinit var bgArea: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 这个页面切换 slot / 改配色都靠 recreate() 重建，
        // 但 curSlot 是普通字段，重建后会回到默认的 CHAT ——
        // 于是用户点了「主界面」Tab，页面一重建又跳回「聊天页」，
        // 看着就像「主界面背景怎么都切换不了」。
        // 所以把当前 slot 存进 Bundle，重建时读回来。
        savedInstanceState?.getString(KEY_SLOT)?.let { name ->
            curSlot = runCatching { PageBackground.Slot.valueOf(name) }
                .getOrDefault(PageBackground.Slot.CHAT)
        }
        // 引导页字号等设置同理，避免重建后滑块回到默认值
        val uiScale0 = SettingsStore(this).uiScale
        pendingScale = savedInstanceState?.getInt(KEY_SCALE, uiScale0) ?: uiScale0
        wallpaperExpanded = savedInstanceState?.getBoolean(KEY_WALLPAPER_OPEN, false) ?: false

        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        applyEdgeToEdge()
        settings = SettingsStore(this)
        bg = BackgroundStore(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        root.addView(weilianTopBar(this, colors, "外观", onBack = { finish() }))

        val host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(14), dp(28))
        }

        // ---- 背景（清单第 21 项：主界面与聊天页分别设置）----
        host.addView(section("背景"))
        // 两个页面的背景互不影响，Tab 切换后下方所有控件都作用于当前 slot
        host.addView(buildSlotTabs())
        host.addView(card {
            // 自定义背景入口放在最前面 —— 这是用户最常点的。
            //
            // 之前顺序是「配色 → 15 张壁纸 → 预览图 → 按钮」，
            // 自定义图片的入口被 15 个壁纸格子挤到下面，滚两屏才看得见，
            // 用户以为「自定义壁纸按键点不动」。
            // 现在把「选择自定义图片 / 清除背景」提到最上方。
            bgPreview = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(120)
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = weilianBg(colors.surfaceContainer, dp(12).toFloat())
                setOnClickListener { pickBackground() }
            }
            it.addView(bgPreview, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(120)
            ).apply {
                leftMargin = dp(12); rightMargin = dp(12)
                topMargin = dp(12); bottomMargin = dp(8)
            })

            it.addView(TextView(this).apply {
                text = bgStatusText()
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(10))
            })

            // 两个明确的操作按钮
            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(12), 0, dp(12), dp(10))
            }
            btnRow.addView(weilianButton(this, colors, "选择自定义图片").apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
                    .apply { marginEnd = dp(8) }
                setOnClickListener { pickBackground() }
            })
            btnRow.addView(weilianOutlinedButton(this, colors, "清除背景").apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
                setOnClickListener {
                    bg.clearSlot(curSlot)
                    toast("已恢复跟随主题")
                    recreate()
                }
            })
            it.addView(btnRow)

            // 内置配色
            it.addView(buildColorPresets())
            // 内置昔涟壁纸（默认折叠，点开才展开 15 张）
            it.addView(buildBuiltinWallpapers())

            it.addView(slider("模糊", 0, 20, bg.getFor(curSlot).blur) { v ->
                blurBar.tag = v
            }.also { blurBar = it.getChildAt(1) as SeekBar })

            it.addView(slider("浓度", 0, 100, bg.getFor(curSlot).dim) { v ->
                dimBar.tag = v
            }.also { dimBar = it.getChildAt(1) as SeekBar })

            // 适配方式
            it.addView(buildFitRow())

            // 缩放与偏移
            it.addView(slider("缩放", 50, 200, (bg.getFor(curSlot).scale * 100).toInt()) { v ->
                bg.updateFor(curSlot, scale = v / 100f)
            })
            it.addView(slider("左右位置", -100, 100, bg.getFor(curSlot).offsetX) { v ->
                bg.updateFor(curSlot, offsetX = v)
            })
            it.addView(slider("上下位置", -100, 100, bg.getFor(curSlot).offsetY) { v ->
                bg.updateFor(curSlot, offsetY = v)
            })
        })

        // ---- 主题色 ----
        host.addView(section("主题色"))
        host.addView(card {
            it.addView(buildThemePalette())
        })

        // ---- 系统提示词（清单第 12 项：从一级设置页移到这里）----
        host.addView(section("系统提示词"))
        host.addView(card {
            it.addView(promptRow())
            it.addView(weilianDivider(this, colors))
            // 时间注入开关：和提示词放在同一张卡里，
            // 因为两者都是「影响模型实际收到什么」的设置。
            it.addView(switchRow(
                "注入当前时间",
                settings.injectCurrentTime,
                subtitle = "每次发送时把「年/月/日/时:分 + 星期 + 时区」告诉模型。" +
                        "关掉后模型不知道现在几点，涉及「最新」「今天」的问题容易答错或编日期。",
            ) { v -> settings.injectCurrentTime = v })
        })

        // ---- 自定义字体 ----
        host.addView(section("自定义字体"))
        host.addView(card {
            it.addView(buildFontRow())
        })

        // ---- 字号 ----
        host.addView(section("字号"))
        host.addView(card {
            fontLabel = TextView(this).apply {
                text = "正文字号 ${settings.fontSize}sp"
                textSize = WeilianTokens.Type.BODY
                setTextColor(colors.onSurface)
                setPadding(dp(16), dp(14), dp(16), dp(0))
            }
            it.addView(fontLabel)
            it.addView(sliderRaw(12, 24, settings.fontSize - 12) { v ->
                val sp = v + 12
                settings.fontSize = sp
                fontLabel.text = "正文字号 ${sp}sp（聊天页即时生效）"
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
            ).apply {
                leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(8)
            })
        })

        // ---- 界面缩放 ----
        host.addView(section("界面缩放"))
        host.addView(card {
            scaleLabel = TextView(this).apply {
                text = "缩放 ${settings.uiScale}%"
                textSize = WeilianTokens.Type.BODY
                setTextColor(colors.onSurface)
                setPadding(dp(16), dp(14), dp(16), dp(0))
            }
            it.addView(scaleLabel)
            val scaleSlider = sliderRaw(0, 260, settings.uiScale.coerceIn(40,300) - 40) { v ->
                val pct = v + 40
                scaleLabel.text = "缩放 ${pct}%"
                pendingScale = pct
            }
            scaleSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val pct = p + 40
                        scaleLabel.text = "缩放 ${pct}%"
                        pendingScale = pct
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    applyScaleLive(pendingScale)
                    scaleLabel.text = "缩放 ${pendingScale}%"
                }
            })
            it.addView(scaleSlider, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
            ).apply {
                leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(8)
            })
        })

        host.addView(TextView(this).apply {
            text = "缩放松手后立即生效（页面会重建一次）。字号影响聊天正文字体。"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.75f))
            setPadding(dp(8), dp(16), dp(8), 0)
        })

        val scroll = ScrollView(this).apply { addView(host) }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)

        refreshBgPreview()
    }

    /**
     * 系统提示词入口行。
     *
     * 原来挂在一级设置页，按清单第 12 项移到「个性化」里，
     * 副标题直接把当前状态说清楚，避免用户点进去才知道现在是哪套人格。
     */
    private fun promptRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.CARD_PAD_V),
                dp(12),
                dp(WeilianTokens.Space.CARD_PAD_V)
            )
            background = rippleBg(
                this@AppearanceActivity,
                weilianBg(0, 0f),
                colors.ripple
            )
            setOnClickListener {
                startActivity(Intent(this@AppearanceActivity, PromptActivity::class.java))
            }
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = "系统提示词"
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
        })
        col.addView(TextView(this).apply {
            text = promptSummary()
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setPadding(0, dp(3), 0, 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        row.addView(col)

        row.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(colors.onSurfaceVariant)
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        })

        return row
    }

    /**
     * 带副标题的开关行。
     *
     * AppearanceActivity 之前没有这个组件（Switch 只出现在 DisplayActivity 里），
     * 所以这里补一份本地实现。副标题用来解释「关掉会怎样」——
     * 时间注入这类设置光看标题看不出影响。
     */
    private fun switchRow(
        title: String,
        checked: Boolean,
        subtitle: String = "",
        onChange: (Boolean) -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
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
                setTextColor(colors.onSurfaceVariant.alpha(0.85f))
                setLineSpacing(0f, 1.35f)
                setPadding(0, dp(3), dp(8), 0)
            })
        }
        row.addView(col)

        row.addView(android.widget.Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, v -> onChange(v) }
        })
        return row
    }

    /** 提示词状态摘要：三种状态一眼可分 */
    private fun promptSummary(): String = when {        settings.systemPrompt.isBlank() -> "已清空 · 模型使用自身人格"
        settings.isDefaultSystemPrompt() -> "昔涟人格 · 默认"
        else -> "已自定义 · ${settings.systemPrompt.length} 字"
    }

    /**
     * 当前背景状态的一句话说明。
     *
     * 四种来源互斥，这里明确告诉用户「现在用的是哪一种」——
     * 以前没有任何反馈，用户只能靠肉眼看壁纸变没变，
     * 所以才会觉得「点了没反应」。
     */
    private fun bgStatusText(): String = when (bg.sourceFor(curSlot)) {
        BackgroundStore.Source.THEME -> "当前：跟随主题色"
        BackgroundStore.Source.COLOR -> {
            val id = bg.colorPresetIdFor(curSlot)
            val name = BackgroundStore.PRESETS.firstOrNull { it.id == id }?.name ?: id
            "当前：配色「$name」"
        }
        BackgroundStore.Source.BUILTIN -> {
            val id = bg.wallpaperIdFor(curSlot)
            val name = bg.builtinWallpaper(id)?.name ?: id
            "当前：壁纸「$name」"
        }
        BackgroundStore.Source.CUSTOM -> "当前：自定义图片"
    }

    /** 预览当前 slot 的背景图；没有本地图片时退回该 slot 的内置壁纸 */
    private fun refreshBgPreview() {
        val cfg = bg.getFor(curSlot)

        // 按来源预览：现在四种来源互斥，预览也要跟着走，
        // 否则会出现「选的是配色，预览却显示壁纸」的错位。
        val bmp: android.graphics.Bitmap? = when (bg.sourceFor(curSlot)) {
            BackgroundStore.Source.CUSTOM -> {
                val f = cfg.uri.takeIf { it.isNotBlank() }?.let { java.io.File(it) }
                if (f != null && f.exists()) {
                    runCatching {
                        android.graphics.BitmapFactory.decodeFile(f.absolutePath)
                    }.getOrNull()
                } else null
            }
            BackgroundStore.Source.BUILTIN -> {
                val wallId = bg.wallpaperIdFor(curSlot)
                if (wallId.isNotBlank()) {
                    runCatching { bg.loadBuiltinBitmap(this, wallId, dp(400)) }.getOrNull()
                } else null
            }
            // 纯色 / 跟随主题时预览显示对应底色即可
            else -> null
        }

        if (bmp != null) {
            bgPreview.setImageBitmap(bg.blur(bmp, cfg.blur))
        } else {
            // 纯色或主题：用渐变/底色填充预览块，避免一片空白
            val fallback = when (bg.sourceFor(curSlot)) {
                BackgroundStore.Source.COLOR -> {
                    val id = bg.colorPresetIdFor(curSlot)
                    val p = BackgroundStore.PRESETS.firstOrNull { it.id == id }
                    if (p != null) {
                        android.graphics.drawable.GradientDrawable(
                            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                            intArrayOf(p.start, p.end)
                        )
                    } else null
                }
                else -> null
            }
            if (fallback != null) {
                bgPreview.setImageDrawable(fallback)
            } else {
                bgPreview.setImageDrawable(null)
            }
        }
    }

    private fun pickBackground() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" }
        @Suppress("DEPRECATION")
        startActivityForResult(Intent.createChooser(i, "选择背景图片"), REQ_PICK_BG)
    }

    /**
     * 保存当前编辑的 slot 与未提交的缩放值。
     *
     * 这个页面用 recreate() 来做「立刻看到效果」，而 recreate() 会走
     * onSaveInstanceState → onDestroy → onCreate。
     * 不把 curSlot 写进 Bundle 的话，重建后必然回到默认的 CHAT，
     * 用户在「主界面」Tab 上的任何操作都会被打回聊天页 ——
     * 这就是「无法切换自定义背景」的根因。
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SLOT, curSlot.name)
        outState.putInt(KEY_SCALE, pendingScale)
        outState.putBoolean(KEY_WALLPAPER_OPEN, wallpaperExpanded)
    }

    @Deprecated("兼容 API 25+")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return

        when (requestCode) {
            REQ_PICK_BG -> {
                val path = bg.import(this, uri)
                if (path != null) {
                    // useCustomImage 会同时把来源切到 CUSTOM，
                    // 并清掉该 slot 的壁纸与配色 —— 三者互斥，不再互相遮蔽。
                    // 保留 blur/dim 等观感参数，切回来时手感一致。
                    bg.saveFor(curSlot, bg.getFor(curSlot).copy(uri = path))
                    bg.useCustomImage(curSlot, path)
                    toast("已设为自定义背景")
                    recreate()
                } else {
                    toast("设置失败：这张图片无法解析")
                }
            }
            REQ_PICK_FONT -> {
                // 字体解析较重，放后台
                Thread {
                    val ok = FontStore.import(this, uri)
                    runOnUiThread {
                        if (ok) {
                            toast("字体已导入")
                            recreate()
                        } else {
                            toast("不是有效的字体文件")
                        }
                    }
                }.start()
            }
        }
    }

    /** 主题色选择面板：8 个预设色 + 自定义 */
    private fun buildThemePalette(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }

        data class Sw(val id: String, val name: String, val color: Int)
        val presets = listOf(
            Sw("default", "默认", 0xFFE8A0BF.toInt()),
            Sw("blue", "蓝", 0xFF4C6EF5.toInt()),
            Sw("cyan", "青", 0xFF22B8CF.toInt()),
            Sw("purple", "紫", 0xFF9C36B5.toInt()),
            Sw("red", "红", 0xFFE03131.toInt()),
            Sw("orange", "橙", 0xFFF76707.toInt()),
            Sw("pink", "粉", 0xFFE8A0BF.toInt()),
            Sw("gray", "灰", 0xFF868E96.toInt()),
            Sw("teal", "墨绿", 0xFF0CA678.toInt()),
        )

        val current = settings.themeColor
        var row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        var count = 0

        presets.forEach { sw ->
            val selected = current == sw.id ||
                    (sw.id == "default" && current.isBlank())
            val chip = TextView(this).apply {
                text = sw.name
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(if (selected) colors.onPrimary else colors.onSurfaceVariant)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = weilianBg(
                    if (selected) sw.color else colors.surfaceContainerHigh,
                    dp(WeilianTokens.Shape.MD.toInt()).toFloat()
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8); bottomMargin = dp(8) }
                setOnClickListener {
                    settings.themeColor = sw.id
                    // 关键：通知全局版本戳 +1，其余存活页面在 onResume 时按戳重建
                    WeilianTheme.notifyChanged(this@AppearanceActivity)
                    recreate()
                }
            }
            row.addView(chip)
            count++
            if (count % 5 == 0) {
                wrap.addView(row)
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            }
        }

        // 自定义颜色入口
        row.addView(TextView(this).apply {
            text = "自定义…"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(colors.primary)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = weilianBg(colors.surfaceContainerHigh, dp(16).toFloat())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8); bottomMargin = dp(8) }
            setOnClickListener { showCustomColor() }
        })
        wrap.addView(row)

        return wrap
    }

    /** 自定义颜色输入 */
    private fun showCustomColor() {
        val input = android.widget.EditText(this).apply {
            hint = "#4C6EF5"
            setText(if (settings.themeColor.startsWith("#")) settings.themeColor else "")
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        WeilianSheetDialog.showDialog(
            this,
            title = "自定义主题色",
            message = "输入十六进制颜色，例如 #4C6EF5",
            contentCustom = input,
            confirmText = "应用",
            cancelText = "取消",
        ) {
            val v = input.text.toString().trim()
            if (v.matches(Regex("^#?[0-9a-fA-F]{6}$"))) {
                settings.themeColor = if (v.startsWith("#")) v else "#$v"
                WeilianTheme.notifyChanged(this@AppearanceActivity)
                recreate()
            } else {
                toast("颜色格式不正确")
            }
        }
    }

    /** 自定义字体设置行 */
    private fun buildFontRow(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }

        val has = FontStore.hasCustomFont(this)
        wrap.addView(TextView(this).apply {
            text = if (has) "已导入自定义字体" else "使用系统默认字体"
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
            setPadding(0, 0, 0, dp(10))
        })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        row.addView(weilianOutlinedButton(this, colors, "导入 .ttf").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)
            ).apply { marginEnd = dp(10) }
            setOnClickListener { pickFont() }
        })

        if (has) {
            row.addView(weilianOutlinedButton(this, colors, "恢复默认").apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)
                )
                setOnClickListener {
                    FontStore.clear(this@AppearanceActivity)
                    toast("已恢复系统字体")
                    recreate()
                }
            })
        }

        wrap.addView(row)
        return wrap
    }

    /** 选择字体文件 */
    private fun pickFont() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("font/*", "application/octet-stream"))
        }
        startActivityForResult(
            Intent.createChooser(i, "选择字体文件"), REQ_PICK_FONT
        )
    }

    /** 内置配色预设 */
    /**
     * 背景用途 Tab：主界面 / 聊天页（清单第 21 项）。
     *
     * 两个 slot 的配置完全独立：
     *  · 壁纸 id   → wallpaper_home / wallpaper_chat
     *  · 纯色预设  → color_preset_home / color_preset_chat
     *  · 本地图片与模糊、浓度、适配参数 → path_home / path_chat 等
     */
    private fun buildSlotTabs(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(10))
            background = weilianBg(
                colors.surfaceContainer,
                dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(WeilianTokens.Space.SECTION_GAP) }
        }

        val tabs = listOf(
            PageBackground.Slot.HOME to "主界面",
            PageBackground.Slot.CHAT to "聊天页",
        )
        tabs.forEach { (slot, label) ->
            val on = slot == curSlot
            row.addView(TextView(this).apply {
                text = label
                textSize = WeilianTokens.Type.BODY_SMALL
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(if (on) colors.onPrimary else colors.onSurfaceVariant)
                background = weilianBg(
                    if (on) colors.primary else android.graphics.Color.TRANSPARENT,
                    dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
                )
                setPadding(0, dp(9), 0, dp(9))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(2); marginEnd = dp(2) }
                setOnClickListener {
                    if (curSlot == slot) return@setOnClickListener
                    curSlot = slot
                    // 重建整块背景设置，让所有控件读到新 slot 的值
                    recreate()
                }
            })
        }
        return row
    }

    private fun buildColorPresets(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(4))
        }
        wrap.addView(TextView(this).apply {
            text = "内置配色"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setPadding(0, 0, 0, dp(8))
        })

        val cur = bg.colorPresetIdFor(curSlot)
        var row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        var count = 0

        BackgroundStore.PRESETS.forEach { p ->
            val selected = cur == p.id
            row.addView(TextView(this).apply {
                text = p.name
                textSize = 12.5f
                gravity = Gravity.CENTER
                setTextColor(if (selected) colors.onPrimary else colors.onSurfaceVariant)
                setPadding(dp(13), dp(7), dp(13), dp(7))
                background = if (p.id == "theme") {
                    weilianBg(colors.surfaceContainerHigh, dp(14).toFloat())
                } else {
                    val gd = android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(p.start, p.end)
                    ).apply { cornerRadius = dp(14).toFloat() }
                    gd
                }
                if (selected) {
                    foreground = null
                    alpha = 0.95f
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6); bottomMargin = dp(8) }
                setOnClickListener {
                    bg.setColorPresetFor(curSlot, p.id)
                    toast(if (p.id == "theme") "已切换：跟随主题" else "已切换：配色「${p.name}」")
                    recreate()
                }
            })
            count++
            if (count % 4 == 0) {
                wrap.addView(row)
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            }
        }
        wrap.addView(row)
        return wrap
    }

    /**
     * 内置昔涟壁纸网格。
     *
     * 14 张官方美术 / 节日贺图打包在 assets 里，
     * 点即生效，无需用户自己找图。
     */
    private fun buildBuiltinWallpapers(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(8))
        }

        // 15 张壁纸默认折叠。
        //
        // 展开时这一块有 5 行 92dp 的格子，会占满两屏多，
        // 把「自定义图片」和滑块全部顶到很下面 ——
        // 这是「自定义壁纸入口找不到」的直接原因。
        // 折叠后只有一个标题行，点一下才展开。
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (wallpaperExpanded) View.VISIBLE else View.GONE
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
            background = rippleBg(
                this@AppearanceActivity, weilianBg(0, 0f), colors.ripple
            )
            setOnClickListener {
                wallpaperExpanded = !wallpaperExpanded
                recreate()
            }
        }
        titleRow.addView(TextView(this).apply {
            text = if (wallpaperExpanded) "昔涟壁纸 ▾" else "昔涟壁纸 ▸"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        // 关闭壁纸
        if (bg.wallpaperIdFor(curSlot).isNotBlank()) {
            titleRow.addView(TextView(this).apply {
                text = "关闭"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.primary)
                setPadding(dp(8), dp(2), dp(2), dp(2))
                setOnClickListener {
                    bg.setWallpaperFor(curSlot, "")
                    toast("已关闭壁纸")
                    recreate()
                }
            })
        }
        wrap.addView(titleRow)

        if (!wallpaperExpanded) {
            // 折叠态：只显示当前选中壁纸的名字，省空间又能看出选了什么
            val curId = bg.wallpaperIdFor(curSlot)
            if (curId.isNotBlank()) {
                wrap.addView(TextView(this).apply {
                    text = "当前：${bg.builtinWallpaper(curId)?.name ?: curId}"
                    textSize = WeilianTokens.Type.CAPTION
                    setTextColor(colors.onSurfaceVariant.alpha(0.8f))
                    setPadding(0, 0, 0, dp(4))
                })
            }
            return wrap
        }

        val cur = bg.wallpaperIdFor(curSlot)
        var row: LinearLayout? = null

        BackgroundStore.BUILTIN_WALLPAPERS.forEachIndexed { idx, w ->
            if (idx % 3 == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                grid.addView(row)
            }

            val selected = cur == w.id
            val cell = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(92), 1f).apply {
                    marginEnd = dp(6)
                    bottomMargin = dp(6)
                }
                background = weilianBg(
                    colors.surfaceContainer, dp(10).toFloat(),
                    if (selected) dp(2).toFloat() else 0f,
                    colors.primary
                )
                clipToOutline = true
                setOnClickListener {
                    bg.setWallpaperFor(curSlot, w.id)
                    toast("已切换：壁纸「${w.name}」")
                    recreate()
                }
            }

            // 缩略图
            val bmp = runCatching {
                bg.loadBuiltinBitmap(this, w.id, reqWidth = 240)
            }.getOrNull()
            if (bmp != null) {
                cell.addView(ImageView(this).apply {
                    setImageBitmap(bmp)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                })
            }

            // 底部渐变 + 名称
            cell.addView(TextView(this).apply {
                text = w.name
                textSize = 10f
                setTextColor(0xFFFFFFFF.toInt())
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                setPadding(dp(2), dp(2), dp(2), dp(5))
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0x00000000, 0x99000000.toInt())
                )
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            })

            // 选中角标
            if (selected) {
                cell.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_check)
                    setColorFilter(colors.onPrimary)
                    setPadding(dp(3), dp(3), dp(3), dp(3))
                    background = weilianBg(colors.primary, dp(10).toFloat())
                    layoutParams = FrameLayout.LayoutParams(dp(20), dp(20)).apply {
                        gravity = Gravity.TOP or Gravity.END
                        topMargin = dp(4)
                        marginEnd = dp(4)
                    }
                })
            }

            row?.addView(cell)
        }

        // 末尾补空位，保持三列对齐
        val used = BackgroundStore.BUILTIN_WALLPAPERS.size
        val rem = used % 3
        if (rem != 0) {
            repeat(3 - rem) {
                row?.addView(android.view.View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, dp(92), 1f).apply {
                        marginEnd = dp(6)
                    }
                })
            }
        }

        // 展开后的网格本体
        wrap.addView(grid)

        // 版权声明
        wrap.addView(TextView(this).apply {
            text = "图片来自《崩坏：星穹铁道》官方美术与贺图，" +
                    "版权归米哈游所有，仅供个人使用，不作商业用途。"
            textSize = 10f
            setTextColor(colors.onSurfaceVariant.alpha(0.6f))
            setLineSpacing(0f, 1.4f)
            setPadding(0, dp(6), 0, 0)
        })

        return wrap
    }

    /** 背景适配方式选择 */
    private fun buildFitRow(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(8))
        }
        wrap.addView(TextView(this).apply {
            text = "适配方式"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setPadding(0, 0, 0, dp(8))
        })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cur = bg.getFor(curSlot).fit
        BackgroundStore.FIT_NAMES.forEachIndexed { idx, name ->
            val selected = idx == cur
            row.addView(TextView(this).apply {
                text = name
                textSize = 12.5f
                gravity = Gravity.CENTER
                setTextColor(if (selected) colors.onPrimary else colors.onSurfaceVariant)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                background = weilianBg(
                    if (selected) colors.primary else colors.surfaceContainerHigh,
                    dp(14).toFloat()
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                setOnClickListener {
        bg.updateFor(curSlot, fit = idx)
                    recreate()
                }
            })
        }
        wrap.addView(row)
        return wrap
    }

    private fun section(t: String): View = TextView(this).apply {        text = t
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(4), dp(20), dp(4), dp(8))
    }

    private fun card(build: (LinearLayout) -> Unit): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surface, dp(16).toFloat(),
                dp(1).toFloat(), colors.outlineVariant
            )
        }
        build(c)
        return c
    }

    private fun slider(label: String, min: Int, max: Int, cur: Int, onChange: (Int) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = WeilianTokens.Type.LABEL
            setTextColor(colors.onSurfaceVariant)
            minWidth = dp(48)
        })
        val bar = SeekBar(this).apply {
            this.max = max - min
            progress = (cur - min).coerceIn(0, max - min)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) onChange(p + min)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    val b = bg.getFor(curSlot)
                    bg.saveFor(curSlot, b.copy(blur = blurBar.progress, dim = dimBar.progress))
                }
            })
        }
        row.addView(bar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun sliderRaw(min: Int, max: Int, cur: Int, onChange: (Int) -> Unit): SeekBar =
        SeekBar(this).apply {
            this.max = max - min
            progress = cur.coerceIn(0, max - min)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) onChange(p)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

    private fun toast(m: String) {
        WeilianToast.show(this, m)
    }
}
