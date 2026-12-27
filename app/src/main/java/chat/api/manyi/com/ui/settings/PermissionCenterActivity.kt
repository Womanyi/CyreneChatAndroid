package chat.api.manyi.com.ui.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import chat.api.manyi.com.App
import chat.api.manyi.com.R
import chat.api.manyi.com.core.agent.ToolPermission
import chat.api.manyi.com.core.agent.ToolRegistry
import chat.api.manyi.com.core.storage.StoragePermissions
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianMotion
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.WeilianSheetDialog
import chat.api.manyi.com.ui.design.component.WeilianToast
import chat.api.manyi.com.ui.design.component.rippleBg
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.component.weilianDivider
import chat.api.manyi.com.ui.design.component.weilianTopBar
import chat.api.manyi.com.ui.design.dp

/**
 * 权限中心（14.1）
 *
 * 把「模型能做什么」和「系统给了什么」集中到一页：
 *
 *  ① 模型工具权限：仅读取 / 工作区修改 / 完全权限 / 对话模式
 *     —— 与聊天页的权限胶囊写同一份 SettingsStore.toolPermission，
 *        在哪边改都立刻生效；「完全权限」保持二次确认。
 *  ② 系统权限：所有文件访问、存储 / 媒体、通知
 *     —— 显示当前状态，点一下去授予（运行时权限直接弹窗，
 *        「所有文件访问」跳系统设置页）。
 *  ③ 系统设置快捷入口：应用详情、电池优化。
 *
 * 从系统设置返回时 onResume 会重建列表，状态不会停留在旧值。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class PermissionCenterActivity : ScaledActivity() {

    companion object {
        private const val REQ_MEDIA = 9101
        private const val REQ_NOTIFICATION = 9102
    }

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var settings: SettingsStore
    private lateinit var host: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyEdgeToEdge()
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        settings = SettingsStore(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        root.addView(weilianTopBar(this, colors, "权限中心", onBack = { finish() }))

        host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                dp(WeilianTokens.Space.PAGE_H),
                0,
                dp(WeilianTokens.Space.PAGE_H),
                dp(WeilianTokens.Space.XXXL)
            )
        }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(host)
        }
        root.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        setContentView(root)
        rebuild()
    }

    override fun onResume() {
        super.onResume()
        // 从系统设置页返回后立即刷新状态
        if (::host.isInitialized) rebuild()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (!::host.isInitialized) return
        rebuild()

        val granted = grantResults.isNotEmpty() &&
            grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        if (granted) return

        when (requestCode) {
            REQ_MEDIA -> WeilianToast.warn(
                this,
                "未授予存储 / 媒体权限，仍可通过系统文件选择器选择文件"
            )

            REQ_NOTIFICATION -> WeilianSheetDialog.showDialog(
                this,
                title = "通知权限未开启",
                message = "后台任务完成、长回答结束时将无法提醒你。\n\n" +
                    "可以在系统设置里手动开启，也可以需要时再回来授予。",
                confirmText = "去系统设置",
                cancelText = "稍后再说",
                onConfirm = { openNotificationSettings() },
            )
        }
    }

    // ---------------- 页面构建 ----------------

    private fun rebuild() {
        host.removeAllViews()

        host.addView(TextView(this).apply {
            text = "集中管理应用权限与模型工具权限。所有权限只在本机生效，你可以随时撤销。"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setLineSpacing(0f, 1.25f)
            setPadding(0, dp(4), 0, dp(4))
        })

        // ---- 模型工具权限 ----
        host.addView(section("模型工具权限"))
        host.addView(card {
            val perm = ToolPermission.byId(settings.toolPermission)
            val total = ToolRegistry.ALL.size
            val avail = ToolRegistry.available(perm, settings.webSearchEnabled).size
            it.addView(row(
                icon = R.drawable.ic_key,
                title = "当前档位：${perm.label}",
                subtitle = perm.summary + "\n可用工具 $avail / $total" +
                    if (!settings.toolsEnabled) " · 工具总开关已关闭" else "",
                status = null,
                onClick = { showToolPermissionSheet() },
            ))
            it.addView(weilianDivider(this, colors))
            it.addView(switchRow(
                title = "允许模型调用工具",
                subtitle = "关闭后模型退化为纯聊天，不读写文件、不执行脚本",
                checked = settings.toolsEnabled,
                onChange = { v ->
                    settings.toolsEnabled = v
                    // 刷新副标题里的「工具总开关已关闭」提示与可用工具数
                    rebuild()
                },
            ))
        })

        // ---- 系统权限 ----
        host.addView(section("系统权限"))
        host.addView(card {
            val sdk = Build.VERSION.SDK_INT

            // 1) 所有文件访问
            val allFilesSupported = sdk >= Build.VERSION_CODES.R
            val allFilesGranted = StoragePermissions.hasAllFilesAccess(this)
            it.addView(row(
                icon = R.drawable.ic_folder,
                title = "所有文件访问",
                subtitle = if (!allFilesSupported) {
                    "当前系统版本无需单独授予（Android 11 以下按存储权限处理）"
                } else {
                    "「完全权限」读写公共存储（下载、文档、照片）时使用"
                },
                status = when {
                    !allFilesSupported -> "无需授予"
                    allFilesGranted -> "已授予"
                    else -> "未授予"
                },
                ok = if (!allFilesSupported) null else allFilesGranted,
                onClick = if (allFilesSupported && !allFilesGranted) {
                    { confirmAllFiles() }
                } else null,
            ))
            it.addView(weilianDivider(this, colors))

            // 2) 存储 / 媒体
            val mediaAll = hasAllMediaPermissions()
            val mediaAny = hasAnyMediaPermission()
            it.addView(row(
                icon = R.drawable.ic_image,
                title = if (sdk >= 33) "照片和视频 / 音频" else "存储读取",
                subtitle = if (sdk >= 33) {
                    "读取相册与媒体文件（Android 13+ 细分媒体权限）"
                } else {
                    "读取设备上的文件与媒体（Android 12 及以下）"
                },
                status = when {
                    mediaAll -> "已授予"
                    mediaAny -> "部分授予"
                    else -> "未授予"
                },
                ok = mediaAll,
                onClick = if (mediaAll) null else { { requestMediaPermissions() } },
            ))
            it.addView(weilianDivider(this, colors))

            // 3) 通知
            val notif = hasNotificationPermission()
            it.addView(row(
                icon = R.drawable.ic_bubble,
                title = "通知",
                subtitle = "后台任务完成、长回答结束时提醒你",
                status = if (notif) "已开启" else "未开启",
                ok = notif,
                onClick = { requestNotification() },
            ))
        })

        // ---- 系统设置 ----
        host.addView(section("系统设置"))
        host.addView(card {
            it.addView(row(
                icon = R.drawable.ic_weilian_settings,
                title = "应用详情",
                subtitle = "查看系统的应用信息、权限与通知设置",
                status = null,
                onClick = { openAppDetails() },
            ))
            it.addView(weilianDivider(this, colors))
            val ignoring = isIgnoringBatteryOptimizations()
            it.addView(row(
                icon = R.drawable.ic_database,
                title = "电池优化",
                subtitle = "长对话与后台任务建议关闭电池优化，避免被系统休眠打断",
                status = if (ignoring) "已忽略" else "未忽略",
                ok = ignoring,
                onClick = { openBatteryOptimizationSettings() },
            ))
        })

        // 说明
        host.addView(TextView(this).apply {
            text = "· 权限只用于本机功能，不会上传任何数据\n" +
                "· 应用不会主动申请与功能无关的权限\n" +
                "· 开发者：${App.AUTHOR} · ${App.EMAIL}"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.8f))
            setLineSpacing(0f, 1.3f)
            setPadding(0, dp(16), 0, 0)
        })
    }

    // ---------------- 模型工具权限 ----------------

    private fun showToolPermissionSheet() {
        val current = ToolPermission.byId(settings.toolPermission)
        val total = ToolRegistry.ALL.size
        val items = ToolPermission.entries.map { p ->
            val count = ToolRegistry.available(p, settings.webSearchEnabled).size
            WeilianSheetDialog.Item(
                title = p.label + if (p == current) "  ·  当前" else "",
                subtitle = p.summary + "\n可用工具 $count / $total",
                icon = when (p) {
                    ToolPermission.READ_ONLY -> R.drawable.ic_file
                    ToolPermission.WORKSPACE -> R.drawable.ic_folder
                    ToolPermission.FULL -> R.drawable.ic_export_folder
                    ToolPermission.CHAT -> R.drawable.ic_globe
                },
                danger = p == ToolPermission.FULL,
                checked = p == current,
                onClick = {
                    if (p != current) {
                        if (p == ToolPermission.FULL) {
                            confirmFullPermission()
                        } else {
                            settings.toolPermission = p.id
                            rebuild()
                        }
                    }
                },
            )
        }
        WeilianSheetDialog.showSheet(
            activity = this,
            title = "工具权限",
            items = items,
        )
    }

    /** 完全权限的二次确认 —— 与聊天页同一套规则 */
    private fun confirmFullPermission() {
        WeilianSheetDialog.showDialog(
            this,
            title = "确认开启完全权限？",
            message = "开启后模型可以读写工作区以外的文件。\n\n" +
                "这意味着它能碰到你设备上的其他文件。如果不是确实需要，" +
                "建议用「工作区修改」—— 那一档已经足够写代码、存报告、打包交付。\n\n" +
                "（应用自己的数据库与系统目录永远不会被开放。）",
            confirmText = "我确认开启",
            cancelText = "还是算了",
            danger = true,
            onConfirm = {
                settings.toolPermission = ToolPermission.FULL.id
                rebuild()
                // 「所有文件访问」是系统级的，用户手动开启；不强制，但告知
                if (!StoragePermissions.hasAllFilesAccess(this)) {
                    WeilianSheetDialog.showDialog(
                        this,
                        title = "还需要一项系统权限",
                        message = StoragePermissions.explain(),
                        confirmText = "去设置",
                        cancelText = "暂不",
                        onConfirm = { StoragePermissions.openAllFilesSettings(this) },
                    )
                }
            },
        )
    }

    // ---------------- 系统权限 ----------------

    private fun confirmAllFiles() {
        WeilianSheetDialog.showDialog(
            this,
            title = "授予「所有文件访问」",
            message = "这项权限让「完全权限」模式可以读写公共存储里的文件（下载、文档、照片）。\n\n" +
                "系统会跳转到本应用的「所有文件访问」设置页，请手动打开开关。\n" +
                "不想给也没关系：工作区修改那一档已经足够写代码、存报告、打包交付。",
            confirmText = "去设置",
            cancelText = "暂不",
            onConfirm = { StoragePermissions.openAllFilesSettings(this) },
        )
    }

    private fun requestMediaPermissions() {
        val perms: Array<String> = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
            )
        } else if (Build.VERSION.SDK_INT >= 29) {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        } else {
            arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            )
        }
        runCatching {
            ActivityCompat.requestPermissions(this, perms, REQ_MEDIA)
        }.onFailure {
            WeilianToast.warn(this, "无法发起授权：${it.message?.take(30)}")
        }
    }

    private fun requestNotification() {
        if (Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission()) {
            runCatching {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQ_NOTIFICATION,
                )
            }.onFailure { openNotificationSettings() }
        } else {
            openNotificationSettings()
        }
    }

    private fun openNotificationSettings() {
        runCatching {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                }
            } else {
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName"),
                )
            }
            startActivity(intent)
        }.onFailure { openAppDetails() }
    }

    private fun openAppDetails() {
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName"),
                )
            )
        }.onFailure { WeilianToast.warn(this, "无法打开系统设置") }
    }

    private fun openBatteryOptimizationSettings() {
        runCatching {
            // 直接跳到系统电池优化列表（无需申请 REQUEST_IGNORE_BATTERY_OPTIMIZATIONS）
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }.onFailure { openAppDetails() }
    }

    // ---------------- 状态检测 ----------------

    private fun has(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasAllMediaPermissions(): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            has(Manifest.permission.READ_MEDIA_IMAGES) &&
                has(Manifest.permission.READ_MEDIA_VIDEO) &&
                has(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            has(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    /** 只要拿到任意一项媒体权限（或 Android 14+ 的「部分照片」），就算部分授予 */
    private fun hasAnyMediaPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            has(Manifest.permission.READ_MEDIA_IMAGES) ||
                has(Manifest.permission.READ_MEDIA_VIDEO) ||
                has(Manifest.permission.READ_MEDIA_AUDIO) ||
                (Build.VERSION.SDK_INT >= 34 &&
                    has("android.permission.READ_MEDIA_VISUAL_USER_SELECTED"))
        } else {
            has(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    private fun hasNotificationPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            has(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            val nm = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
            nm.areNotificationsEnabled()
        }

    private fun isIgnoringBatteryOptimizations(): Boolean = runCatching {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(packageName)
    }.getOrDefault(false)

    // ---------------- 组件 ----------------

    private fun section(text: String): View = TextView(this).apply {
        this.text = text
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        letterSpacing = 0.06f
        setPadding(
            0,
            dp(WeilianTokens.Space.PAGE_SECTION),
            0,
            dp(WeilianTokens.Space.SECTION_GAP)
        )
    }

    private fun card(build: (LinearLayout) -> Unit): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surface,
                dp(WeilianTokens.Shape.LG.toInt()).toFloat(),
                dp(1).toFloat(),
                colors.outlineVariant
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(WeilianTokens.Space.CARD_GAP) }
        }
        build(c)

        val extra = dp(WeilianTokens.Space.CARD_PAD_V - WeilianTokens.Space.ROW_GAP / 2)
        if (extra > 0 && c.childCount > 0) {
            val first = c.getChildAt(0)
            first.layoutParams = ensureRowParams(first).apply { topMargin = extra }

            val last = c.getChildAt(c.childCount - 1)
            last.layoutParams = ensureRowParams(last).apply { bottomMargin = extra }
        }
        return c
    }

    private fun ensureRowParams(v: View): LinearLayout.LayoutParams =
        (v.layoutParams as? LinearLayout.LayoutParams) ?: LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

    /**
     * 一行权限条目。
     *
     * @param status 右侧状态胶囊文字；null 表示不显示胶囊
     * @param ok     true=已授予 / false=未授予 / null=中性
     * @param onClick null 表示这一行当前不可点
     */
    private fun row(
        icon: Int,
        title: String,
        subtitle: String,
        status: String?,
        ok: Boolean? = null,
        onClick: (() -> Unit)? = null,
    ): View {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2)
            )
            background = if (onClick != null) {
                rippleBg(
                    this@PermissionCenterActivity,
                    weilianBg(0, 0f),
                    colors.ripple
                )
            } else null
            if (onClick != null) {
                setOnClickListener { v ->
                    WeilianMotion.pressBounce(v)
                    onClick()
                }
            }
        }

        r.addView(android.widget.ImageView(this).apply {
            setImageResource(icon)
            setColorFilter(colors.primary)
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
        })

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(14), 0, dp(8), 0)
        }
        col.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(colors.onSurface)
        })
        if (subtitle.isNotBlank()) {
            col.addView(TextView(this).apply {
                text = subtitle
                textSize = 12.5f
                setTextColor(colors.onSurfaceVariant)
                setLineSpacing(0f, 1.2f)
                setPadding(0, dp(3), 0, 0)
            })
        }
        r.addView(col)

        if (status != null) {
            val pillColor = when (ok) {
                true -> colors.primaryContainer
                false -> colors.errorContainer
                null -> colors.surfaceContainerHigh
            }
            val textColor = when (ok) {
                true -> colors.onPrimaryContainer
                false -> colors.error
                null -> colors.onSurfaceVariant
            }
            r.addView(TextView(this).apply {
                text = status
                textSize = 11.5f
                setTextColor(textColor)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(3), dp(8), dp(3))
                background = weilianBg(pillColor, dp(10).toFloat())
            })
        }
        if (onClick != null) {
            r.addView(android.widget.ImageView(this).apply {
                setImageResource(R.drawable.ic_chevron_right)
                setColorFilter(colors.onSurfaceVariant)
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                    leftMargin = dp(4)
                }
            })
        }
        return r
    }

    private fun switchRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        onChange: (Boolean) -> Unit,
    ): View {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2)
            )
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(colors.onSurface)
        })
        col.addView(TextView(this).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(colors.onSurfaceVariant)
            setLineSpacing(0f, 1.2f)
            setPadding(0, dp(3), 0, 0)
        })
        r.addView(col)
        r.addView(Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, v -> onChange(v) }
        })
        return r
    }
}
