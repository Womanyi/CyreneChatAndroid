package chat.api.manyi.com.ui.chat

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import chat.api.manyi.com.R
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.component.weilianTopBar
import chat.api.manyi.com.ui.design.dp

/**
 * 联网搜索来源阅读页
 *
 * 用内置 WebView 打开搜索结果的原文，
 * 免去跳到系统浏览器再切回来的来回折腾。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class SourceViewerActivity : ScaledActivity() {

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_TITLE = "title"
    }

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var progress: ProgressBar
    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        applyEdgeToEdge()

        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }

        // 顶栏：标题先用来传入的来源标题，网页加载完再由 WebChromeClient 覆盖
        val bar = weilianTopBar(
            this, colors,
            title.ifBlank { "网页" }.take(20),
            onBack = { finish() },
        )
        root.addView(bar)

        // 顶栏下面加一行显示当前域名，让用户知道自己在看什么站
        root.addView(TextView(this).apply {
            text = runCatching { android.net.Uri.parse(url).host.orEmpty() }.getOrDefault("")
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(18), 0, dp(18), dp(6))
            gravity = Gravity.START
        })

        // 加载进度条
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)
            )
            progressTintList = android.content.res.ColorStateList.valueOf(colors.primary)
        }
        root.addView(progress)

        if (url.isBlank()) {
            root.addView(TextView(this).apply {
                text = "这条来源没有可用链接"
                gravity = Gravity.CENTER
                setTextColor(colors.onSurfaceVariant)
                setPadding(0, dp(40), 0, 0)
            })
            setContentView(root)
            return
        }

        val w = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                loadWithOverviewMode = true
                useWideViewPort = true
                builtInZoomControls = true
                displayZoomControls = false
                setSupportZoom(true)
                // 用桌面 UA：很多资讯站对移动 UA 会插广告或限制正文
                userAgentString = userAgentString
                    .replace("; wv", "")
                    .replace("Version/4.0 ", "")
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    this@SourceViewerActivity.progress.visibility = View.GONE
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    // 用限定名：onProgressChanged 的参数里也有 progress 语义，
                    // 直接写 progress 会被解析成局部作用域而报 unresolved
                    val p = this@SourceViewerActivity.progress
                    p.progress = newProgress
                    p.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
                }
            }
            loadUrl(url)
        }
        web = w
        root.addView(w)

        setContentView(root)
    }

    override fun onDestroy() {
        // 必须销毁，否则 WebView 持有 Activity 导致泄漏
        runCatching {
            web?.apply {
                stopLoading()
                loadUrl("about:blank")
                destroy()
            }
        }
        web = null
        super.onDestroy()
    }
}
