package chat.api.manyi.com.ui.chat

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import chat.api.manyi.com.R
import chat.api.manyi.com.core.export.ConversationMarkdownExporter
import chat.api.manyi.com.core.model.Conversation
import chat.api.manyi.com.core.store.ConversationStore
import chat.api.manyi.com.core.store.FolderStore
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianMotion
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp
import chat.api.manyi.com.ui.settings.SettingsActivity
import chat.api.manyi.com.ui.widget.WeilianRippleBackground
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 会话列表（首页）
 *
 * 版式参照 DeepSeek 官方：
 *  ① Chat With Cyrene            🔍  🗂  ⇪  ◉
 *  ② [全部对话 ▾]   1 个对话 · 0 个文件夹    ⇅
 *  ③ 图标 | 标题            刚刚
 *          ⚠ 预览文字…
 *
 * 本页承载的四项改动：
 *  · 第 23 项 对话多选：长按进入多选，顶部栏切换为「取消 / 已选 N 项 / 全选」，
 *    底部浮出圆角操作条（移动 / 删除 / 置顶），返回键优先退出多选；
 *  · 第 24 项 文件夹抽屉：以 [FolderDrawer] 取代原先两个系统弹窗，
 *    带搜索框、对话计数、长按改名删移；
 *  · 第 25 项 排序：副栏右侧的 ⇅ 按钮，字段与升降序持久化在 [SettingsStore]；
 *  · 第 27 项 主页侧导出：顶栏圆形描边按钮，支持合并成一个 .md 或按目录逐个写文件。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class ConversationListActivity : ScaledActivity() {

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var store: ConversationStore
    private lateinit var settings: SettingsStore
    private lateinit var folders: FolderStore

    private var activeFolder: String = ""   // "" = 全部
    private var query: String = ""
    private lateinit var host: LinearLayout
    private lateinit var statsText: TextView
    private lateinit var folderChip: TextView

    /** 搜索框容器，点🔍才展开 */
    private lateinit var searchWrap: LinearLayout
    private var searchOpen = false

    // ---------------- 多选状态 ----------------

    /** 是否处于多选模式 */
    private var selectMode = false

    /** 已选会话 id（LinkedHashSet 保持点选顺序，操作结果可预期） */
    private val selected = LinkedHashSet<String>()

    /** 当前列表展示的会话 id（供「全选」使用） */
    private var visibleIds: List<String> = emptyList()

    /** 当前列表的摘要缓存：点选时查置顶状态，避免每次都从磁盘重读 */
    private var summaryById: Map<String, ConversationStore.Summary> = emptyMap()

    /**
     * 背景层与涟漪层。
     *
     * 背景必须在 [onResume] 里能重新套用 —— 用户从「外观」改完壁纸返回时，
     * 这个 Activity 不会重建（只是 resume），如果只在 onCreate 里设一次，
     * 主界面就永远停在旧背景上。这正是「无法切换自定义背景」的根因。
     */
    private lateinit var bgLayer: LinearLayout
    private var rippleLayer: View? = null

    /** 行内勾选框，id -> 视图；用于点选时局部刷新，不整表重建 */
    private val rowChecks = HashMap<String, TextView>()

    /** 顶栏插槽：普通栏与多选栏在此互换 */
    private lateinit var topSlot: FrameLayout
    private lateinit var selectCountText: TextView
    private lateinit var selectAllText: TextView
    private lateinit var actionBar: LinearLayout
    private lateinit var actionPinLabel: TextView
    private lateinit var fabWrap: View

    // ---------------- 导出 ----------------

    /** 合并导出时暂存待写入的 Markdown */
    private var pendingMergedMd: String = ""
    private var pendingMergedName: String = ""

    /** 逐个导出时暂存的文件名 / 内容对 */
    private var pendingFiles: List<Pair<String, String>> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyEdgeToEdge()
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        store = ConversationStore(this)
        settings = SettingsStore(this)
        folders = FolderStore(this)

        // 恢复上次浏览的文件夹。
        //
        // 但要先校验它还在：文件夹可能被删掉了（在抽屉里删，或从别的页面删），
        // 那样会留下一个空列表 + 一个已经不存在的高亮项，看起来像「对话全丢了」。
        runCatching {
            val saved = settings.lastFolderId
            if (saved.isBlank()) {
                activeFolder = ""
            } else if (folders.list().any { it.id == saved }) {
                activeFolder = saved
            } else {
                activeFolder = ""
                settings.lastFolderId = ""
            }
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(colors.background)
        }

        // 壁纸 / 纯色 / 图片。这里必须显式传 Slot.HOME ——
        // apply 的默认参数是 Slot.CHAT，之前没传，导致主界面一直用聊天页的背景，
        // 用户改「主界面背景」怎么都不生效。
        bgLayer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        applyHomeBackground()
        root.addView(bgLayer, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // 壁纸生效时不再叠涟漪动画，避免画面过花
        rippleLayer = WeilianRippleBackground(this).apply { baseColor = colors.primary }
        rippleLayer?.visibility =
            if (usesWallpaper()) View.GONE else View.VISIBLE
        root.addView(rippleLayer, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // 顶部栏做成插槽，多选时整体替换，退出时换回
        topSlot = FrameLayout(this)
        topSlot.addView(buildTopBar())
        col.addView(topSlot)
        col.addView(buildSearchRow())
        col.addView(buildSubHeaderRow())

        host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(10), dp(96))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(host)
        }
        col.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        root.addView(col)

        fabWrap = buildFab()
        root.addView(fabWrap)

        // 多选操作条加在 FAB 之后，保证盖在最上层
        actionBar = buildActionBar()
        root.addView(actionBar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM
            marginStart = dp(WeilianTokens.Space.L)
            marginEnd = dp(WeilianTokens.Space.L)
            bottomMargin = dp(WeilianTokens.Space.XXL)
        })

        setContentView(root)
        installBackHandler()
        scheduleChannelCheckin()
    }

    /**
     * 打开应用时检查一次签到。
     *
     * 为什么放后台线程：签到是网络请求，最坏的渠道要几百毫秒，
     * 放主线程会让首页白一下。而这个动作用户完全感知不到 ——
     * 他只是打开应用，额度在背后悄悄领了。
     *
     * 三个前置条件（总开关/自动签到开关/今天没跑过）都在
     * [ChannelCheckin.runIfDue] 内部判，这里不重复。
     */
    private fun scheduleChannelCheckin() {
        Thread {
            // 续期先做：签到用的是 access_token，快过期的令牌
            // 会让签到直接 401。顺序反了就会「明明能续期却签不上」。
            runCatching {
                chat.api.manyi.com.core.auth.ChannelRefresh.refreshAllIfDue(this)
            }

            val summary = runCatching {
                chat.api.manyi.com.core.auth.ChannelCheckin.runIfDue(this)
            }.getOrNull() ?: return@Thread

            if (!summary.ranToday || !summary.hasAny) return@Thread

            // 只在有成功时才提示，全失败会打扰用户（他可能压根没在用意额度）
            val text = summary.describe()
            if (summary.successCount > 0) {
                runOnUiThread {
                    runCatching {
                        WeilianToast.ok(this, text)
                    }
                }
            }
        }.start()
    }

    /**
     * 返回键优先级：多选 > 搜索 > 默认（退出页面）。
     *
     * 走 OnBackPressedDispatcher 而不是重写 onBackPressed()：
     * 后者在 ComponentActivity 上会再次转派给 dispatcher，容易绕回自己。
     */
    private fun installBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (selectMode) {
                    exitSelectMode()
                    return
                }
                if (searchOpen) {
                    closeSearch()
                    return
                }
                // 交还给系统默认行为（结束本页）
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        })
    }

    // ---------------- 顶栏 ----------------

    /** ① 标题 + 搜索/导出/设置 图标 */
    private fun buildTopBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(12), dp(6))
        }

        bar.addView(TextView(this).apply {
            text = "Chat With Cyrene"
            textSize = 21f
            setTextColor(colors.onBackground)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.01f
            maxLines = 1
            // 标题必须能被压缩，否则会把 4 个按钮挤出屏幕。
            // ellipsize 让它在窄屏上优雅截断，而不是把按钮顶到下一行。
            ellipsize = android.text.TextUtils.TruncateAt.END
            // 给图标让位：4 个 38dp + 间距 ≈ 184dp
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = dp(6) }
        })

        bar.addView(iconButton(R.drawable.ic_search) { toggleSearch() })

        // 【11.1 第 5 项】这里原本还有一个 ic_folder 按钮，已删除。
        // 它与副栏那个「🗂 全部对话 ▾」胶囊调用的是同一个
        // showFolderDrawer(moveMode = false)，两个入口做一件事。
        // 保留胶囊：它带名字，一眼能看出当前在哪个文件夹里；
        // 顶栏那个光秃秃的图标看不出状态。

        bar.addView(outlinedCircleButton(R.drawable.ic_export_folder) { showExportSheet() })

        bar.addView(iconButton(R.drawable.ic_settings_gear) {
            startActivity(Intent(this, SettingsActivity::class.java))
        })

        return bar
    }

    /** 顶栏图标按钮：40dp 圆形，带按压回弹 */
    private fun iconButton(iconRes: Int, onClick: () -> Unit): View =
        android.widget.ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(colors.onSecondaryContainer)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = rippleBg(
                this@ConversationListActivity,
                weilianBg(
                    colors.surfaceContainerHigh,
                    dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
                ),
                colors.ripple
            )
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                marginStart = dp(8)
            }
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                onClick()
            }
        }

    /**
     * 顶栏描边圆形按钮。
     *
     * 原来这里用「完全透明底 + 1dp 细描边 + primary 色滤镜」，
     * 和其它三个实心按钮（深色底 + onSecondaryContainer 图标）完全不同：
     * 在有壁纸的页面上，细描边+浅色图标几乎糊进背景，
     * 看起来像没渲染完 —— 这就是用户截图里那个发虚的按钮。
     *
     * 现在改成和同排一致的实心圆，只把描边留着做轻微区分，
     * 保证四个按钮在任意壁纸下都同样清晰。
     */
    private fun outlinedCircleButton(iconRes: Int, onClick: () -> Unit): View =
        android.widget.ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(colors.onSecondaryContainer)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = rippleBg(
                this@ConversationListActivity,
                weilianBg(
                    colors.surfaceContainerHigh,
                    dp(WeilianTokens.Shape.FULL.toInt()).toFloat(),
                    dp(1).toFloat(),
                    colors.outlineVariant.alpha(0.6f)
                ),
                colors.ripple
            )
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                marginStart = dp(8)
            }
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                onClick()
            }
        }

    /** 多选顶栏：✕ 取消 | 已选 N 项 | 全选 */
    private fun buildSelectTopBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(8), dp(4))
        }

        // ✕ 取消
        bar.addView(TextView(this).apply {
            text = "✕"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(colors.onBackground)
            background = rippleBg(
                this@ConversationListActivity,
                weilianBg(colors.surfaceContainerHigh, dp(WeilianTokens.Shape.FULL.toInt()).toFloat()),
                colors.ripple
            )
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
            setOnClickListener { exitSelectMode() }
        })

        selectCountText = TextView(this).apply {
            text = "已选 0 项"
            textSize = 15f
            setTextColor(colors.onBackground)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        bar.addView(selectCountText)

        selectAllText = TextView(this).apply {
            text = "全选"
            textSize = 13f
            setTextColor(colors.primary)
            gravity = Gravity.CENTER
            background = rippleBg(
                this@ConversationListActivity,
                weilianBg(colors.surfaceContainer, dp(WeilianTokens.Shape.FULL.toInt()).toFloat()),
                colors.ripple
            )
            setPadding(dp(14), dp(8), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { toggleSelectAll() }
        }
        bar.addView(selectAllText)

        return bar
    }

    /** 换顶栏；两套栏高度不同，用插槽包一层避免下面的行位置跳动 */
    private fun swapTopBar(isSelect: Boolean) {
        topSlot.removeAllViews()
        topSlot.addView(if (isSelect) buildSelectTopBar() else buildTopBar())
        if (isSelect) refreshSelectionUi()
    }

    // ---------------- 搜索行 ----------------

    /** 点 🔍 后展开的搜索框（默认隐藏） */
    private fun buildSearchRow(): View {
        searchWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(2), dp(16), dp(6))
            visibility = View.GONE
        }
        val box = weilianEditText(this, colors, "搜索对话标题或内容").apply {
            setSingleLine(true)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    query = s?.toString()?.trim().orEmpty()
                    rebuild()
                }
            })
        }
        searchWrap.addView(box)
        return searchWrap
    }

    private fun toggleSearch() {
        searchOpen = !searchOpen
        if (searchOpen) {
            searchWrap.visibility = View.VISIBLE
            WeilianMotion.slideUp(searchWrap)
            (searchWrap.getChildAt(0) as? android.widget.EditText)?.requestFocus()
        } else {
            closeSearch()
        }
    }

    private fun closeSearch() {
        searchOpen = false
        query = ""
        (searchWrap.getChildAt(0) as? android.widget.EditText)?.setText("")
        searchWrap.visibility = View.GONE
        rebuild()
    }

    // ---------------- 副栏 ----------------

    /** ② [全部对话 ▾]   1 个对话 · 0 个文件夹   ⇅ */
    private fun buildSubHeaderRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(12), dp(10))
        }

        // 文件夹下拉
        folderChip = TextView(this).apply {
            textSize = 13f
            setTextColor(colors.onSurface)
            gravity = Gravity.CENTER_VERTICAL
            background = rippleBg(
                this@ConversationListActivity,
                weilianBg(
                    colors.surfaceContainer,
                    dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
                ),
                colors.ripple
            )
            setPadding(dp(12), dp(7), dp(10), dp(7))
            setOnClickListener { showFolderDrawer(moveMode = false) }
        }
        row.addView(folderChip)

        // 统计
        statsText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(colors.onSurfaceVariant)
            setPadding(dp(12), 0, dp(6), 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(statsText)

        // 排序入口（第 25 项）
        // 用 wrap_content 而不是固定 32dp：在 200% 界面缩放下固定尺寸
        // 放不下内边距，会被挤到下一行（截图里 ≡ 单独掉下去就是这个原因）。
        row.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_list_align)
            setColorFilter(colors.onSurfaceVariant)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = rippleBg(
                this@ConversationListActivity,
                weilianBg(colors.surfaceContainer, dp(WeilianTokens.Shape.FULL.toInt()).toFloat()),
                colors.ripple
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6)
                // 不能被压缩掉：它是行内最后一个元素
                minimumWidth = dp(32)
                minimumHeight = dp(32)
            }
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                showSortSheet()
            }
        })

        return row
    }

    private fun buildFab(): View {
        // 用 TextView 画 ＋，避免 ic_add 的空心 path 在部分机型上不渲染
        val fab = TextView(this).apply {
            text = "＋"
            textSize = 26f
            gravity = Gravity.CENTER
            setTextColor(colors.onPrimary)
            background = rippleBg(
                this@ConversationListActivity,
                weilianBg(
                    colors.primary,
                    dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
                ),
                colors.ripple
            )
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                // 【11.1 第 4 项】这里不再预建对话。
                //
                // 以前点＋就 store.create() 建一个空对话再进聊天页。
                // 问题是：用户点了＋、看一眼、按返回 —— 那个空对话就留在了列表里。
                // 首页那几条「你好（空对话）」全是这么攒出来的。
                //
                // 现在只带着「要落在哪个文件夹」进去，真正的 create 推迟到
                // 用户发出第一条消息时（ChatActivity.onSend 里本来就有
                // conversation == null 才创建的逻辑，正好接上）。
                openChat(null, folderId = activeFolder)
            }
        }
        val wrap = FrameLayout(this).apply {
            addView(fab, FrameLayout.LayoutParams(dp(56), dp(56)))
            layoutParams = FrameLayout.LayoutParams(dp(56), dp(56)).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                marginEnd = dp(20)
                bottomMargin = dp(24)
            }
            // 轻投影，与截图里的悬浮感一致
            elevation = dp(4).toFloat()
        }
        return wrap
    }

    override fun onResume() {
        super.onResume()
        // 从「外观」页改完背景返回时，这个页面不会重建，只会 resume。
        // 所以背景要在这里重新套用一次，否则用户看到的永远是旧背景。
        applyHomeBackground()
        rippleLayer?.visibility =
            if (usesWallpaper()) View.GONE else View.VISIBLE
        rebuild()
    }

    /**
     * 把主界面背景（壁纸 / 纯色 / 本地图片 / 主题色）刷到背景层。
     *
     * 显式传 Slot.HOME：PageBackground.apply 的默认参数是 CHAT，
     * 不传就会让主界面一直显示聊天页的配置。
     */
    private fun applyHomeBackground() {
        runCatching {
            chat.api.manyi.com.ui.design.PageBackground.apply(
                this, bgLayer, chat.api.manyi.com.ui.design.PageBackground.Slot.HOME
            )
        }
    }

    /** 主界面是否正在用壁纸（决定要不要压涟漪动画） */
    private fun usesWallpaper(): Boolean = runCatching {
        val s = chat.api.manyi.com.core.store.BackgroundStore(this)
        s.wallpaperIdFor(chat.api.manyi.com.ui.design.PageBackground.Slot.HOME).isNotBlank() ||
                s.colorPresetIdFor(chat.api.manyi.com.ui.design.PageBackground.Slot.HOME)
                    .let { it.isNotBlank() && it != "theme" } ||
                s.getFor(chat.api.manyi.com.ui.design.PageBackground.Slot.HOME).uri.isNotBlank()
    }.getOrDefault(false)

    // ---------------- 列表 ----------------

    /**
     * 过滤 + 排序，重建 / 导出共用。
     *
     * 顺序规则（第 25 项）：
     *  ① 置顶永远排最前 —— 与排序字段无关，否则「置顶」就失去意义；
     *  ② 组内按用户选择的字段与方向排。
     */
    private fun computeList(): List<ConversationStore.Summary> {
        var list = store.list().let { all ->
            when {
                // 全部对话：不筛
                activeFolder.isBlank() -> all
                // 未分组：只留 folderId 为空的
                activeFolder == FolderDrawer.UNGROUPED -> all.filter { it.folderId.isBlank() }
                // 某个具体文件夹
                else -> all.filter { it.folderId == activeFolder }
            }
        }
        if (query.isNotBlank()) {
            list = list.filter { s ->
                s.title.contains(query, ignoreCase = true) ||
                        s.preview.contains(query, ignoreCase = true) ||
                        store.load(s.id)?.messages?.any {
                            it.content.contains(query, ignoreCase = true)
                        } == true
            }
        }

        /** 中文按拼音序比较（Collator(Locale.CHINA) 自带拼音规则，不引第三方库） */
        fun zh(a: String, b: String): Int = zhCollator.compare(a, b)

        val desc = settings.sortDesc
        val byField: Comparator<ConversationStore.Summary> = when (settings.sortField) {
            "title" -> Comparator { a, b ->
                zh(
                    a.title.ifBlank { "未命名对话" },
                    b.title.ifBlank { "未命名对话" }
                )
            }
            "folder" -> {
                val order = folders.list().withIndex().associate { it.value.id to it.index }
                Comparator<ConversationStore.Summary> { a, b ->
                    val fa = order[a.folderId] ?: -1
                    val fb = order[b.folderId] ?: -1
                    if (fa != fb) fa - fb
                    else zh(
                        a.title.ifBlank { "未命名对话" },
                        b.title.ifBlank { "未命名对话" }
                    )
                }
            }
            // 默认按时间：优先 updatedAt，脏数据没有时退回 createdAt
            else -> Comparator { a, b ->
                val ta = if (a.updatedAt > 0) a.updatedAt else a.createdAt
                val tb = if (b.updatedAt > 0) b.updatedAt else b.createdAt
                ta.compareTo(tb)
            }
        }
        val inner = if (desc) byField.reversed() else byField
        return list.sortedWith(
            Comparator<ConversationStore.Summary> { a, b ->
                when {
                    a.pinned == b.pinned -> inner.compare(a, b)
                    a.pinned -> -1
                    else -> 1
                }
            }
        )
    }

    /** 中文拼音序比较器（不敏感于大小写与全半角） */
    private val zhCollator: java.text.Collator = runCatching {
        java.text.Collator.getInstance(Locale.CHINA).apply {
            strength = java.text.Collator.PRIMARY
        }
    }.getOrElse { java.text.Collator.getInstance() }

    private fun rebuild() {
        val list = computeList()
        visibleIds = list.map { it.id }
        summaryById = list.associateBy { it.id }
        // 选中的条目可能已被删除 / 过滤掉，及时剔除
        selected.retainAll(visibleIds.toSet())

        // 文件夹胶囊文字
        val curName = if (activeFolder.isBlank()) {
            "全部对话"
        } else {
            when (activeFolder) {
                FolderDrawer.UNGROUPED -> "未分组"
                else -> folders.list().firstOrNull { it.id == activeFolder }?.name ?: "全部对话"
            }
        }
        folderChip.text = "🗂  $curName  ▾"

        // 统计
        // 【11.1 修正】这里以前写的是
        //   if (activeFolder.isBlank()) list.size else store.list().size
        // 结果一进文件夹就显示全量条数（49），与上面列出的 32 条对不上，
        // 看着像筛选没生效。直接跟着当前列表走就好。
        val shownCount = list.size
        val folderCount = folders.list().size
        statsText.text = if (query.isNotBlank()) {
            "搜索「$query」· ${list.size} 条"
        } else {
            "$shownCount 个对话 · $folderCount 个文件夹"
        }

        host.removeAllViews()
        rowChecks.clear()

        if (list.isEmpty()) {
            host.addView(
                weilianEmpty(
                    this, colors, "◌",
                    if (query.isNotBlank()) "没有匹配的对话" else "还没有对话",
                    if (query.isNotBlank()) "换个关键词试试"
                    else "点右下角的 ＋ 开始，或先在设置里配置 API",
                    illustration = R.drawable.il_cyrene_flower
                )
            )
            if (selectMode) exitSelectMode()
            return
        }

        list.forEachIndexed { idx, s ->
            val row = conversationRow(s)
            host.addView(row)
            // 列表逐条错开淡入；多选模式下不铺动画，避免每次点选都闪
            if (idx < 8 && !selectMode) WeilianMotion.enterUp(row, delay = idx * 35L)
        }

        if (selectMode) refreshSelectionUi()
    }

    /**
     * 单条会话行。
     * 版式：左圆角图标 · 中间标题 + 预览 · 右侧时间。
     * 多选模式下最左再加一个圆形勾选框。
     */
    private fun conversationRow(s: ConversationStore.Summary): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(6), dp(12), dp(6), dp(12))
            // 行本身不加底色：壁纸遮罩已经保证可读性，
            // 再叠半透明底会和壁纸糊成一片，反而更难读
            background = rippleBg(
                this@ConversationListActivity,
                weilianBg(
                    0,
                    dp(WeilianTokens.Shape.SM.toInt()).toFloat()
                ),
                colors.ripple
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                if (selectMode) toggleSelect(s.id) else openChat(s.id)
            }
            setOnLongClickListener {
                // 长按进多选（第 23 项），不再弹单项菜单
                if (!selectMode) enterSelectMode(s.id)
                true
            }
        }

        // 多选勾选框
        if (selectMode) {
            val cb = TextView(this).apply {
                textSize = 13f
                gravity = Gravity.CENTER
                includeFontPadding = false
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                    topMargin = dp(10)
                    marginEnd = dp(10)
                }
            }
            rowChecks[s.id] = cb
            row.addView(cb)
            paintCheck(cb, s.id in selected)
        }

        // 左侧圆角图标
        val iconBox = FrameLayout(this).apply {
            background = weilianBg(
                colors.surfaceContainerHigh,
                dp(WeilianTokens.Shape.SM.toInt()).toFloat()
            )
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply {
                topMargin = dp(1)
                marginEnd = dp(12)
            }
            addView(android.widget.ImageView(this@ConversationListActivity).apply {
                setImageResource(R.drawable.ic_bubble)
                setColorFilter(colors.onSurfaceVariant)
                setPadding(dp(11), dp(11), dp(11), dp(11))
                layoutParams = FrameLayout.LayoutParams(dp(42), dp(42))
            })
        }
        row.addView(iconBox)

        // 中间：标题 + 预览
        val mid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (s.pinned) {
            titleRow.addView(TextView(this).apply {
                text = "★"
                textSize = 11f
                setTextColor(colors.primary)
                setPadding(0, 0, dp(4), 0)
            })
        }
        titleRow.addView(TextView(this).apply {
            text = s.title.ifBlank { "未命名对话" }
            textSize = 15f
            setTextColor(colors.onSurface)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        mid.addView(titleRow)

        // 预览：失败时前置 ⚠，文字用警示色
        val previewText = s.preview.ifBlank { "（空对话）" }
        val previewRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, 0)
        }
        if (s.lastError) {
            previewRow.addView(TextView(this).apply {
                text = "⚠"
                textSize = 12f
                setTextColor(colors.warning)
                setPadding(0, 0, dp(4), 0)
            })
        }
        previewRow.addView(TextView(this).apply {
            text = previewText
            textSize = 12.5f
            setTextColor(
                if (s.lastError) colors.warning else colors.onSurfaceVariant.alpha(0.9f)
            )
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        mid.addView(previewRow)

        row.addView(mid)

        // 右侧时间
        row.addView(TextView(this).apply {
            text = relTime(s.updatedAt)
            textSize = 11.5f
            setTextColor(colors.onSurfaceVariant.alpha(0.75f))
            gravity = Gravity.TOP or Gravity.END
            setPadding(dp(8), dp(2), dp(2), 0)
            maxLines = 1
        })

        return row
    }

    private fun relTime(ts: Long): String {
        if (ts <= 0) return ""
        val diff = System.currentTimeMillis() - ts
        return when {
            diff < 60_000 -> "刚刚"
            diff < 3_600_000 -> "${diff / 60_000} 分钟前"
            diff < 86_400_000 -> "${diff / 3_600_000} 小时前"
            diff < 2_592_000_000L -> "${diff / 86_400_000} 天前"
            else -> java.text.SimpleDateFormat(
                "MM-dd", Locale.CHINA
            ).format(Date(ts))
        }
    }

    // ---------------- 多选（第 23 项） ----------------

    private fun enterSelectMode(firstId: String) {
        if (selectMode) return
        selectMode = true
        selected.clear()
        selected.add(firstId)
        swapTopBar(true)
        rebuild()
        showActionBar()
    }

    private fun exitSelectMode() {
        if (!selectMode) return
        selectMode = false
        selected.clear()
        swapTopBar(false)
        hideActionBar()
        rebuild()
    }

    private fun toggleSelect(id: String) {
        if (id in selected) selected.remove(id) else selected.add(id)
        if (selected.isEmpty()) {
            exitSelectMode()
            return
        }
        refreshSelectionUi()
    }

    private fun toggleSelectAll() {
        if (selected.size >= visibleIds.size) {
            selected.clear()
            exitSelectMode()
            return
        }
        selected.clear()
        selected.addAll(visibleIds)
        refreshSelectionUi()
    }

    /** 只刷新勾选相关视图，不整表重建 */
    private fun refreshSelectionUi() {
        if (!selectMode) return
        rowChecks.forEach { (id, cb) -> paintCheck(cb, id in selected) }
        selectCountText.text = "已选 ${selected.size} 项"
        selectAllText.text = if (selected.size >= visibleIds.size && visibleIds.isNotEmpty()) {
            "取消全选"
        } else {
            "全选"
        }
        // 全部已置顶时，操作条上的说明改为「取消置顶」
        val allPinned = selected.isNotEmpty() && selected.all {
            summaryById[it]?.pinned == true
        }
        actionPinLabel.text = if (allPinned) "取消置顶" else "置顶"

        // 重命名只在单选时出现：4 个按钮在窄屏上会挤成一团
        actionBar.findViewWithTag<View>("rename")?.visibility =
            if (selected.size == 1) View.VISIBLE else View.GONE
    }

    /** 勾选框两种形态：空心描边圆 / 实心 primary + ✓ */
    private fun paintCheck(cb: TextView, checked: Boolean) {
        val radius = dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
        if (checked) {
            cb.text = "✓"
            cb.setTextColor(colors.onPrimary)
            cb.background = weilianBg(colors.primary, radius)
        } else {
            cb.text = ""
            cb.background = weilianBg(
                Color.TRANSPARENT,
                radius,
                dp(1).toFloat(),
                colors.outline
            )
        }
    }

    /** 底部浮出操作条：移动到文件夹 / 删除 / 置顶（单选时多给一个重命名） */
    private fun buildActionBar(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = weilianBg(
            colors.surfaceContainerHigh,
            dp(WeilianTokens.Shape.XL.toInt()).toFloat(),
            dp(1).toFloat(),
            colors.outlineVariant
        )
        setPadding(
            dp(WeilianTokens.Space.S), dp(WeilianTokens.Space.M),
            dp(WeilianTokens.Space.S), dp(WeilianTokens.Space.M)
        )
        elevation = dp(8).toFloat()
        visibility = View.GONE

        addView(actionItem(R.drawable.ic_folder, "移动到文件夹") { showFolderDrawer(moveMode = true) })
        addView(actionItem(R.drawable.ic_pin, "置顶", pinLabel = true) { togglePinSelected() })
        addView(actionItem(R.drawable.ic_trash, "删除", danger = true) { confirmDeleteSelected() })
        addView(renameActionItem())
    }

    /**
     * 操作条上的单个按钮：图标 + 文字竖排，等分宽度。
     *
     * @param pinLabel 为 true 时把文字控件记给 [actionPinLabel]，
     *                 供「置顶 / 取消置顶」实时改文案
     */
    private fun actionItem(
        iconRes: Int,
        label: String,
        danger: Boolean = false,
        pinLabel: Boolean = false,
        onClick: () -> Unit,
    ): View {
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rippleBg(
                this@ConversationListActivity,
                weilianBg(Color.TRANSPARENT, dp(WeilianTokens.Shape.MD.toInt()).toFloat()),
                colors.ripple
            )
            setPadding(0, dp(6), 0, dp(6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                onClick()
            }
        }
        val tint = if (danger) colors.error else colors.onSurface
        cell.addView(android.widget.ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(tint)
            layoutParams = LinearLayout.LayoutParams(dp(21), dp(21))
        })
        cell.addView(TextView(this).apply {
            text = label
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(tint)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
            if (pinLabel) actionPinLabel = this
        })
        return cell
    }

    /**
     * 重命名入口。
     *
     * 长按已经改为进多选，原来的单项菜单没了，这里把「重命名」保留下来：
     * 只在恰好选中 1 个对话时显示，由 [refreshSelectionUi] 控制可见性。
     */
    private fun renameActionItem(): View = actionItem(R.drawable.ic_edit, "重命名") {
        val id = selected.firstOrNull() ?: return@actionItem
        val s = store.list().firstOrNull { it.id == id }
        if (s != null) showRename(s)
    }.apply {
        visibility = View.GONE
        tag = "rename"
    }

    private fun showActionBar() {
        actionBar.visibility = View.VISIBLE
        actionBar.alpha = 0f
        actionBar.translationY = dp(28).toFloat()
        actionBar.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(WeilianTokens.Motion.NORMAL.toLong())
            .setInterpolator(WeilianTokens.Motion.ease(this))
            .start()
        // 操作条与 FAB 占同一块位置，进多选时收起 FAB
        fabWrap.visibility = View.GONE
    }

    private fun hideActionBar() {
        actionBar.animate()
            .alpha(0f)
            .translationY(dp(28).toFloat())
            .setDuration(WeilianTokens.Motion.FAST.toLong())
            .withEndAction { actionBar.visibility = View.GONE }
            .start()
        fabWrap.visibility = View.VISIBLE
    }

    /** 批量置顶：全部已置顶则批量取消，否则全部置顶 */
    private fun togglePinSelected() {
        val ids = selected.toList()
        if (ids.isEmpty()) return
        val allPinned = ids.all { summaryById[it]?.pinned == true }
        ids.forEach { store.setPinned(it, !allPinned) }
        toast(if (allPinned) "已取消置顶 ${ids.size} 项" else "已置顶 ${ids.size} 项")
        exitSelectMode()
    }

    private fun confirmDeleteSelected() {
        val ids = selected.toList()
        if (ids.isEmpty()) return
        WeilianSheetDialog.showDialog(
            activity = this,
            title = "删除 ${ids.size} 个对话",
            message = "选中的 ${ids.size} 个对话将被永久删除，不可撤销。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                ids.forEach { store.delete(it) }
                toast("已删除 ${ids.size} 个对话")
                exitSelectMode()
            },
        )
    }

    // ---------------- 排序（第 25 项） ----------------

    private fun showSortSheet() {
        val field = settings.sortField
        val desc = settings.sortDesc
        // 当前字段右侧显示方向箭头，其余留空
        fun arrow(f: String): String =
            if (field == f) (if (desc) " ↓" else " ↑") else ""

        WeilianSheetDialog.showSheet(
            activity = this,
            title = "排序方式",
            items = listOf(
                WeilianSheetDialog.Item(
                    title = "按时间",
                    subtitle = "最近更新的在前",
                    checked = field == "time",
                    trailing = arrow("time"),
                    onClick = { onSortPicked("time", defaultDesc = true) },
                ),
                WeilianSheetDialog.Item(
                    title = "按标题",
                    subtitle = "中文按拼音顺序",
                    checked = field == "title",
                    trailing = arrow("title"),
                    onClick = { onSortPicked("title", defaultDesc = false) },
                ),
                WeilianSheetDialog.Item(
                    title = "按文件夹",
                    subtitle = "先按文件夹顺序分组",
                    checked = field == "folder",
                    trailing = arrow("folder"),
                    onClick = { onSortPicked("folder", defaultDesc = false) },
                ),
            ),
            cancelText = "取消",
        )
    }

    /**
     * 选中某个字段。
     *
     * 点同一项＝切换正序/倒序；点另一项＝切换字段并采用该字段的默认方向。
     * 保存后立刻重开抽屉，让箭头与勾选跟着变 —— 否则用户看不到「已切换」。
     */
    private fun onSortPicked(field: String, defaultDesc: Boolean) {
        if (settings.sortField == field) {
            settings.sortDesc = !settings.sortDesc
        } else {
            settings.sortField = field
            settings.sortDesc = defaultDesc
        }
        rebuild()
        // 等上一个抽屉收完再开新的，避免两个 Dialog 叠在一起闪
        topSlot.postDelayed({ showSortSheet() }, WeilianTokens.Motion.NORMAL.toLong())
    }

    // ---------------- 菜单 ----------------

    private fun showRename(s: ConversationStore.Summary) {
        val input = weilianEditText(this, colors, "对话标题").apply {
            setText(s.title)
            setSelection(s.title.length)
        }
        WeilianSheetDialog.showDialog(
            activity = this,
            title = "重命名对话",
            contentCustom = input,
            confirmText = "保存",
            onConfirm = {
                val name = input.text.toString().trim()
                if (name.isNotBlank()) {
                    store.rename(s.id, name)
                    rebuild()
                }
            },
        )
        // 弹层里的输入框要主动抢焦点，键盘才会弹
        input.post {
            runCatching {
                input.requestFocus()
                (getSystemService(INPUT_METHOD_SERVICE)
                        as? android.view.inputmethod.InputMethodManager)
                    ?.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun toast(msg: String) {
        WeilianToast.show(this, msg)
    }

    /**
     * 打开聊天页。
     *
     * @param id       会话 id；传 null 表示「草稿态」——
     *                 用户还没发消息，此时不该有任何对话被创建。
     * @param folderId 草稿态下这条新对话要落进的文件夹（空 = 未分组）。
     */
    private fun openChat(id: String?, folderId: String = "") {
        startActivity(Intent(this, ChatActivity::class.java).apply {
            if (!id.isNullOrBlank()) putExtra(ChatActivity.EXTRA_CONVERSATION_ID, id)
            // 只有草稿态才需要带上归属文件夹；打开已有对话时它自己的 folderId 已存在存储里
            if (id.isNullOrBlank() && folderId.isNotBlank()) {
                putExtra(ChatActivity.EXTRA_FOLDER_ID, folderId)
            }
        })
    }

    // ---------------- 文件夹抽屉（第 24 项） ----------------

    /**
     * 打开文件夹抽屉。
     *
     * @param moveMode true = 把选中的对话移进文件夹（多选操作条调用）；
     *                 false = 切换当前浏览的文件夹（副栏胶囊 / 顶栏 🗂 调用）
     */
    private fun showFolderDrawer(moveMode: Boolean) {
        FolderDrawer(
            act = this,
            colors = colors,
            folders = folders,
            conversations = store,
            selectedId = if (moveMode) "" else activeFolder,
            moveMode = moveMode,
            onPick = { id ->
                if (moveMode) {
                    val ids = selected.toList()
                    if (ids.isEmpty()) {
                        toast("请先选择对话")
                    } else {
                        ids.forEach { store.moveToFolder(it, id) }
                        toast("已移动 ${ids.size} 个对话")
                        exitSelectMode()
                    }
                } else {
                    activeFolder = id
                    // 记住当前位置，下次进来直接回到这间屋子
                    settings.lastFolderId = id
                    rebuild()
                }
            },
            onDataChanged = { rebuild() },
        ).show()
    }

    // ---------------- 导出（第 27 项 · 主页部分） ----------------

    /** 合并导出：系统「另存为」 */
    private val createDocLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
            val md = pendingMergedMd
            if (uri == null || md.isEmpty()) return@registerForActivityResult
            writeTextTo(uri, md)
        }

    /** 逐个导出：系统目录选择器 */
    private val treeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@registerForActivityResult
            exportEachToTree(uri)
        }

    private fun showExportSheet() {
        val sum = computeList()
        if (sum.isEmpty()) {
            WeilianToast.warn(this, "当前列表没有可导出的对话")
            return
        }
        WeilianSheetDialog.showSheet(
            activity = this,
            title = "导出聊天记录（共 ${sum.size} 个对话）",
            items = listOf(
                WeilianSheetDialog.Item(
                    title = "导出当前列表全部对话",
                    subtitle = "合并成一个 .md 文件",
                    icon = R.drawable.ic_file,
                    onClick = { exportMerged(sum) },
                ),
                WeilianSheetDialog.Item(
                    title = "导出为多个文件",
                    subtitle = "选择目标目录，每个对话一个 .md",
                    icon = R.drawable.ic_folder,
                    onClick = { exportEach(sum) },
                ),
            ),
            cancelText = "取消",
        )
    }

    /** 合并导出：先在后台拼文本，再拉起「另存为」 */
    private fun exportMerged(sum: List<ConversationStore.Summary>) {
        val ids = sum.map { it.id }
        toast("正在整理 ${ids.size} 个对话…")
        Thread {
            val convs = ids.mapNotNull { store.load(it) }
            val md = ConversationMarkdownExporter.mergeMarkdown(convs)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                pendingMergedMd = md
                pendingMergedName = "微涟对话-${stamp()}.md"
                createDocLauncher.launch(pendingMergedName)
            }
        }.start()
    }

    /** 逐个导出：后台准备好文件名与内容，选完目录后逐个写入 */
    private fun exportEach(sum: List<ConversationStore.Summary>) {
        val ids = sum.map { it.id }
        toast("正在整理 ${ids.size} 个对话…")
        Thread {
            val convs = ids.mapNotNull { store.load(it) }
            val files = buildFilePairs(convs)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (files.isEmpty()) {
                    WeilianToast.warn(this, "没有可导出的内容")
                    return@runOnUiThread
                }
                pendingFiles = files
                treeLauncher.launch(null)
            }
        }.start()
    }

    /** 生成 (文件名, 内容) 列表，文件名去重 */
    private fun buildFilePairs(convs: List<Conversation>): List<Pair<String, String>> {
        val used = HashSet<String>()
        val out = ArrayList<Pair<String, String>>()
        convs.forEach { c ->
            val base = ConversationMarkdownExporter.safeFileName(c.title)
            var name = "$base.md"
            var n = 2
            while (!used.add(name)) {
                name = "$base ($n).md"
                n++
            }
            out.add(name to ConversationMarkdownExporter.toMarkdown(c))
        }
        return out
    }

    /**
     * 把文件逐个写进用户选定的目录。
     *
     * 不用 DocumentFile（项目未引入 androidx.documentfile），
     * 走平台自带的 DocumentsContract 即可，minSdk 25 完全可用。
     */
    private fun exportEachToTree(treeUri: Uri) {
        val files = pendingFiles
        if (files.isEmpty()) return
        Thread {
            var ok = 0
            var fail = 0
            val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            if (docId == null) {
                runOnUiThread { toast("无法访问所选目录") }
                return@Thread
            }
            val dirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            files.forEach { (name, md) ->
                val written = runCatching {
                    // 部分文件管理器不认 text/markdown，退回 text/plain 再试一次
                    val uri = DocumentsContract.createDocument(
                        contentResolver, dirUri, "text/markdown", name
                    ) ?: DocumentsContract.createDocument(
                        contentResolver, dirUri, "text/plain", name
                    )
                    val out = uri?.let { contentResolver.openOutputStream(it) }
                        ?: return@runCatching false
                    // UTF-8 无 BOM：String.toByteArray 不会写 BOM
                    out.use { it.write(md.toByteArray(Charsets.UTF_8)) }
                    true
                }.getOrDefault(false)
                if (written) ok++ else fail++
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when {
                    ok > 0 && fail == 0 -> WeilianToast.ok(this, "已导出 $ok 个文件")
                    ok > 0 -> WeilianToast.warn(this, "已导出 $ok 个，$fail 个失败")
                    else -> WeilianToast.error(this, "导出失败，换个目录试试")
                }
            }
        }.start()
    }

    /** 写入单个 Uri（合并导出用） */
    private fun writeTextTo(uri: Uri, md: String) {
        Thread {
            val ok = runCatching {
                contentResolver.openOutputStream(uri)?.use {
                    it.write(md.toByteArray(Charsets.UTF_8))
                } ?: return@runCatching false
                true
            }.getOrDefault(false)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (ok) {
                    WeilianToast.ok(this, "已导出到所选位置")
                } else {
                    WeilianToast.error(this, "写入失败，换个位置再试")
                }
            }
        }.start()
    }

    private fun stamp(): String =
        SimpleDateFormat("yyyyMMdd-HHmm", Locale.CHINA).format(Date())
}
