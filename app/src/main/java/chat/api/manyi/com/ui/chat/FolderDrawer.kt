package chat.api.manyi.com.ui.chat

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.R
import chat.api.manyi.com.core.model.ChatFolder
import chat.api.manyi.com.core.store.ConversationStore
import chat.api.manyi.com.core.store.FolderStore
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.WeilianSheetDialog
import chat.api.manyi.com.ui.design.component.WeilianToast
import chat.api.manyi.com.ui.design.component.rippleBg
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.component.weilianEditText
import chat.api.manyi.com.ui.design.dp

/**
 * 文件夹抽屉（清单第 24 项）
 *
 * 为什么不用 [WeilianSheetDialog.showSheet]：
 * 那个是「纯菜单」，结构固定为 标题 + 若干行 + 取消，
 * 而这里需要搜索框、可滚动的带计数列表、底部新建入口，
 * 已经超出菜单的表达范围，所以按它同一套视觉规范自建面板：
 *  · 顶角圆角 [WeilianTokens.Shape.XL]、底角方角
 *  · 顶部拖拽把手
 *  · 底色 colors.surfaceContainer
 *  · 高度固定为屏高 70%，列表自适应滚动
 *
 * 颜色全部运行时从 WeilianTokens.Colors 取，深色 / 任意主题色下都正确。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class FolderDrawer(
    private val act: Activity,
    private val colors: WeilianTokens.Colors,
    private val folders: FolderStore,
    private val conversations: ConversationStore,
    /**
     * 当前选中的文件夹 id。
     *
     * 三个取值要分清：
     *  · `""`          → 全部对话（不筛选）
     *  · [UNGROUPED]   → 只看未分组的对话
     *  · 其他          → 某个具体文件夹的 id
     */
    selectedId: String,
    /**
     * true = 多选后「移动到文件夹」模式：
     * 标题改为「移动到文件夹」，首项文案改为「移出文件夹」；
     * false = 普通浏览模式，首项是「全部对话」，第二项是「未分组」。
     */
    private val moveMode: Boolean = false,
    /** 选中某一项（"" = 全部对话 / 移出文件夹；[UNGROUPED] = 未分组） */
    private val onPick: (String) -> Unit,
    /** 文件夹增删改后通知宿主刷新列表与胶囊文字 */
    private val onDataChanged: () -> Unit,
) {

    companion object {
        /**
         * 「未分组」哨兵值。
         *
         * 不能直接用 `""` —— 那个已经被「全部对话」占了。
         * 用一个不可能与 UUID 撞车的字符串，宿主拿到后按它筛选即可。
         */
        const val UNGROUPED = "__ungrouped__"
    }

    private var selected: String = selectedId
    private var filter: String = ""
    private var dialog: Dialog? = null
    private lateinit var listHost: LinearLayout

    fun show(): Dialog? {
        if (act.isFinishing || act.isDestroyed) return null

        val dlg = Dialog(act, android.R.style.Theme_Translucent_NoTitleBar)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCanceledOnTouchOutside(true)

        val wrap = FrameLayout(act)
        val scrim = View(act).apply {
            setBackgroundColor(0x99000000.toInt())
            alpha = 0f
            setOnClickListener { dlg.dismiss() }
        }
        wrap.addView(scrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val panel = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surfaceContainer,
                0f
            ).apply {
                // 顶角 XL、底角 0
                cornerRadii = floatArrayOf(
                    act.dp(WeilianTokens.Shape.XL.toInt()).toFloat(),
                    act.dp(WeilianTokens.Shape.XL.toInt()).toFloat(),
                    act.dp(WeilianTokens.Shape.XL.toInt()).toFloat(),
                    act.dp(WeilianTokens.Shape.XL.toInt()).toFloat(),
                    0f, 0f, 0f, 0f
                )
            }
            translationY = act.dp(48).toFloat()
            alpha = 0f
        }

        // ① 拖拽把手
        panel.addView(frameHandle())

        // ② 标题
        panel.addView(TextView(act).apply {
            text = if (moveMode) "移动到文件夹" else "选择文件夹"
            textSize = WeilianTokens.Type.BODY_LARGE
            setTextColor(colors.onSurface)
            typeface = android.graphics.Typeface.create(
                android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD
            )
            includeFontPadding = false
            setPadding(
                act.dp(WeilianTokens.Space.XL), act.dp(WeilianTokens.Space.XS),
                act.dp(WeilianTokens.Space.XL), act.dp(WeilianTokens.Space.M)
            )
        })

        // ③ 搜索框（实时过滤文件夹名）
        panel.addView(weilianEditText(act, colors, "搜索文件夹").apply {
            setSingleLine(true)
            setPadding(act.dp(14), act.dp(9), act.dp(14), act.dp(9))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    filter = s?.toString()?.trim().orEmpty()
                    render()
                }
            })
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = act.dp(WeilianTokens.Space.XL)
                marginEnd = act.dp(WeilianTokens.Space.XL)
                bottomMargin = act.dp(WeilianTokens.Space.S)
            }
        })

        // ④ 可滚动列表
        listHost = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                act.dp(WeilianTokens.Space.M), act.dp(WeilianTokens.Space.XS),
                act.dp(WeilianTokens.Space.M), act.dp(WeilianTokens.Space.S)
            )
        }
        val scroll = ScrollView(act).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = true
            addView(listHost)
        }
        panel.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // ⑤ 底部「＋ 新建文件夹」
        panel.addView(View(act).apply {
            setBackgroundColor(colors.outlineVariant.alpha(0.5f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1
            ).apply {
                marginStart = act.dp(WeilianTokens.Space.L)
                marginEnd = act.dp(WeilianTokens.Space.L)
            }
        })
        panel.addView(newFolderButton())

        // 面板按屏高 70% 固定高度，列表自适应滚动
        val panelH = (act.resources.displayMetrics.heightPixels * 0.70f).toInt()
        wrap.addView(panel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, panelH
        ).apply { gravity = Gravity.BOTTOM })

        dlg.setContentView(wrap)

        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = Color.TRANSPARENT
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }

        dlg.setOnShowListener {
            scrim.animate().alpha(1f)
                .setDuration(WeilianTokens.Motion.FAST.toLong()).start()
            panel.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(WeilianTokens.Motion.SLOW.toLong())
                .setInterpolator(WeilianTokens.Motion.ease(act))
                .start()
        }

        // 底部避开导航栏，否则最后一行会被系统条盖住
        applyBottomInset(panel)

        dialog = dlg
        render()
        dlg.show()
        return dlg
    }

    // ---------------- 列表 ----------------

    private fun render() {
        listHost.removeAllViews()

        val counts = runCatching { conversations.list() }
            .getOrDefault(emptyList())
            .groupingBy { it.folderId }
            .eachCount()
        val total = counts.values.sum()
        val dirs = folders.list().filter {
            filter.isBlank() || it.name.contains(filter, ignoreCase = true)
        }

        if (moveMode) {
            // 移动模式：首项是「移出文件夹」，此时不需要「全部对话」这个伪项
            listHost.addView(folderRow(
                id = "",
                name = "未分类 / 移出文件夹",
                count = counts[""] ?: 0,
                folder = null,
            ))
        } else {
            // 浏览模式：
            //  ① 全部对话 —— 所有文件夹 + 未分组的总数
            //  ② 未分组   —— 只算 folderId 为空的（【11.1 第 3 项】新增）
            //     长按可以直接打开未分组的工作区（12.3）
            //  ③ 各文件夹
            listHost.addView(folderRow(
                id = "",
                name = "全部对话",
                count = total,
                folder = null,
                showCheck = false,
            ))
            val ungroupedRow = folderRow(
                id = UNGROUPED,
                name = "未分组",
                count = counts[""] ?: 0,
                folder = null,
                showCheck = true,
            )
            // 长按「未分组」= 打开它的工作区。
            // 未分组也在写文件（默认落到 _default 那块地盘），
            // 不给入口的话那些文件就成了「看不见也管不了」的黑洞。
            ungroupedRow.setOnLongClickListener {
                runCatching {
                    act.startActivity(
                        android.content.Intent(act, WorkspaceActivity::class.java).apply {
                            putExtra(
                                WorkspaceActivity.EXTRA_WORKSPACE_ID,
                                chat.api.manyi.com.core.workspace.WorkspaceStore.DEFAULT_ID,
                            )
                            putExtra(WorkspaceActivity.EXTRA_TITLE, "未分组工作区")
                        }
                    )
                }.onFailure {
                    WeilianToast.warn(act, "打不开工作区：${it.message?.take(30)}")
                }
                true
            }
            listHost.addView(ungroupedRow)
        }

        if (dirs.isEmpty()) {
            listHost.addView(TextView(act).apply {
                text = if (filter.isNotBlank()) "没有匹配的文件夹" else "还没有文件夹，点下方新建一个"
                textSize = WeilianTokens.Type.LABEL
                setTextColor(colors.onSurfaceVariant.alpha(0.85f))
                gravity = Gravity.CENTER
                includeFontPadding = false
                setPadding(0, act.dp(WeilianTokens.Space.XXXL), 0, act.dp(WeilianTokens.Space.XXXL))
            })
        } else {
            dirs.forEach { f ->
                listHost.addView(folderRow(
                    id = f.id,
                    name = f.name,
                    count = counts[f.id] ?: 0,
                    folder = f,
                ))
            }
        }
    }

    /** 一行：文件夹图标 + 名称 + 对话数 + 选中 ✓ */
    private fun folderRow(
        id: String,
        name: String,
        count: Int,
        folder: ChatFolder?,
        /**
         * 是否显示自己的 ✓。
         *
         * 「全部对话」永远不显示 ✓ —— 它不是一处归属，而是「全都要」的视图。
         * 否则用户会以为「所有对话都属于全部对话这个文件夹」。
         */
        showCheck: Boolean = true,
    ): View {
        val isSelected = !moveMode && showCheck && id == selected
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rippleBg(
                act,
                weilianBg(
                    if (isSelected) colors.primaryContainer else Color.TRANSPARENT,
                    act.dp(WeilianTokens.Shape.SM.toInt()).toFloat()
                ),
                colors.ripple
            )
            setPadding(
                act.dp(WeilianTokens.Space.M), act.dp(WeilianTokens.Space.M),
                act.dp(WeilianTokens.Space.M), act.dp(WeilianTokens.Space.M)
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = act.dp(2) }
        }

        // 图标
        row.addView(android.widget.ImageView(act).apply {
            setImageResource(R.drawable.ic_folder)
            setColorFilter(if (isSelected) colors.primary else colors.onSurfaceVariant)
            layoutParams = LinearLayout.LayoutParams(
                act.dp(22), act.dp(22)
            ).apply { marginEnd = act.dp(WeilianTokens.Space.M) }
        })

        // 名称 + 计数
        val textBox = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textBox.addView(TextView(act).apply {
            text = name
            textSize = WeilianTokens.Type.BODY
            setTextColor(if (isSelected) colors.onPrimaryContainer else colors.onSurface)
            includeFontPadding = false
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = if (isSelected) android.graphics.Typeface.create(
                android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD
            ) else android.graphics.Typeface.DEFAULT
        })
        textBox.addView(TextView(act).apply {
            text = "$count 个对话"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(
                if (isSelected) colors.onPrimaryContainer.alpha(0.75f)
                else colors.onSurfaceVariant.alpha(0.75f)
            )
            includeFontPadding = false
            setPadding(0, act.dp(3), 0, 0)
        })
        row.addView(textBox)

        // 选中 ✓
        if (isSelected) {
            row.addView(TextView(act).apply {
                text = "✓"
                textSize = WeilianTokens.Type.BODY_LARGE
                setTextColor(colors.primary)
                includeFontPadding = false
                setPadding(act.dp(10), 0, act.dp(4), 0)
            })
        }

        row.setOnClickListener {
            selected = id
            dialog?.dismiss()
            // 【12.3 修正】这里**不能**把 UNGROUPED 还原成空串。
            //
            // 曾经写了 `if (id == UNGROUPED) "" else id`，本意是「宿主不用认识
            // 这个魔法字符串」，结果宿主收到 "" 就当成「全部对话」——
            // 点「未分组」跳回全部，等于这个入口根本不存在。
            //
            // 空串在宿主那里已经被「全部对话」占用了，两者必须区分开。
            // 移动模式下 UNGROUPED 不参与（那里首项的 id 本来就是 ""）。
            onPick(id)
        }

        // 长按：重命名 / 删除 / 上移 / 下移（「全部对话」是虚拟项，不参与）
        if (folder != null) {
            row.setOnLongClickListener {
                showFolderActions(folder)
                true
            }
        }
        return row
    }

    // ---------------- 文件夹操作 ----------------

    /**
     * 打开这个文件夹对应的工作区（12.1）。
     *
     * 从主页就能直接进「这块地盘」，不用先开一个对话再点菜单 ——
     * 想整理文件的人本来就该有这条直路。
     */
    private fun openWorkspace(f: ChatFolder) {
        runCatching {
            val i = android.content.Intent(act, WorkspaceActivity::class.java).apply {
                putExtra(WorkspaceActivity.EXTRA_WORKSPACE_ID, f.id)
                putExtra(WorkspaceActivity.EXTRA_TITLE, f.name)
            }
            act.startActivity(i)
        }.onFailure {
            WeilianToast.warn(act, "打不开工作区：${it.message?.take(30)}")
        }
    }

    private fun showFolderActions(f: ChatFolder) {
        WeilianSheetDialog.showSheet(
            activity = act,
            title = f.name,
            items = listOf(
                WeilianSheetDialog.Item(
                    title = "打开工作区",
                    subtitle = "查看这个文件夹里的文件",
                    icon = R.drawable.ic_folder,
                    onClick = { openWorkspace(f) },
                ),
                WeilianSheetDialog.Item(
                    title = "重命名",
                    icon = R.drawable.ic_edit,
                    onClick = { renameFolder(f) },
                ),
                WeilianSheetDialog.Item(
                    title = "上移",
                    icon = R.drawable.ic_chevron_up,
                    onClick = { folders.move(f.id, -1); afterFolderChanged() },
                ),
                WeilianSheetDialog.Item(
                    title = "下移",
                    icon = R.drawable.ic_chevron_down,
                    onClick = { folders.move(f.id, 1); afterFolderChanged() },
                ),
                WeilianSheetDialog.Item(
                    title = "删除文件夹",
                    subtitle = "里面的对话会回到「全部」，不会删除对话",
                    icon = R.drawable.ic_trash,
                    danger = true,
                    onClick = { confirmDeleteFolder(f) },
                ),
            ),
        )
    }

    private fun renameFolder(f: ChatFolder) {
        val input = weilianEditText(act, colors, "文件夹名称").apply {
            setText(f.name)
            setSelection(f.name.length)
        }
        WeilianSheetDialog.showDialog(
            activity = act,
            title = "重命名文件夹",
            contentCustom = input,
            confirmText = "保存",
            onConfirm = {
                val name = input.text.toString().trim()
                if (name.isNotBlank()) {
                    folders.rename(f.id, name)
                    afterFolderChanged()
                }
            },
        )
        focusInput(input)
    }

    private fun confirmDeleteFolder(f: ChatFolder) {
        WeilianSheetDialog.showDialog(
            activity = act,
            title = "删除文件夹",
            message = "「${f.name}」内的对话会回到「全部」，不会被删除。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                folders.delete(f.id)
                // 删掉的正是当前选中的，回到全部
                if (selected == f.id) {
                    selected = ""
                    onPick("")
                }
                afterFolderChanged()
            },
        )
    }

    private fun newFolderButton(): View = TextView(act).apply {
        text = "＋ 新建文件夹"
        textSize = WeilianTokens.Type.BODY
        gravity = Gravity.CENTER
        setTextColor(colors.primary)
        includeFontPadding = false
        background = rippleBg(
            act,
            weilianBg(
                Color.TRANSPARENT,
                act.dp(WeilianTokens.Shape.MD.toInt()).toFloat()
            ),
            colors.ripple
        )
        setPadding(0, act.dp(16), 0, act.dp(16))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = act.dp(WeilianTokens.Space.S)
            marginEnd = act.dp(WeilianTokens.Space.S)
            topMargin = act.dp(WeilianTokens.Space.XS)
        }
        setOnClickListener { createFolder() }
    }

    private fun createFolder() {
        val input = weilianEditText(act, colors, "文件夹名称")
        WeilianSheetDialog.showDialog(
            activity = act,
            title = "新建文件夹",
            contentCustom = input,
            confirmText = "创建",
            onConfirm = {
                val name = input.text.toString().trim()
                if (name.isNotBlank()) {
                    folders.add(name)
                    afterFolderChanged()
                }
            },
        )
        focusInput(input)
    }

    /** 弹层里的输入框需要主动抢焦点，否则键盘不弹 */
    private fun focusInput(input: View) {
        input.post {
            runCatching {
                input.requestFocus()
                (act.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                        as? android.view.inputmethod.InputMethodManager)
                    ?.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    /** 文件夹数据变了：刷新抽屉自身 + 通知宿主 */
    private fun afterFolderChanged() {
        render()
        onDataChanged()
    }

    // ---------------- 小工具 ----------------

    private fun frameHandle(): View = FrameLayout(act).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, act.dp(22)
        )
        addView(View(act).apply {
            background = weilianBg(colors.outlineVariant, act.dp(2).toFloat())
            layoutParams = FrameLayout.LayoutParams(act.dp(36), act.dp(4))
                .apply { gravity = Gravity.CENTER }
        })
    }

    private fun applyBottomInset(panel: View) {
        runCatching {
            val id = act.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            val h = if (id > 0) act.resources.getDimensionPixelSize(id) else 0
            panel.setPadding(0, 0, 0, h)
        }
    }
}
