package chat.api.manyi.com.ui.settings

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.core.auth.ChannelException
import chat.api.manyi.com.core.auth.ChannelLogin
import chat.api.manyi.com.core.auth.ChannelLogin2
import chat.api.manyi.com.core.auth.ChannelManager
import chat.api.manyi.com.core.auth.ChannelSpec
import chat.api.manyi.com.core.auth.CodeBuddyAuth
import chat.api.manyi.com.core.auth.LoginResult
import chat.api.manyi.com.core.auth.LoginSession
import chat.api.manyi.com.core.auth.TraeAuth
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.WeilianSheetDialog
import chat.api.manyi.com.ui.design.component.WeilianToast
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.component.weilianButton
import chat.api.manyi.com.ui.design.component.weilianEditText
import chat.api.manyi.com.ui.design.component.weilianOutlinedButton
import chat.api.manyi.com.ui.design.dp

/**
 * 第三方账号登录面板
 *
 * ## 统一交互：全部直接跳浏览器
 *
 * 无论扫码、设备码还是 OAuth，**都直接打开外部浏览器**：
 *
 *   · 微信扫码 → 打开微信的扫码页，二维码就在页面里
 *   · 设备码   → 打开验证页，短码已带在链接里
 *   · OAuth    → 打开授权页，同意后回跳到本机
 *
 * 应用内不渲染二维码。理由：
 *   · 微信扫码页本身就是最稳的二维码载体，自己画反而容易失效
 *   · 用户对「跳到浏览器」这个动作没有理解成本
 *   · 少一条渲染链路，就少一处会坏的地方
 *
 * 浏览器打开后，应用在后台轮询，拿到凭据自动落库 ——
 * 用户全程只需要在浏览器完成登录，不用回应用点任何按钮。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object ChannelLoginSheet {

    private const val POLL_INTERVAL_MS = 2000L
    private const val POLL_TIMEOUT_MS = 5 * 60_000L

    fun show(activity: Activity, spec: ChannelSpec, onFinished: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) return
        val colors = WeilianTheme.colors(activity)
        val manager = ChannelManager(activity)

        // 统一走 ChannelLogin.session（它内部会转到第二批）
        val session: LoginSession = try {
            ChannelLogin.session(spec, "1.0")
        } catch (e: ChannelException) {
            WeilianToast.warn(activity, e.message ?: "该渠道暂不支持登录")
            return
        }

        val manual = ChannelLogin.needsManualSubmit(spec)

        // Loomy 是特殊情况：微信授权页的回调落在讯飞，应用拿不到 code。
        // 所以除了自动轮询，还要给一条「粘贴令牌」的兜底路径 ——
        // 否则用户在浏览器里扫码成功后，应用这边永远等不到结果。
        val loomyFallback = spec.id == "loomy"

        // 面板存活标记：关闭面板后就停止轮询。
        // 声明在靠前位置，因为下面的按钮回调里会用到。
        var alive = true

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(4), 0, activity.dp(4), 0)
        }

        // ---- 状态文字 ----
        val status = TextView(activity).apply {
            text = session.instruction
            textSize = WeilianTokens.Type.BODY_SMALL
            setTextColor(colors.onSurfaceVariant)
            setLineSpacing(0f, 1.5f)
            setPadding(0, 0, 0, activity.dp(12))
        }
        box.addView(status)

        var pasteInput: android.widget.EditText? = null

        if (manual) {
            // ---- 手动类（CodeBuddy / TRAE）----
            box.addView(stepLabel(activity, colors, "① 打开登录页完成登录"))
            box.addView(primaryButton(activity, colors, "在浏览器中打开") {
                runCatching {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(session.loginUrl)))
                }.onFailure { WeilianToast.warn(activity, "没有可用的浏览器") }
            })
            box.addView(stepLabel(activity, colors, "② 把令牌或回调地址粘贴到这里"))
            pasteInput = weilianEditText(activity, colors, "粘贴令牌或回调地址").apply {
                setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
            }
            box.addView(pasteInput)
        } else {
            // ---- 自动类：直接跳浏览器，后台轮询 ----
            box.addView(primaryButton(activity, colors, "重新打开登录页") {
                val url = runCatching { session.loginUrl }.getOrNull().orEmpty()
                if (url.isBlank()) {
                    WeilianToast.warn(activity, "正在准备登录入口，请稍候")
                } else {
                    openUrl(activity, url)
                }
            })
            box.addView(TextView(activity).apply {
                text = "浏览器里完成登录后，账号会自动出现在列表里，不用回来点任何按钮。"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.8f))
                setLineSpacing(0f, 1.45f)
                setPadding(0, activity.dp(10), 0, 0)
            })

            // 小浣熊的短信登录**不在这里做**：
            //
            // 它要过阿里云滑块验证，而那是纯前端组件（AliyunCaptcha.js），
            // 只有在真浏览器环境里才跑得起来。所以整条登录流程
            // （扫码 + 短信 + 滑块）都放在应用自托管的网页里，
            // 由 RaccoonAuth 的本地服务器承载。
            //
            // 这里只保留「重新打开登录页」，用户点进去就能看到两个 Tab。
        }

        val scroll = ScrollView(activity).apply { addView(box) }

        val dialog = WeilianSheetDialog.showDialog(
            activity,
            title = "登录 ${spec.displayName}",
            contentCustom = scroll,
            confirmText = if (manual) "完成" else "关闭",
            cancelText = "",
            contentWidthPx = contentWidth(activity),
        ) {
            alive = false
            if (manual) {
                val raw = pasteInput?.text?.toString().orEmpty()
                if (raw.isBlank()) {
                    WeilianToast.warn(activity, "请先粘贴凭据")
                    return@showDialog
                }
                val result = try {
                    when (val s = session) {
                        is CodeBuddyAuth -> s.submit(raw)
                        is TraeAuth -> s.submit(raw)
                        else -> throw ChannelException("该渠道不支持粘贴登录")
                    }
                } catch (e: ChannelException) {
                    WeilianToast.error(activity, e.message ?: "凭据无效")
                    return@showDialog
                }
                saveAndFinish(activity, manager, spec, result, onFinished)
            }
        }

        dialog?.setOnDismissListener {
            alive = false
            runCatching { session.close() }
        }

        if (!manual) {
            // 【顺序很重要】不同渠道拿「可用地址」的时机不同：
            //
            //  · OAuth 类（LobsterAI / Gemini）：loginUrl 一读就有，
            //    读的时候顺便起了回环监听，所以可以立即打开。
            //
            //  · 扫码 / 设备码类（Loomy / MiniMax / Cline / Qoder / ZCode）：
            //    loginUrl 在读之前是**空的**，必须先 poll 一次
            //    （那一步才会申请设备码、抓二维码 uuid），
            //    拿到真实地址后才能打开。
            //
            // 之前这里不区分，一上来就读 loginUrl 并打开，
            // 设备码渠道拿到的只是兜底域名，浏览器里是空白页 ——
            // 用户看到的就是「跳转的不是登录页」。
            val kind = spec.loginKind
            val urlReadyNow = kind == chat.api.manyi.com.core.auth.LoginKind.BROWSER

            if (urlReadyNow) {
                val url = runCatching { session.loginUrl }.getOrNull().orEmpty()
                box.post { if (alive && url.isNotBlank()) openUrl(activity, url) }
            }

            startPolling(
                activity, manager, spec, session, status, onFinished,
                alive = { alive },
                onReady = if (urlReadyNow) null else { ready ->
                    if (alive && ready.isNotBlank()) openUrl(activity, ready)
                },
            )
        }
    }

    /**
     * 后台轮询登录结果。
     *
     * @param onReady 首次拿到可用登录地址时回调（扫码/设备码类需要）
     */
    private fun startPolling(
        activity: Activity,
        manager: ChannelManager,
        spec: ChannelSpec,
        session: LoginSession,
        status: TextView,
        onFinished: () -> Unit,
        alive: () -> Boolean,
        onReady: ((String) -> Unit)? = null,
    ) {
        Thread {
            val deadline = System.currentTimeMillis() + POLL_TIMEOUT_MS
            var lastMsg = ""
            var readySent = false

            while (System.currentTimeMillis() < deadline) {
                if (!alive()) return@Thread

                try {
                    // 【关键】先判断「地址是否就绪」，再 poll。
                    //
                    // 顺序反过来会卡死：Loomy 的 poll() 内部是一次**微信长轮询**
                    // （最长 40 秒），首次调用会一直阻塞；等它返回时用户早就
                    // 以为界面没反应了。而它的 loginUrl 在**第一次读取时**就已经
                    // 是最终地址（本地二维码页），根本不需要等 poll。
                    //
                    // 判据不能只看非空：设备码渠道在申请成功前，loginUrl 会
                    // 回落到兜底域名（比如 account.minimax.cn），那是空白页。
                    // 必须等它变成带参数的验证地址，才算真的就绪。
                    if (!readySent) {
                        val url = runCatching { session.loginUrl }.getOrNull().orEmpty()
                        if (url.isNotBlank() && isRealLoginUrl(url)) {
                            readySent = true
                            activity.runOnUiThread {
                                if (alive()) onReady?.invoke(url)
                            }
                        }
                    }

                    val result = session.poll()
                    if (result != null) {
                        activity.runOnUiThread {
                            if (alive()) {
                                saveAndFinish(activity, manager, spec, result, onFinished)
                            }
                        }
                        return@Thread
                    }

                    val msg = session.instruction
                    if (msg != lastMsg) {
                        lastMsg = msg
                        activity.runOnUiThread { if (alive()) status.text = msg }
                    }
                } catch (e: ChannelException) {
                    activity.runOnUiThread {
                        if (alive()) {
                            status.text = e.message ?: "登录失败"
                            status.setTextColor(WeilianTheme.colors(activity).error)
                        }
                    }
                    return@Thread
                } catch (e: Throwable) {
                    activity.runOnUiThread {
                        if (alive()) status.text = "登录失败：${e.message}"
                    }
                    return@Thread
                }

                Thread.sleep(POLL_INTERVAL_MS)
            }

            activity.runOnUiThread {
                if (alive()) status.text = "等待超时，请重新发起登录"
            }
        }.start()
    }

    /** 打开外部浏览器 */
    private fun openUrl(activity: Activity, url: String) {
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            WeilianToast.warn(activity, "没有可用的浏览器，请手动打开：\n$url")
        }
    }

    /**
     * 判断这是不是「真正可用的登录地址」。
     *
     * 设备码 / 扫码类渠道在申请成功前，loginUrl 会回落到一个
     * 裸域名兜底（如 account.minimax.cn）。那不是登录页，
     * 打开只会看到空白 —— 用户会以为「跳错了」。
     *
     * 所以要求地址里带有明确的授权参数才算就绪：
     *   · 设备码：verification_uri_complete 通常带 user_code
     *   · 扫码：qrconnect / qrcode 路径或 uuid 参数
     *   · OAuth：client_id 或 code_challenge
     */
    private fun isRealLoginUrl(url: String): Boolean {
        val u = url.lowercase()
        // 本地回环页（Loomy 自己托管的二维码页）：路径是 /qr，
        // 上面那些参数特征一个都不带，但它就是**最终的**登录地址。
        // 不把这条加进来，Loomy 会一直卡在「正在获取授权…」不打开浏览器。
        if (u.startsWith("http://127.0.0.1:") && u.contains("/qr")) return true

        // Raccoon 的二维码：{base}/login/mp?code=xxx&appname=..
        if (u.contains("/login/mp") && u.contains("code=")) return true

        return u.contains("user_code") ||
                u.contains("device_code") ||
                u.contains("verification") ||
                u.contains("uuid=") ||
                u.contains("/qrcode/") ||
                u.contains("qrconnect") ||
                u.contains("client_id=") ||
                u.contains("code_challenge") ||
                u.contains("authorize_url") ||
                u.contains("flow_id") ||
                // Qoder 的 PKCE 授权页：/device/selectAccounts?challenge=..
                u.contains("challenge=") ||
                u.contains("selectaccounts") ||
                // TRAE 的回环回调
                u.contains("auth_callback_url")
    }

    private fun saveAndFinish(
        activity: Activity,
        manager: ChannelManager,
        spec: ChannelSpec,
        result: LoginResult,
        onFinished: () -> Unit,
    ) {
        val account = manager.registerAccount(
            channelId = spec.id,
            secret = result.secret,
            nickname = result.nickname,
            expiresAt = result.expiresAt,
            refreshable = result.refreshable,
        )
        if (account == null) {
            WeilianToast.error(activity, "保存账号失败")
            return
        }
        WeilianToast.ok(activity, "${spec.displayName} 登录成功")
        onFinished()
    }

    /**
     * 小浣熊的短信登录区。
     *
     * 两步式：填手机号 → 发验证码 → 填验证码 → 登录。
     *
     * 位置放在扫码下面而非做成 Tab：扫码是主路径，
     * 短信是「手机不在身边 / 微信登不上」时的备选，
     * 并列反而让人犹豫。
     */
    private fun stepLabel(
        activity: Activity,
        colors: WeilianTokens.Colors,
        text: String,
    ): View = TextView(activity).apply {
        this.text = text
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(0, activity.dp(6), 0, activity.dp(6))
    }

    private fun primaryButton(
        activity: Activity,
        colors: WeilianTokens.Colors,
        text: String,
        onClick: () -> Unit,
    ): View = TextView(activity).apply {
        this.text = text
        textSize = WeilianTokens.Type.BODY
        setTextColor(colors.onPrimary)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(activity.dp(16), activity.dp(11), activity.dp(16), activity.dp(11))
        background = weilianBg(
            colors.primary,
            activity.dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
        )
        setOnClickListener { onClick() }
    }

    private fun contentWidth(activity: Activity): Int {
        val screen = activity.resources.displayMetrics.widthPixels
        return (screen - activity.dp(32) * 2 - activity.dp(22) * 2)
            .coerceAtLeast(activity.dp(240))
    }
}
