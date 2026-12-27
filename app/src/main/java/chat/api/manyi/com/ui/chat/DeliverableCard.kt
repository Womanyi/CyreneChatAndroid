package chat.api.manyi.com.ui.chat

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import chat.api.manyi.com.R
import chat.api.manyi.com.core.model.Deliverable
import chat.api.manyi.com.core.model.ToolStepRecord
import chat.api.manyi.com.core.workspace.WorkspaceFs
import chat.api.manyi.com.core.workspace.WorkspaceStore
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.WeilianSheetDialog
import chat.api.manyi.com.ui.design.component.WeilianToast
import chat.api.manyi.com.ui.design.component.rippleBg
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.dp
import java.io.File

/**
 * 交付文件卡片与工具步骤条
 *
 * ## 为什么单独抽一个文件
 *
 * 这两块 UI 会同时出现在两处：
 *  · 流式过程中（实时显示模型正在做什么）
 *  · 历史消息里（重进对话后回看它当时交付了什么）
 *
 * 写两份必然走样，所以统一成一个构建器，谁要谁来取。
 *
 * ## 交付卡片的交互
 *
 * DSH 的做法是「文件就在那儿，点一下直接打开」。
 * 这里对齐同一个体验：
 *  · 点卡片 → 用系统默认应用打开
 *  · 长按 → 弹出详情（路径、大小）
 *
 * 打开靠 FileProvider。**不能**直接 `file://` ——
 * Android 7 起会抛 FileUriExposedException，而且工作区在应用私有目录里，
 * 别的应用本来也读不到，必须借 FileProvider 授权。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object DeliverableCard {

    /**
     * 构建一个交付物卡片。
     *
     * @param workspaceId 这个文件在哪个工作区里（打开时要用它拼真实路径）
     */
    fun build(
        act: Activity,
        colors: WeilianTokens.Colors,
        workspaceId: String,
        d: Deliverable,
    ): View {
        val ext = d.ext.ifBlank { "file" }
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rippleBg(
                act,
                weilianBg(
                    colors.surfaceContainerHigh,
                    act.dp(WeilianTokens.Shape.MD.toInt()).toFloat()
                ),
                colors.ripple,
            )
            setPadding(act.dp(12), act.dp(10), act.dp(12), act.dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = act.dp(6) }
        }

        // 左侧：扩展名方块。比通用文件图标更有辨识度 ——
        // 一眼能看出交付的是 md 还是 py。
        row.addView(TextView(act).apply {
            text = ext.uppercase().take(4)
            textSize = 9.5f
            gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(colors.onPrimaryContainer)
            background = weilianBg(
                colors.primaryContainer,
                act.dp(WeilianTokens.Shape.SM.toInt()).toFloat()
            )
            layoutParams = LinearLayout.LayoutParams(act.dp(38), act.dp(38))
                .apply { marginEnd = act.dp(10) }
        })

        // 中间：文件名 + 大小
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        box.addView(TextView(act).apply {
            text = d.name.ifBlank { d.path }
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
        box.addView(TextView(act).apply {
            text = WorkspaceFs.humanSize(d.bytes)
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.8f))
            includeFontPadding = false
            setPadding(0, act.dp(2), 0, 0)
        })
        row.addView(box)

        // 右侧：打开按钮
        row.addView(TextView(act).apply {
            text = "打开"
            textSize = 12f
            setTextColor(colors.primary)
            setPadding(act.dp(10), act.dp(6), act.dp(4), act.dp(6))
        })

        row.setOnClickListener {
            openWorkspaceFile(act, workspaceId, d.path)
        }
        row.setOnLongClickListener {
            chat.api.manyi.com.ui.design.component.WeilianSheetDialog.showSheet(
                activity = act,
                title = d.name,
                items = listOf(
                    chat.api.manyi.com.ui.design.component.WeilianSheetDialog.Item(
                        title = "打开",
                        icon = R.drawable.ic_file,
                        onClick = { openWorkspaceFile(act, workspaceId, d.path) },
                    ),
                    chat.api.manyi.com.ui.design.component.WeilianSheetDialog.Item(
                        title = "路径",
                        subtitle = d.path,
                        icon = R.drawable.ic_folder,
                        onClick = {},
                    ),
                ),
            )
            true
        }
        return row
    }

    /**
     * 用系统应用打开工作区里的一个文件。
     *
     * 两个前提缺一不可：
     *  ① 文件必须真实存在（模型可能说过要写但失败了）
     *  ② 必须经 FileProvider 授权，否则接收方拿不到读权限
     */
    fun openWorkspaceFile(act: Activity, workspaceId: String, relPath: String) {
        runCatching {
            val store = WorkspaceStore(act)
            val fs = WorkspaceFs(store, workspaceId)
            val f = fs.resolve(relPath)
            if (!f.isFile) {
                WeilianToast.warn(act, "文件已经不在了：$relPath")
                return
            }
            val uri: Uri = FileProvider.getUriForFile(
                act,
                "${act.packageName}.fileprovider",
                f,
            )
            val mime = MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(f.extension.lowercase())
                ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            act.startActivity(Intent.createChooser(intent, "用其他应用打开"))
        }.onFailure {
            WeilianToast.warn(act, "打不开这个文件：${it.message?.take(40)}")
        }
    }

    /**
     * 构建工具步骤时间线（历史消息里）。
     *
     * 直接用 [ToolTimeline] —— 和流式期间的显示保持同一种视觉语言，
     * 否则「当时看到的」和「回看时的」长得不一样，用户会以为记错了。
     */
    fun buildSteps(
        act: Activity,
        colors: WeilianTokens.Colors,
        steps: List<ToolStepRecord>,
    ): View = ToolTimeline.build(
        act = act,
        colors = colors,
        steps = steps,
        running = null,
    )
}
