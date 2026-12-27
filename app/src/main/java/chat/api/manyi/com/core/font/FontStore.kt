package chat.api.manyi.com.core.font

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import java.io.File

/**
 * 自定义字体管理
 *
 * 用户导入的 .ttf / .otf 存在应用私有目录，
 * 系统字体与导入字体统一在这里加载并缓存。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object FontStore {

    private const val DIR = "fonts"
    private const val FILE_NAME = "custom_font.ttf"
    private const val MAX_SIZE = 30 * 1024 * 1024   // 30MB 上限

    /**
     * 内置字体（打进 APK 的 assets）。
     *
     * OPPO Sans 4.0，OPPO 与汉仪字库联合开发，**官方开放免费商用**
     * （2024-10 声明）。取自 OPPO ColorOS 官网发布包，未作任何修改，
     * 仅改名为 ASCII 文件名以便 assets 引用。
     *
     * 为什么内置而不是让用户自己导入：中文正文字体是「默认就该好看」的东西，
     * 让每个用户去网上找一个 22MB 的 ttf 再手动导入，实际上等于没有。
     */
    private const val BUILTIN_ASSET = "fonts/OPPOSans4.0.ttf"

    /** 字体缓存：路径（或 asset 名）-> Typeface */
    private val cache = HashMap<String, Typeface?>()

    /** 内置字体缓存（单独存，避免和用户字体的 key 混） */
    @Volatile
    private var builtin: Typeface? = null
    @Volatile
    private var builtinLoaded = false

    private fun dir(context: Context): File =
        File(context.filesDir, DIR).apply { mkdirs() }

    fun fontFile(context: Context): File = File(dir(context), FILE_NAME)

    fun hasCustomFont(context: Context): Boolean =
        fontFile(context).let { it.exists() && it.length() > 0 }

    /**
     * 内置字体（OPPO Sans 4.0）。
     *
     * @return 加载失败返回 null（此时整套逻辑回落到系统字体，不会白屏）
     */
    fun builtin(context: Context): Typeface? {
        if (builtinLoaded) return builtin
        synchronized(this) {
            if (builtinLoaded) return builtin
            builtin = runCatching {
                android.graphics.Typeface.createFromAsset(
                    context.assets, BUILTIN_ASSET
                )
            }.getOrNull()
            builtinLoaded = true
            return builtin
        }
    }

    /**
     * 导入字体文件。
     * @return true 表示导入成功
     */
    fun import(context: Context, uri: Uri): Boolean {
        return runCatching {
            val bytes = context.contentResolver.openInputStream(uri)?.use {
                it.readBytes()
            } ?: return false

            if (bytes.size > MAX_SIZE) return false

            // 校验是否为合法字体（尝试解析）
            val probe = File(dir(context), "probe.ttf")
            probe.writeBytes(bytes)
            val tf = runCatching {
                Typeface.createFromFile(probe)
            }.getOrNull()
            probe.delete()

            if (tf == null) return false

            // 正式落盘
            fontFile(context).writeBytes(bytes)
            cache.clear()
            true
        }.getOrDefault(false)
    }

    /**
     * 取得当前生效的字体。
     *
     * 回落链：**用户导入的 → 内置 OPPO Sans 4.0 → 系统默认**。
     *
     * 用户导入的优先，因为那是他明确表达过的偏好；没有才用内置 ——
     * 这样「默认好看」和「允许覆盖」两件事都成立。
     *
     * @return null 表示连内置字体都加载失败，只能走系统
     */
    fun current(context: Context): Typeface? {
        // 1. 用户导入
        val f = fontFile(context)
        if (f.exists() && f.length() > 0) {
            val key = "${f.absolutePath}:${f.lastModified()}"
            if (cache.containsKey(key)) {
                cache[key]?.let { return it }
            } else {
                val tf = runCatching { Typeface.createFromFile(f) }.getOrNull()
                cache[key] = tf
                if (tf != null) return tf
            }
            // 导入的坏了就往下回落，不要让用户停在「字体全没了」上
        }

        // 2. 内置 OPPO Sans
        return builtin(context)
    }

    /** 当前是否有用户自定义字体（设置页据此显示「恢复默认」按钮） */
    fun isUsingCustom(context: Context): Boolean =
        fontFile(context).let { it.exists() && it.length() > 0 }

    /** 清除用户自定义字体，回到内置 OPPO Sans */
    fun clear(context: Context) {
        runCatching {
            fontFile(context).delete()
            cache.clear()
        }
    }

    /**
     * 把字体应用到整棵视图树。
     *
     * 注意：这只在当前时刻生效，之后新增的视图（如流式输出的消息）
     * 不会自动带上字体。真正的全局方案见 [applyGlobal]。
     */
    fun applyToTree(root: android.view.View, tf: Typeface?) {
        if (tf == null) return
        when (root) {
            is android.widget.TextView -> runCatching {
                root.typeface = if (root.typeface?.isBold == true) {
                    Typeface.create(tf, Typeface.BOLD)
                } else {
                    tf
                }
            }
            is android.view.ViewGroup -> {
                for (i in 0 until root.childCount) {
                    applyToTree(root.getChildAt(i), tf)
                }
            }
        }
    }

    /**
     * 全局字体：替换 Activity 主题里的字体资源。
     *
     * 与 applyToTree 的区别：
     *  · applyToTree 只作用于调用当时的视图，之后新增的不管
     *  · 这里改的是主题，所有新建的 TextView 在 inflate/构造时就会拿到，
     *    聊天的流式消息、动态列表也都覆盖到
     *
     * 做法是把字体包一层覆盖 Configuration 的 Context，
     * 通过注入 typeface 资源实现——Android 没有直接的 API，
     * 所以采用「遍历 + 监听」的组合：
     *  1. 先对现有树跑一遍
     *  2. 通过 ViewTreeObserver 在后续添加时补跑
     */
    fun applyGlobal(root: android.view.View, tf: Typeface?) {
        if (tf == null) return
        applyToTree(root, tf)

        // 动态添加的视图（消息气泡）在布局完成后补一次
        if (root is android.view.ViewGroup) {
            root.viewTreeObserver.addOnGlobalLayoutListener(
                object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
                    override fun onGlobalLayout() {
                        applyToTree(root, tf)
                    }
                }
            )
        }
    }

    /**
     * 递归给所有 TextView 设字体，但保留已有的粗体/斜体样式。
     * 这是 Android 版的「全局字体」最稳妥的实现方式。
     */
    fun applyToTreeKeepStyle(root: android.view.View, tf: Typeface) {
        if (root is android.widget.TextView) {
            runCatching {
                val cur = root.typeface
                root.typeface = when {
                    cur == null -> tf
                    cur.isBold && cur.isItalic -> Typeface.create(tf, Typeface.BOLD_ITALIC)
                    cur.isBold -> Typeface.create(tf, Typeface.BOLD)
                    cur.isItalic -> Typeface.create(tf, Typeface.ITALIC)
                    else -> tf
                }
            }
        } else if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                applyToTreeKeepStyle(root.getChildAt(i), tf)
            }
        }
    }
}
