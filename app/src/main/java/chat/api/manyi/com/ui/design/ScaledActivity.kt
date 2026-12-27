package chat.api.manyi.com.ui.design

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import chat.api.manyi.com.core.font.FontInjector
import chat.api.manyi.com.core.font.FontStore
import chat.api.manyi.com.core.store.SettingsStore

/**
 * 支持界面缩放的 Activity 基类
 *
 * 三件事：
 *  1) 界面缩放：attachBaseContext 时按 uiScale 调整 densityDpi，
 *     系统会按新密度重算所有 dp/sp；
 *  2) 全局字体：onCreate 里装 inflater 拦截器，decorView 挂全局监听，
 *     覆盖「代码 new 出来的 TextView」这条漏网路径；
 *  3) 主题变更重建：基于 [WeilianTheme.themeStamp] 版本戳，
 *     任何主题变更后返回本页会自动重建，不再出现旧配色。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
open class ScaledActivity : ComponentActivity() {

    companion object {
        @Volatile
        var lastAppliedScale: Int = -1

        /** 上一次应用的字体标识，用于检测字体变更 */
        @Volatile
        var lastAppliedFont: String = ""

        private val alive = java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<ScaledActivity, Boolean>()
        )

        /** 通知所有存活页面重建 */
        fun refreshAll() {
            val snapshot = synchronized(alive) { alive.toList() }
            snapshot.forEach { act ->
                runCatching {
                    if (!act.isFinishing && !act.isDestroyed) act.recreate()
                }
            }
        }
    }

    /** 本页是用哪一版主题渲染的 */
    private var builtWithStamp: Int = -1

    /** 本页是否已经装过字体拦截器 */
    private var fontInstalled: Boolean = false

    override fun attachBaseContext(newBase: Context) {
        val scale = runCatching { SettingsStore(newBase).uiScale }.getOrDefault(100)
        super.attachBaseContext(applyScaleToContext(newBase, scale))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        builtWithStamp = WeilianTheme.rememberStamp()

        // 字体必须在 setContentView 之前装，才能覆盖 inflate 出来的控件
        installFontInterceptor()

        synchronized(alive) { alive.add(this) }

        lastAppliedScale = runCatching { SettingsStore(this).uiScale }.getOrDefault(100)
        lastAppliedFont = fontSignature()
    }

    /**
     * 装上字体拦截器 + decorView 全局监听。
     *
     * 这是清单第 11 项「自定义字体全局生效」的关键：
     *  · Factory2 拦 inflate 路径；
     *  · OnGlobalLayoutListener 兜「代码 new TextView」路径 ——
     *    每次布局变化后遍历树，把还没换上自定义字体的 TextView 补上。
     *    只处理 typeface 仍是系统默认的节点，不覆盖代码/公式的等宽字体。
     */
    private fun installFontInterceptor() {
        if (fontInstalled) return
        val tf = runCatching { FontStore.current(this) }.getOrNull() ?: return
        runCatching {
            FontInjector.install(this, tf)
            fontInstalled = true
        }
    }

    /** 页面内容就绪后补一遍字体，并挂上全局监听 */
    protected fun applyCustomFont() {
        runCatching {
            val tf = FontStore.current(this) ?: return
            val root = findViewById<View>(android.R.id.content) ?: return
            FontInjector.applyTo(root, tf)
            attachFontWatcher(root, tf)
        }
    }

    /**
     * 全局字体监听。
     *
     * 用 ViewTreeObserver.OnGlobalLayoutListener 而不是每次手动遍历：
     * 流式渲染、列表刷新、弹层展开都会新增 TextView，
     * 靠「页面构建完补一次」是补不全的（这正是原来字体不生效的原因）。
     */
    private fun attachFontWatcher(root: View, tf: android.graphics.Typeface) {
        val vto = root.viewTreeObserver ?: return
        // 同一个 root 只挂一次，用 tag 标记
        val tagKey = 0x7f0e0001
        if (root.getTag(tagKey) == true) return
        root.setTag(tagKey, true)

        vto.addOnGlobalLayoutListener {
            runCatching {
                if (isFinishing || isDestroyed) return@runCatching
                FontInjector.applyTo(root, tf)
            }
        }
    }

    /** 字体标识：用「路径 + 修改时间」判断，重新导入同名文件也能识别 */
    private fun fontSignature(): String = runCatching {
        val f = FontStore.fontFile(this)
        if (f.exists()) "${f.absolutePath}:${f.lastModified()}" else ""
    }.getOrDefault("")

    override fun onResume() {
        super.onResume()

        // 1) 界面缩放变了 → 重建
        val curScale = runCatching { SettingsStore(this).uiScale }.getOrDefault(100)
        if (curScale != lastAppliedScale) {
            lastAppliedScale = curScale
            recreate()
            return
        }

        // 2) 自定义字体变了 → 重建
        val sig = fontSignature()
        if (sig != lastAppliedFont) {
            lastAppliedFont = sig
            recreate()
            return
        }

        // 3) 主题（深浅色 / 主题色）变了 → 重建
        //    这是「深浅色无法手动切换」的修复点：
        //    不再依赖字符串签名比对，改用全局版本戳，任何页面都能感知
        if (builtWithStamp >= 0 && WeilianTheme.stampOutdated(builtWithStamp)) {
            builtWithStamp = WeilianTheme.themeStamp
            recreate()
            return
        }

        // 4) 常规刷新：系统栏 + 窗口底色 + 字体补漏
        runCatching { WeilianTheme.applyChrome(this) }
        applyCustomFont()
    }

    override fun onDestroy() {
        super.onDestroy()
        synchronized(alive) { alive.remove(this) }
        // 清掉本页挂着的提示条，避免 decorView 泄漏
        runCatching {
            chat.api.manyi.com.ui.design.component.WeilianToast.clear(this)
        }
    }

    /** 供设置页调用：保存缩放并立刻让所有页面重建 */
    fun applyScaleLive(newScalePct: Int) {
        SettingsStore(this).uiScale = newScalePct
        lastAppliedScale = newScalePct
        refreshAll()
    }

    private fun applyScaleToContext(base: Context, scalePct: Int): Context {
        val scale = scalePct.coerceIn(40, 300) / 100f
        if (scale == 1f) return base
        return runCatching {
            val config = Configuration(base.resources.configuration)
            val baseDpi = config.densityDpi
            config.densityDpi = (baseDpi * scale).toInt()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                base.createConfigurationContext(config)
            } else {
                base
            }
        }.getOrDefault(base)
    }
}
