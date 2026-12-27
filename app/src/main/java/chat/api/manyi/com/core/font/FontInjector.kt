package chat.api.manyi.com.core.font

import android.content.Context
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView

/**
 * 全局字体注入
 *
 * Android 没有「一键换全局字体」的公开 API，通用做法是拦截 LayoutInflater：
 * 每创建一出一个 TextView 就设上字体。
 * 但本项目大量视图是代码直接 new 出来的（不是 inflate），
 * 所以要两条腿走路：
 *   ① Factory2 拦截 inflate 出来的；
 *   ② [applyTo] 在视图树就绪后补一遍，配合 ScaledActivity 的
 *      OnGlobalLayoutListener 兜住后续新增节点。
 *
 * 【不替换的字体】
 * 代码块、公式、行内代码用的是 Typeface.MONOSPACE，
 * 属于「特殊文字」，必须保留等宽，不能被自定义字体覆盖（清单第 11 项的要求）。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object FontInjector {

    /** 给 Activity 装上字体拦截器，必须在 setContentView 之前调用 */
    fun install(activity: android.app.Activity, tf: Typeface) {
        val inflater = activity.layoutInflater
        val existing = inflater.factory2

        inflater.factory2 = object : LayoutInflater.Factory2 {
            override fun onCreateView(
                parent: View?,
                name: String,
                context: Context,
                attrs: AttributeSet,
            ): View? {
                val v = existing?.onCreateView(parent, name, context, attrs)
                if (v is TextView) applyTo(v, tf)
                return v
            }

            override fun onCreateView(
                name: String,
                context: Context,
                attrs: AttributeSet,
            ): View? = onCreateView(null, name, context, attrs)
        }
    }

    /**
     * 判断一个 TextView 是否应该换成自定义字体。
     *
     * 跳过条件：
     *  · 等宽字体（代码、公式）—— 换了会破坏对齐
     *  · 已经是我们设过的自定义字体 —— 避免反复 create 造成抖动
     */
    private fun shouldApply(tv: TextView, tf: Typeface): Boolean {
        val cur = tv.typeface ?: return true
        // 等宽字体一律跳过：代码块、公式、行内代码
        if (isMonospace(cur)) return false
        // 已经是目标字体（同族同风格）就不重复设置
        if (cur == tf) return false
        return true
    }

    /**
     * 判断是否等宽字体。
     *
     * 没法直接问 Typeface 是不是等宽，所以用两条启发式：
     *  · 与系统 MONOSPACE 同实例（最快路径）
     *  · 与 `Typeface.create("monospace", NORMAL)` 同实例
     *
     * ⚠️ 这里必须**宁可漏判也不能误判**：把正文字体误判成等宽，
     * 表现是整段中文没有换成 OPPO Sans；反过来误判，代码块会变成
     * 比例字体，缩进对齐全乱。前者只是不好看，后者是排版事故，
     * 所以只要命中任一条就当等宽处理。
     */
    private fun isMonospace(tf: Typeface): Boolean = runCatching {
        if (tf === Typeface.MONOSPACE) return true
        val mono = Typeface.create("monospace", Typeface.NORMAL)
        if (tf === mono) return true
        // 派生实例（BOLD/ITALIC）也要认
        val monoBold = Typeface.create("monospace", Typeface.BOLD)
        val monoItalic = Typeface.create("monospace", Typeface.ITALIC)
        tf === monoBold || tf === monoItalic
    }.getOrDefault(false)

    /** 给单个 TextView 设字体，保留原有粗细与斜体 */
    fun applyTo(tv: TextView, tf: Typeface) {
        runCatching {
            if (!shouldApply(tv, tf)) return
            val cur = tv.typeface
            tv.typeface = when {
                cur == null -> tf
                cur.isBold && cur.isItalic -> Typeface.create(tf, Typeface.BOLD_ITALIC)
                cur.isBold -> Typeface.create(tf, Typeface.BOLD)
                cur.isItalic -> Typeface.create(tf, Typeface.ITALIC)
                else -> tf
            }
        }
    }

    /** 遍历整棵树补字体 */
    fun applyTo(root: View, tf: Typeface?) {
        if (tf == null) return
        runCatching {
            when (root) {
                is TextView -> applyTo(root, tf)
                is android.view.ViewGroup -> {
                    for (i in 0 until root.childCount) {
                        applyTo(root.getChildAt(i), tf)
                    }
                }
            }
        }
    }
}
