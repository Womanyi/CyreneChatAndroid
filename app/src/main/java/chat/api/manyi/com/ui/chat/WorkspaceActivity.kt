package chat.api.manyi.com.ui.chat

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import chat.api.manyi.com.R
import chat.api.manyi.com.core.workspace.WorkspaceFs
import chat.api.manyi.com.core.workspace.WorkspaceStore
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.WeilianSheetDialog
import chat.api.manyi.com.ui.design.component.WeilianToast
import chat.api.manyi.com.ui.design.component.rippleBg
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.dp
import chat.api.manyi.com.ui.design.component.weilianEmpty
import java.io.File

/**
 * 工作区文件浏览
 *
 * 对齐 DSH 的「快捷打开工作区」：模型写了什么，用户能直接看见、能点开。
 *
 * ## 为什么必须有这个页面
 *
 * 交付文件卡片只显示「这一轮写了哪些」。但工作区是个目录树，
 * 模型可能建了十来个文件、分了好几层子目录 —— 光靠气泡里的卡片
 * 既看不全、也没法管理（想删掉模型留下的垃圾文件怎么办？）。
 *
 * 所以需要一个真正的文件浏览器：能进子目录、能打开文件、能删除、
 * 能看总占用。
 *
 * ## 路径安全
 *
 * 这个页面同样走 [WorkspaceFs]，不自己拼 File。
 * 即便这里是自家 UI，也不该有第二套路径逻辑 ——
 * 两套逻辑迟早会不一致，而那正是漏洞的来源。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class WorkspaceActivity : ScaledActivity() {

    companion object {
        const val EXTRA_WORKSPACE_ID = "workspace_id"
        const val EXTRA_TITLE = "workspace_title"
    }

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var store: WorkspaceStore
    private lateinit var fs: WorkspaceFs
    private lateinit var workspaceId: String
    private lateinit var listHost: LinearLayout
    private lateinit var pathBar: TextView

    /** 当前所在子目录（相对工作区根） */
    private var currentPath: String = ""

    /**
     * 多选模式：选中的文件相对路径（13.3）。
     *
     * 空 = 不在多选模式；非空 = 多选模式生效。
     */
    private val selected = linkedSetOf<String>()

    /**
     * 多选模式下方的计数文案（13.3）。
     *
     * 直接持引用，不用 findViewById —— 免得再申请一个 id 资源。
     */
    private var selectCountTv: TextView? = null

    /** 多选模式下方的操作条 */
    private var selectBar: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)

        store = WorkspaceStore(this)
        workspaceId = intent.getStringExtra(EXTRA_WORKSPACE_ID)?.takeIf { it.isNotBlank() }
            ?: WorkspaceStore.DEFAULT_ID
        fs = WorkspaceFs(store, workspaceId)

        buildUi()
        refresh()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }

        // ---- 顶栏 ----
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(8))
        }
        bar.addView(TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(colors.onBackground)
            setPadding(dp(8), dp(4), dp(14), dp(4))
            setOnClickListener { finish() }
        })
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleBox.addView(TextView(this).apply {
            text = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "工作区"
            textSize = 17f
            setTextColor(colors.onBackground)
            includeFontPadding = false
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        // 路径面包屑：一眼知道自己在第几层
        pathBar = TextView(this).apply {
            textSize = 11.5f
            setTextColor(colors.onSurfaceVariant)
            includeFontPadding = false
            setPadding(0, dp(3), 0, 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.START
        }
        titleBox.addView(pathBar)
        bar.addView(titleBox)

        // 更多操作
        bar.addView(TextView(this).apply {
            text = "⋮"
            textSize = 20f
            setTextColor(colors.onSecondaryContainer)
            gravity = Gravity.CENTER
            background = rippleBg(
                this@WorkspaceActivity,
                weilianBg(colors.surfaceContainerHigh, dp(WeilianTokens.Shape.FULL.toInt()).toFloat()),
                colors.ripple,
            )
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
            setOnClickListener { showMoreSheet() }
        })
        root.addView(bar)

        // ---- 列表 ----
        val scroll = android.widget.ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        listHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(24))
        }
        scroll.addView(listHost)
        root.addView(scroll)

        // ---- 多选操作条（13.3）----
        // 默认隐藏，选中文件后才出现。
        val selBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setBackgroundColor(colors.surfaceContainerHigh)
        }
        selectBar = selBar
        selectCountTv = TextView(this).apply {
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurface)
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        selBar.addView(selectCountTv)
        selBar.addView(TextView(this).apply {
            text = "导出所选"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.primary)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = rippleBg(
                this@WorkspaceActivity,
                weilianBg(android.graphics.Color.TRANSPARENT, dp(WeilianTokens.Shape.SM.toInt()).toFloat()),
                colors.ripple,
            )
            setOnClickListener {
                if (selected.isEmpty()) return@setOnClickListener
                exportWorkspace(selected.toList())
                exitSelectMode()
            }
        })
        selBar.addView(TextView(this).apply {
            text = "删除"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.error)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = rippleBg(
                this@WorkspaceActivity,
                weilianBg(android.graphics.Color.TRANSPARENT, dp(WeilianTokens.Shape.SM.toInt()).toFloat()),
                colors.ripple,
            )
            setOnClickListener {
                if (selected.isEmpty()) return@setOnClickListener
                deleteSelected()
            }
        })
        selBar.addView(TextView(this).apply {
            text = "取消"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setPadding(dp(10), dp(5), dp(6), dp(5))
            setOnClickListener { exitSelectMode() }
        })
        root.addView(selBar)

        setContentView(root)
    }


    /** 批量删除选中的文件（先进回收站） */
    private fun deleteSelected() {
        val paths = selected.toList()
        if (paths.isEmpty()) return
        WeilianSheetDialog.showDialog(
            this,
            title = "删除 ${paths.size} 项？",
            message = "选中的内容会移进回收站，不会立刻消失。\n\n" +
                "· " + paths.take(5).joinToString("\n· "),
            confirmText = "删除",
            cancelText = "取消",
            danger = true,
            onConfirm = {
                var ok = 0
                paths.forEach { p ->
                    runCatching { fs.deleteToTrash(p) }.onSuccess { ok++ }
                }
                WeilianToast.ok(this, "已删除 $ok 项")
                exitSelectMode()
            },
        )
    }

    /** 进入多选模式 */
    private fun enterSelectMode(path: String) {
        selected.clear()
        selected.add(path)
        updateSelectBar()
        refresh()
    }

    /** 退出多选模式 */
    private fun exitSelectMode() {
        selected.clear()
        updateSelectBar()
        refresh()
    }

    /** 切换某个文件的选中态 */
    private fun toggleSelect(path: String) {
        if (!selected.remove(path)) selected.add(path)
        updateSelectBar()
        refresh()
    }

    /** 刷新多选操作条 */
    private fun updateSelectBar() {
        val bar = selectBar ?: return
        if (selected.isEmpty()) {
            bar.visibility = View.GONE
        } else {
            bar.visibility = View.VISIBLE
            selectCountTv?.text = "已选 ${selected.size} 项"
        }
    }

    /** 重建列表 */
    private fun refresh() {
        pathBar.text = if (currentPath.isBlank()) "/ （工作区根目录）" else "/$currentPath"
        listHost.removeAllViews()

        val entries = runCatching { fs.list(currentPath) }.getOrElse {
            WeilianToast.warn(this, "读取目录失败：${it.message?.take(30)}")
            emptyList()
        }

        // 返回上一级
        if (currentPath.isNotBlank()) {
            listHost.addView(row(
                icon = "↑",
                title = "返回上一级",
                subtitle = "",
                onClick = {
                    currentPath = currentPath.substringBeforeLast('/', "")
                    refresh()
                },
            ))
        }

        if (entries.isEmpty()) {
            listHost.addView(
                weilianEmpty(
                    this, colors, "◌", "这里还是空的",
                    "让模型写点东西进来，或者从聊天页让它建文件",
                    illustration = R.drawable.il_cyrene_flower,
                )
            )
            return
        }

        entries.forEach { e ->
            val isSel = selected.contains(e.path)
            listHost.addView(row(
                icon = when {
                    isSel -> "☑"
                    e.isDir -> "📁"
                    else -> "📄"
                },
                title = e.name,
                subtitle = if (e.isDir) "目录" else WorkspaceFs.humanSize(e.size),
                onClick = {
                    // 多选模式下点击 = 切换选中
                    if (selected.isNotEmpty()) {
                        toggleSelect(e.path)
                    } else if (e.isDir) {
                        currentPath = e.path
                        refresh()
                    } else {
                        DeliverableCard.openWorkspaceFile(this, workspaceId, e.path)
                    }
                },
                onLongClick = {
                    // 多选模式下长按 = 切换选中；
                    // 普通模式下长按 = 该文件的操作菜单（打开 / 删除 / 多选）
                    if (selected.isNotEmpty()) {
                        toggleSelect(e.path)
                    } else {
                        showFileActions(e.path, e.name, e.isDir)
                    }
                },
            ))
        }
        updateSelectBar()
    }

    /** 一行 */
    private fun row(
        icon: String,
        title: String,
        subtitle: String,
        onClick: () -> Unit,
        onLongClick: (() -> Unit)? = null,
    ): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(12), dp(10), dp(12))
        background = rippleBg(
            this@WorkspaceActivity,
            weilianBg(android.graphics.Color.TRANSPARENT, dp(WeilianTokens.Shape.SM.toInt()).toFloat()),
            colors.ripple,
        )
        addView(TextView(this@WorkspaceActivity).apply {
            text = icon
            textSize = 16f
            setPadding(0, 0, dp(12), 0)
        })
        val box = LinearLayout(this@WorkspaceActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        box.addView(TextView(this@WorkspaceActivity).apply {
            text = title
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
            includeFontPadding = false
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
        if (subtitle.isNotBlank()) {
            box.addView(TextView(this@WorkspaceActivity).apply {
                text = subtitle
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.8f))
                includeFontPadding = false
                setPadding(0, dp(2), 0, 0)
            })
        }
        addView(box)
        setOnClickListener { onClick() }
        if (onLongClick != null) setOnLongClickListener { onLongClick(); true }
    }

    /** 文件操作 */
    private fun showFileActions(path: String, name: String, isDir: Boolean) {
        val items = mutableListOf<WeilianSheetDialog.Item>()
        if (!isDir) {
            items.add(WeilianSheetDialog.Item(
                title = "打开",
                icon = R.drawable.ic_file,
                onClick = { DeliverableCard.openWorkspaceFile(this, workspaceId, path) },
            ))
        }
        // 【13.3】多选：勾选后可以「导出所选」。
        // 单独导出某个文件时用户得先长按找到菜单，多一步；
        // 直接勾几个一起导出更顺手。
        items.add(WeilianSheetDialog.Item(
            title = "多选（批量导出）",
            subtitle = "勾选若干文件后一起导出成一个压缩包",
            icon = R.drawable.ic_export_folder,
            onClick = { enterSelectMode(path) },
        ))
        items.add(WeilianSheetDialog.Item(
            title = "删除",
            subtitle = "会先进回收站，不是立刻消失",
            icon = R.drawable.ic_close,
            danger = true,
            onClick = {
                runCatching { fs.deleteToTrash(path) }
                    .onSuccess {
                        WeilianToast.ok(this, "已删除 $name")
                        refresh()
                    }
                    .onFailure { WeilianToast.warn(this, "删除失败：${it.message?.take(30)}") }
            },
        ))

        WeilianSheetDialog.showSheet(activity = this, title = name, items = items)
    }

    /**
     * 把压缩包写进公共「下载」目录（13.3）。
     *
     * 用 MediaStore 而不是直接 File：
     * Android 10+ 往公共目录写文件必须走 MediaStore，
     * 直接 new File("/sdcard/Download/…") 会抛权限错误。
     *
     * @return true = 写成功；false = 失败（调用方退回分享）
     */
    private fun saveToDownloads(src: File, name: String): Boolean = runCatching {
        val resolver = contentResolver
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/zip")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                put(
                    android.provider.MediaStore.Downloads.RELATIVE_PATH,
                    android.os.Environment.DIRECTORY_DOWNLOADS,
                )
                put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(
            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
        ) ?: return@runCatching false

        resolver.openOutputStream(uri)?.use { out ->
            src.inputStream().use { it.copyTo(out) }
        } ?: return@runCatching false

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            values.clear()
            values.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        true
    }.getOrDefault(false)

    /** 顶栏更多 */
    private fun showMoreSheet() {
        val size = store.sizeOf(workspaceId)
        val items = listOf(
            WeilianSheetDialog.Item(
                title = "工作区占用",
                subtitle = WorkspaceFs.humanSize(size),
                icon = R.drawable.ic_folder,
                onClick = {},
            ),
            // 【12.3】导出：把整个工作区打成 zip 存到公共下载目录。
            // 模型交付的文件往往在深层子目录里，一个个点「打开」再另存太麻烦。
            WeilianSheetDialog.Item(
                title = "导出工作区为压缩包",
                subtitle = "存到「下载」目录，可分享出去",
                icon = R.drawable.ic_export_folder,
                onClick = { exportWorkspace() },
            ),
            // 【13.3】多选：勾几个文件一起导出 / 一起删。
            WeilianSheetDialog.Item(
                title = "多选文件",
                subtitle = "勾选后批量导出或批量删除",
                icon = R.drawable.ic_file,
                onClick = { enterSelectMode("") },
            ),
            WeilianSheetDialog.Item(
                title = "刷新",
                icon = R.drawable.ic_chevron_down,
                onClick = { refresh() },
            ),
        )
        WeilianSheetDialog.showSheet(activity = this, title = "工作区", items = items)
    }

    /**
     * 把工作区（全部或选中的部分）打成 zip 并导出。
     *
     * 为什么要导出而不是只留在私有目录：工作区在应用私有目录里，
     * 别的应用读不到、用户用数据线也拿不出来。
     * 模型辛苦生成的文件，用户应该有办法真正拿到手。
     *
     * Android 10+ 不需要写权限（走 FileProvider 分享），
     * 更低版本才需要 —— 这里统一用 FileProvider，省掉权限分支。
     *
     * @param selected 选中的相对路径；为空表示导出整个工作区
     */
    private fun exportWorkspace(selected: List<String> = emptyList()) {
        Thread {
            var err = ""
            runCatching {
                val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.US)
                    .format(java.util.Date())
                val zipName = if (selected.isEmpty()) {
                    "workspace_${stamp}.zip"
                } else {
                    "files_${stamp}.zip"
                }
                val tmp = File(cacheDir, zipName)

                // 直接在缓存里打包，不走工作区沙箱 ——
                // 沙箱本来就是为了防越界，而这里是我们自己要写应用缓存，
                // 强行绕一圈只会撞上「拒绝访问工作区外」的拦截。
                val root = fs.root

                // 要打包的文件：选中的是「这些文件」，
                // 没选中的是「这些文件所在的目录下的全部内容」。
                //
                // 目录要展开成里面的文件 —— 直接把目录条目塞进 zip，
                // 解压出来是个空文件夹，用户还得再点一次。
                val picked = if (selected.isEmpty()) {
                    root.walkTopDown()
                        .filter { it.isFile && !it.name.startsWith(".trash") }
                        .toList()
                } else {
                    val out = mutableListOf<File>()
                    selected.forEach { rel ->
                        val f = runCatching { fs.resolve(rel) }.getOrNull()
                        when {
                            f == null -> Unit
                            f.isFile -> out.add(f)
                            f.isDirectory -> out.addAll(
                                f.walkTopDown().filter { it.isFile }
                            )
                            else -> Unit
                        }
                    }
                    out
                }

                if (picked.isEmpty()) {
                    err = if (selected.isEmpty()) "工作区是空的" else "选中的内容里没有文件"
                    return@runCatching
                }

                java.util.zip.ZipOutputStream(tmp.outputStream().buffered()).use { zos ->
                    picked.forEach { f ->
                        val name = f.absolutePath
                            .removePrefix(root.absolutePath)
                            .trimStart(File.separatorChar)
                            .replace(File.separatorChar, '/')
                        // 同一个名字在 zip 里出现两次会让解压报错
                        if (name.isBlank()) return@forEach
                        zos.putNextEntry(java.util.zip.ZipEntry(name))
                        f.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }

                runOnUiThread {
                    runCatching {
                        // 【13.3】先真的写进「下载」目录，再弹分享。
                        //
                        // 以前只弹分享 —— 菜单上写着「存到下载目录」，实际却要用户
                        // 另外装一个能接收 zip 的应用才能拿到文件。
                        // 没装的话只看到一个「没有应用可执行此操作」，
                        // 承诺与行为不符。
                        //
                        // 走 MediaStore 写入公共下载目录：
                        // Android 10+ 不需要写权限，更低版本才需要。
                        val saved = saveToDownloads(tmp, zipName)
                        val uri = androidx.core.content.FileProvider.getUriForFile(
                            this@WorkspaceActivity,
                            "${packageName}.fileprovider",
                            tmp,
                        )
                        val share = android.content.Intent(
                            android.content.Intent.ACTION_SEND
                        ).apply {
                            type = "application/zip"
                            putExtra(android.content.Intent.EXTRA_STREAM, uri)
                            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        if (saved) {
                            WeilianToast.ok(
                                this@WorkspaceActivity,
                                "已保存到「下载」目录：$zipName"
                            )
                            // 文件已经在下载目录了，分享只是额外的出口 ——
                            // 没有接收方也不影响用户拿到文件。
                            runCatching {
                                startActivity(
                                    android.content.Intent.createChooser(share, "导出 $zipName")
                                )
                            }
                        } else {
                            runCatching {
                                startActivity(
                                    android.content.Intent.createChooser(share, "导出 $zipName")
                                )
                            }
                        }
                    }.onFailure {
                        WeilianToast.warn(
                            this@WorkspaceActivity,
                            "导出失败：${it.message?.take(40)}"
                        )
                    }
                }
            }.onFailure { err = it.message ?: "导出失败" }

            if (err.isNotBlank()) {
                runOnUiThread {
                    WeilianToast.warn(this@WorkspaceActivity, "导出失败：${err.take(60)}")
                }
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        if (::listHost.isInitialized) refresh()
    }
}
