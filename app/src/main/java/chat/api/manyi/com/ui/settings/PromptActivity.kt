package chat.api.manyi.com.ui.settings

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.R
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianMotion
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp

/**
 * 系统提示词编辑页
 *
 * 提供三件事：
 *  · 直接编辑并保存
 *  · 一键清除（保存空串，即不使用任何提示词）
 *  · 一键恢复默认（还原成内置的昔涟人格）
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class PromptActivity : ScaledActivity() {

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var settings: SettingsStore
    private lateinit var editor: EditText
    private lateinit var statusText: TextView
    private lateinit var saveBtn: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        applyEdgeToEdge()
        settings = SettingsStore(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }

        val topWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        topWrap.addView(weilianTopBar(
            this, colors, "系统提示词",
            onBack = { finish() },
        ))
        root.addView(topWrap)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }
        scroll.addView(col)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // ---- 说明 ----
        col.addView(TextView(this).apply {
            text = "这段文字会作为 system 消息附加到每次请求，用来设定模型的说话方式。" +
                    "留空则完全不发送，模型会用它自己的默认人格。"
            textSize = 12.5f
            setTextColor(colors.onSurfaceVariant)
            setLineSpacing(0f, 1.5f)
            setPadding(dp(2), dp(4), dp(2), dp(12))
        })

        // ---- 状态标签 ----
        statusText = TextView(this).apply {
            textSize = 11.5f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = weilianBg(colors.surfaceContainerHigh, dp(11).toFloat())
        }
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        statusRow.addView(statusText)
        col.addView(statusRow)

        // ---- 编辑区 ----
        editor = EditText(this).apply {
            setText(settings.systemPrompt)
            textSize = WeilianTokens.Type.BODY_SMALL
            setTextColor(colors.onSurface)
            setHintTextColor(colors.onSurfaceVariant)
            hint = "留空则不发送系统提示词…"
            gravity = Gravity.TOP or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 12
            maxLines = 40
            setLineSpacing(0f, 1.45f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = weilianBg(
                colors.surfaceContainer, dp(14).toFloat(),
                dp(1).toFloat(), colors.outlineVariant
            )
            setTextIsSelectable(true)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    updateStatus()
                }
            })
        }
        col.addView(editor, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // ---- 字数 ----
        col.addView(TextView(this).apply {
            text = "${editor.text.length} 字"
            textSize = 11f
            setTextColor(colors.onSurfaceVariant.alpha(0.7f))
            gravity = Gravity.END
            setPadding(0, dp(4), dp(2), dp(14))
            editor.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    setText("${s?.length ?: 0} 字")
                }
            })
        })

        // ---- 保存 ----
        saveBtn = weilianButton(this, colors, "保存").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
            ).apply { bottomMargin = dp(10) }
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                settings.systemPrompt = editor.text.toString()
                toast("已保存")
                updateStatus()
            }
        }
        col.addView(saveBtn)

        // ---- 一键恢复默认 ----
        col.addView(weilianButton(this, colors, "恢复默认（昔涟人格）", primary = false).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
            ).apply { bottomMargin = dp(10) }
            setTextColor(colors.primary)
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                confirmRestore()
            }
        })

        // ---- 一键清除 ----
        col.addView(weilianButton(this, colors, "清空提示词", primary = false).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
            )
            setTextColor(colors.error)
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                confirmClear()
            }
        })

        setContentView(root)
        updateStatus()
    }

    /** 更新顶部状态标签（默认 / 已自定义 / 已清空） */
    private fun updateStatus() {
        if (!::statusText.isInitialized) return
        val cur = if (::editor.isInitialized) editor.text.toString() else settings.systemPrompt
        val text: String
        val bg: Int
        val fg: Int
        when {
            cur.isBlank() -> {
                text = "已清空 · 不发送系统提示词"
                bg = colors.surfaceContainerHigh
                fg = colors.onSurfaceVariant
            }
            cur.trim() == SettingsStore.DEFAULT_SYSTEM_PROMPT.trim() -> {
                text = "使用默认（昔涟人格）"
                bg = colors.primaryContainer.alpha(0.6f)
                fg = colors.primary
            }
            else -> {
                text = "已自定义"
                bg = colors.surfaceContainerHigh
                fg = colors.onSurfaceVariant
            }
        }
        statusText.text = text
        statusText.setTextColor(fg)
        statusText.background = weilianBg(bg, dp(11).toFloat())
    }

    private fun confirmRestore() {
        if (editor.text.toString().trim() == SettingsStore.DEFAULT_SYSTEM_PROMPT.trim()) {
            toast("当前已是默认设定")
            return
        }
        WeilianSheetDialog.showDialog(
            this,
            title = "恢复默认提示词",
            message = "将用内置的「昔涟」人格覆盖当前编辑框内容。\n保存后对之后的新对话生效。\n\n确定恢复吗？",
            confirmText = "恢复",
            cancelText = "取消",
        ) {
            // 只写入编辑框，等用户确认保存；同时直接落盘更省事
            editor.setText(SettingsStore.DEFAULT_SYSTEM_PROMPT)
            editor.setSelection(editor.text.length)
            settings.restoreDefaultSystemPrompt()
            updateStatus()
            toast("已恢复默认，记得点保存")
        }
    }

    private fun confirmClear() {
        if (editor.text.isNullOrBlank()) {
            toast("已经是空的了")
            return
        }
        WeilianSheetDialog.showDialog(
            this,
            title = "清空提示词",
            message = "清空后不再发送系统提示词，模型会用它自己的默认人格回答。\n\n确定清空吗？",
            confirmText = "清空",
            cancelText = "取消",
            danger = true,
        ) {
            editor.setText("")
            settings.clearSystemPrompt()
            updateStatus()
            toast("已清空")
        }
    }

    private fun toast(msg: String) {
        WeilianToast.show(this, msg)
    }
}
