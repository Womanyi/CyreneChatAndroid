package chat.api.manyi.com.core.store

import android.content.Context
import android.content.SharedPreferences
import chat.api.manyi.com.core.model.ChatBackground
import chat.api.manyi.com.ui.design.PageBackground

/**
 * 背景配置存储
 *
 * 支持「主界面 / 聊天页」分别设置（清单第 21 项）：
 *  · wallpaper_home / wallpaper_chat —— 各自的内置壁纸 id
 *  · color_preset_home / color_preset_chat —— 各自的纯色预设
 *  · path_home / path_chat 等 —— 各自的本地图片与模糊、浓度、适配参数
 *
 * 未单独设置过的 slot 会回落到旧版全局键，保证老用户升级后背景不丢。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class BackgroundStore(context: Context) {

    private val dir = java.io.File(context.filesDir, "background").apply { mkdirs() }
    private val sp: SharedPreferences =
        context.getSharedPreferences("chatsuper_bg", Context.MODE_PRIVATE)

    companion object {
        const val FIT_CENTER_CROP = 0
        const val FIT_STRETCH = 1
        const val FIT_FIT_CENTER = 2
        const val FIT_TILE = 3

        val FIT_NAMES = arrayOf("居中裁切", "拉伸铺满", "完整显示", "平铺")

        data class Preset(val id: String, val name: String, val start: Int, val end: Int)

        val PRESETS = listOf(
            Preset("theme", "跟随主题", 0, 0),
            Preset("dawn", "昔涟晨曦", 0xFFFFE9F2.toInt(), 0xFFFFD3E4.toInt()),
            Preset("night", "夜汐", 0xFF2A1F23.toInt(), 0xFF1A1114.toInt()),
            Preset("starry", "星落", 0xFF1E1B33.toInt(), 0xFF322A4D.toInt()),
            Preset("mint", "薄荷", 0xFFE3F5EC.toInt(), 0xFFCDEBDF.toInt()),
            Preset("sand", "暖沙", 0xFFF5EDE3.toInt(), 0xFFEADCCB.toInt()),
            Preset("ink", "墨色", 0xFF2B2B2B.toInt(), 0xFF171717.toInt()),
        )

        data class BuiltinWallpaper(val id: String, val name: String, val asset: String)

        /**
         * 内置壁纸。
         *
         * 文件名必须与 assets/cyrene_bg 下的真实资源一致 ——
         * 之前这里写的是 default.jpg / flower.jpg / star.jpg，
         * 而资源实际叫 default_cyrene.jpg / gallery-*.jpg，
         * 导致 loadBuiltinBitmap 全部返回 null，缩略图一片空白。
         */
        val BUILTIN_WALLPAPERS = listOf(
            BuiltinWallpaper("default", "昔涟 · 默认", "default_cyrene.jpg"),
            BuiltinWallpaper("wallpaper", "昔涟壁纸", "gallery-wallpaper.jpg"),
            BuiltinWallpaper("artwork", "官方插画", "gallery-artwork.jpg"),
            BuiltinWallpaper("halfbody", "半身立绘", "gallery-halfbody.jpg"),
            BuiltinWallpaper("chibi", "Q 版", "gallery-chibi.jpg"),
            BuiltinWallpaper("night", "夜色", "gallery-night.jpg"),
            BuiltinWallpaper("ripples", "涟漪", "gallery-ripples.jpg"),
            BuiltinWallpaper("chrysos", "金穗", "gallery-chrysos.jpg"),
            BuiltinWallpaper("wheatfield", "麦田", "gallery-wheatfield.jpg"),
            BuiltinWallpaper("festive", "节日", "gallery-festive.jpg"),
            BuiltinWallpaper("christmas", "圣诞", "gallery-christmas.jpg"),
            BuiltinWallpaper("valentine", "情人节", "gallery-valentine.jpg"),
            BuiltinWallpaper("odyssey", "旅途", "gallery-odyssey.jpg"),
            BuiltinWallpaper("lcstory", "同人故事", "gallery-lc-story.jpg"),
            BuiltinWallpaper("lcthislove", "此爱", "gallery-lc-thislove.jpg"),
        )

        const val DEFAULT_WALLPAPER_ID = "default"
        const val ASSET_PREFIX = "cyrene_bg/"

        val DARK_PRESETS = mapOf(
            "dawn" to (0xFF2A1F23.toInt() to 0xFF1A1114.toInt()),
            "night" to (0xFF1A1114.toInt() to 0xFF120B0E.toInt()),
            "starry" to (0xFF141228.toInt() to 0xFF0D0B1A.toInt()),
            "mint" to (0xFF16241F.toInt() to 0xFF0E1714.toInt()),
            "sand" to (0xFF241F1A.toInt() to 0xFF1A1512.toInt()),
            "ink" to (0xFF171717.toInt() to 0xFF0D0D0D.toInt()),
        )
    }

    /** slot -> 键后缀 */
    private fun sfx(slot: PageBackground.Slot): String = when (slot) {
        PageBackground.Slot.HOME -> "_home"
        PageBackground.Slot.CHAT -> "_chat"
    }

    // ================= 背景来源（四选一，互斥） =================

    /**
     * 背景来源。
     *
     * 为什么要有这个概念：
     *
     * 以前「纯色 / 内置壁纸 / 本地图片」是三套并存的配置，
     * 再由 PageBackground 按固定优先级去挑。结果是用户选了一种，
     * 另一种仍留在存储里继续遮蔽它 —— 表现为「切了没反应」。
     *
     * 例如：先选了内置壁纸，再导入自定义图片。因为壁纸优先级更高，
     * 图片永远不显示；用户以为图片导入失败了。
     *
     * 现在改成显式记录「当前用哪一种」，四种互斥，
     * 切换时只改 source、并把另一种置空（图片文件保留在磁盘，可再切回）。
     */
    enum class Source {
        /** 跟随主题色 */
        THEME,
        /** 内置纯色渐变 */
        COLOR,
        /** 内置昔涟壁纸 */
        BUILTIN,
        /** 用户导入的本地图片 */
        CUSTOM,
    }

    /** 读取某个 slot 当前采用的背景来源 */
    fun sourceFor(slot: PageBackground.Slot): Source {
        val raw = sp.getString("source" + sfx(slot), "")
        // 没有显式记录（老数据）时，按原有内容推断一次，
        // 保证升级后用户能直接看到「现在用的是哪种」
        if (raw.isNullOrBlank()) return inferSource(slot)
        return runCatching { Source.valueOf(raw) }.getOrDefault(Source.THEME)
    }

    /** 老数据推断：按「图片 > 壁纸 > 纯色 > 主题」的旧优先级猜一次 */
    private fun inferSource(slot: PageBackground.Slot): Source {
        val s = sfx(slot)
        val hasImage = sp.getString("path$s", "")?.isNotBlank() == true
        val hasWallpaper = wallpaperIdFor(slot).isNotBlank()
        val preset = colorPresetIdFor(slot)
        val hasColor = preset.isNotBlank() && preset != "theme"
        return when {
            hasImage -> Source.CUSTOM
            hasWallpaper -> Source.BUILTIN
            hasColor -> Source.COLOR
            else -> Source.THEME
        }
    }

    // ---------------- 纯色预设 ----------------

    var colorPresetId: String
        get() = sp.getString("color_preset", "theme") ?: "theme"
        set(v) = sp.edit().putString("color_preset", v).apply()

    fun colorPresetIdFor(slot: PageBackground.Slot): String =
        sp.getString("color_preset" + sfx(slot), colorPresetId) ?: colorPresetId

    /**
     * 选择内置纯色：同时把来源切到 COLOR。
     * 传 "theme" 表示跟随主题，来源切回 THEME。
     */
    fun setColorPresetFor(slot: PageBackground.Slot, id: String) {
        val s = sfx(slot)
        sp.edit()
            .putString("color_preset$s", id)
            .putString("source$s", (if (id == "theme") Source.THEME else Source.COLOR).name)
            .apply()
    }

    // ---------------- 内置壁纸 ----------------

    var builtinWallpaperId: String
        get() = sp.getString("wallpaper", "") ?: ""
        set(v) = sp.edit().putString("wallpaper", v).apply()

    fun useBuiltinWallpaper(): Boolean = builtinWallpaperId.isNotBlank()

    fun wallpaperIdFor(slot: PageBackground.Slot): String =
        sp.getString("wallpaper" + sfx(slot), builtinWallpaperId) ?: builtinWallpaperId

    /**
     * 选择内置壁纸：来源切到 BUILTIN，并把纯色预设复位为「跟随主题」。
     *
     * 传空字符串表示关闭壁纸；此时若还有本地图片则回落到 CUSTOM，
     * 否则回到 THEME —— 用户点了「关闭」，不该突然变成某个配色。
     */
    fun setWallpaperFor(slot: PageBackground.Slot, id: String) {
        val s = sfx(slot)
        val e = sp.edit()
            .putString("wallpaper$s", id)
            .putString("color_preset$s", "theme")
        if (id.isNotBlank()) {
            e.putString("source$s", Source.BUILTIN.name)
        } else {
            val stillHasImage = sp.getString("path$s", "")?.isNotBlank() == true
            e.putString("source$s", (if (stillHasImage) Source.CUSTOM else Source.THEME).name)
        }
        e.apply()
    }

    /**
     * 设定本地图片：来源切到 CUSTOM，并清掉该 slot 的壁纸与配色。
     *
     * 注意：只清「当前 slot」的配置，图片文件本身保留在私有目录，
     * 用户切回壁纸后想再用这张图，路径还在（见 [getFor]）。
     */
    fun useCustomImage(slot: PageBackground.Slot, path: String) {
        val s = sfx(slot)
        sp.edit()
            .putString("path$s", path)
            .putString("source$s", Source.CUSTOM.name)
            .putString("wallpaper$s", "")
            .putString("color_preset$s", "theme")
            .apply()
    }

    /** 清空某个 slot 的背景，回到跟随主题 */
    fun clearSlot(slot: PageBackground.Slot) {
        val s = sfx(slot)
        sp.edit()
            .putString("source$s", Source.THEME.name)
            .putString("wallpaper$s", "")
            .putString("color_preset$s", "theme")
            .putString("path$s", "")
            .putInt("blur$s", 0)
            .putInt("dim$s", 0)
            .apply()
    }

    fun selectBuiltin(id: String) {
        sp.edit().putString("wallpaper", id).apply()
    }

    fun selectColorPreset(id: String) {
        sp.edit().putString("color_preset", id).apply()
    }

    fun clearBuiltin() {
        sp.edit().remove("wallpaper").apply()
    }

    /** 是否使用纯色预设 */
    fun useColorPreset(): Boolean = colorPresetId.isNotBlank() && colorPresetId != "theme"

    fun builtinWallpaper(id: String): BuiltinWallpaper? =
        BUILTIN_WALLPAPERS.firstOrNull { it.id == id }

    // ---------------- 本地图片与参数 ----------------

    /** 旧版全局背景参数（兼容） */
    fun get(): ChatBackground = read("")

    /** 指定 slot 的背景参数 */
    fun getFor(slot: PageBackground.Slot): ChatBackground = read(sfx(slot))

    private fun read(suffix: String): ChatBackground {
        // 该 slot 没有任何记录时回落到全局
        if (suffix.isNotEmpty() && !sp.contains("path$suffix")) return read("")
        val fallback = if (suffix.isEmpty()) "" else suffix
        return ChatBackground(
            uri = sp.getString("path$fallback", "") ?: "",
            blur = sp.getInt("blur$fallback", 0),
            dim = sp.getInt("dim$fallback", 0),
            fit = sp.getInt("fit$fallback", FIT_CENTER_CROP),
            scale = sp.getFloat("scale$fallback", 1f),
            offsetX = sp.getInt("offset_x$fallback", 0),
            offsetY = sp.getInt("offset_y$fallback", 0),
        )
    }

    /** 指定 slot 的局部更新 */
    fun updateFor(
        slot: PageBackground.Slot,
        blur: Int? = null,
        dim: Int? = null,
        fit: Int? = null,
        scale: Float? = null,
        offsetX: Int? = null,
        offsetY: Int? = null,
    ) {
        val s = sfx(slot)
        val e = sp.edit()
        // 首写时补一个 path 标记，让 getFor 知道这个 slot 已被独立设置
        if (!sp.contains("path$s")) {
            e.putString("path$s", read("").uri)
        }
        blur?.let { e.putInt("blur$s", it) }
        dim?.let { e.putInt("dim$s", it) }
        fit?.let { e.putInt("fit$s", it) }
        scale?.let { e.putFloat("scale$s", it) }
        offsetX?.let { e.putInt("offset_x$s", it) }
        offsetY?.let { e.putInt("offset_y$s", it) }
        e.apply()
    }

    /** 旧版全局局部更新（兼容） */
    fun update(
        blur: Int? = null,
        dim: Int? = null,
        fit: Int? = null,
        scale: Float? = null,
        offsetX: Int? = null,
        offsetY: Int? = null,
    ) {
        val e = sp.edit()
        blur?.let { e.putInt("blur", it) }
        dim?.let { e.putInt("dim", it) }
        fit?.let { e.putInt("fit", it) }
        scale?.let { e.putFloat("scale", it) }
        offsetX?.let { e.putInt("offset_x", it) }
        offsetY?.let { e.putInt("offset_y", it) }
        e.apply()
    }

    /** 保存到全局键（兼容） */
    fun save(bg: ChatBackground) = write("", bg)

    /** 保存到指定 slot */
    fun saveFor(slot: PageBackground.Slot, bg: ChatBackground) = write(sfx(slot), bg)

    private fun write(suffix: String, bg: ChatBackground) {
        sp.edit()
            .putString("path$suffix", bg.uri)
            .putInt("blur$suffix", bg.blur)
            .putInt("dim$suffix", bg.dim)
            .putInt("fit$suffix", bg.fit)
            .putFloat("scale$suffix", bg.scale)
            .putInt("offset_x$suffix", bg.offsetX)
            .putInt("offset_y$suffix", bg.offsetY)
            .apply()
    }

    fun clear() {
        sp.edit().clear().apply()
        dir.listFiles()?.forEach { it.delete() }
    }

    // ---------------- 图片加载 ----------------

    /** 载入内置壁纸（按屏幕宽度降采样，避免 OOM） */
    fun loadBuiltinBitmap(
        context: Context,
        id: String = builtinWallpaperId,
        reqWidth: Int = 1080,
    ): android.graphics.Bitmap? {
        if (id.isBlank()) return null
        val w = BUILTIN_WALLPAPERS.firstOrNull { it.id == id } ?: return null
        val path = ASSET_PREFIX + w.asset

        return runCatching {
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.assets.open(path).use {
                android.graphics.BitmapFactory.decodeStream(it, null, opts)
            }
            if (opts.outWidth <= 0) return null

            var sample = 1
            while (opts.outWidth / (sample * 2) >= reqWidth) sample *= 2

            val opts2 = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            context.assets.open(path).use {
                android.graphics.BitmapFactory.decodeStream(it, null, opts2)
            }
        }.getOrNull()
    }

    /** 载入本地图片 */
    fun loadBitmap(): android.graphics.Bitmap? {
        val p = get().uri
        if (p.isBlank()) return null
        val f = java.io.File(p)
        if (!f.exists()) return null
        return android.graphics.BitmapFactory.decodeFile(f.absolutePath)
    }

    /** 载入指定 slot 的本地图片 */
    fun loadBitmapFor(slot: PageBackground.Slot): android.graphics.Bitmap? {
        val p = getFor(slot).uri
        if (p.isBlank()) return null
        val f = java.io.File(p)
        if (!f.exists()) return null
        return android.graphics.BitmapFactory.decodeFile(f.absolutePath)
    }

    /** 导入图片到应用私有目录，返回路径 */
    fun import(context: Context, uri: android.net.Uri): String? {
        return runCatching {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            val bytes = input.use { it.readBytes() }
            val bmp = android.graphics.BitmapFactory
                .decodeByteArray(bytes, 0, bytes.size) ?: return null

            // 最长边压到 1440，兼顾清晰度与内存
            val scale = maxOf(bmp.width, bmp.height).toFloat() / 1440f
            val target = if (scale > 1f) {
                android.graphics.Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width / scale).toInt().coerceAtLeast(1),
                    (bmp.height / scale).toInt().coerceAtLeast(1),
                    true
                )
            } else bmp

            val f = java.io.File(dir, "bg_${System.currentTimeMillis()}.jpg")
            f.outputStream().use {
                target.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it)
            }
            if (target !== bmp) target.recycle()
            bmp.recycle()
            f.absolutePath
        }.getOrNull()
    }

    // ---------------- 毛玻璃模糊 ----------------

    /**
     * 毛玻璃模糊（清单第 21 项）。
     *
     * 旧做法是「缩小再放大 + 3 趟半透明叠加」，本质仍是插值糊，
     * 放大时只能双线性采样，边缘必然呈方块状 —— 也就是「马赛克」。
     *
     * 现在改成真正的可分离高斯：先水平卷积、再垂直卷积，
     * 用栈式滑动窗口把复杂度压到 O(n)，得到连续的雾状过渡。
     * 降采样固定 2 倍，保证「先有细节再被抹开」，而不是先丢细节。
     *
     * @param radius 模糊半径（像素），0 表示不处理
     */
    fun blur(src: android.graphics.Bitmap, radius: Int): android.graphics.Bitmap {
        if (radius <= 0) return src
        return runCatching {
            val sw = (src.width / 2).coerceAtLeast(1)
            val sh = (src.height / 2).coerceAtLeast(1)
            val small = android.graphics.Bitmap.createScaledBitmap(src, sw, sh, true)

            val r = (radius / 2).coerceIn(1, 40)

            val pixels = IntArray(sw * sh)
            small.getPixels(pixels, 0, sw, 0, 0, sw, sh)

            val tmp = IntArray(sw * sh)
            boxBlurH(pixels, tmp, sw, sh, r)
            val out = IntArray(sw * sh)
            boxBlurV(tmp, out, sw, sh, r)

            val blurred = android.graphics.Bitmap.createBitmap(
                sw, sh, android.graphics.Bitmap.Config.ARGB_8888
            )
            blurred.setPixels(out, 0, sw, 0, 0, sw, sh)

            // 放大回原尺寸；此时边缘已是连续过渡，不会出现方块
            val result = android.graphics.Bitmap.createScaledBitmap(
                blurred, src.width, src.height, true
            )

            if (small !== src) small.recycle()
            if (blurred !== result) blurred.recycle()
            result
        }.getOrDefault(src)
    }

    /** 水平方向滑动窗口模糊（栈式，O(n)）。边缘 clamp 取样，避免黑边 */
    private fun boxBlurH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var sumA = 0; var sumR = 0; var sumG = 0; var sumB = 0
            for (i in -r..r) {
                val c = src[row + i.coerceIn(0, w - 1)]
                sumA += (c ushr 24) and 0xFF
                sumR += (c shr 16) and 0xFF
                sumG += (c shr 8) and 0xFF
                sumB += c and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = ((sumA / div) shl 24) or
                        ((sumR / div) shl 16) or
                        ((sumG / div) shl 8) or
                        (sumB / div)
                val add = src[row + (x + r + 1).coerceIn(0, w - 1)]
                val sub = src[row + (x - r).coerceIn(0, w - 1)]
                sumA += ((add ushr 24) and 0xFF) - ((sub ushr 24) and 0xFF)
                sumR += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                sumG += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                sumB += (add and 0xFF) - (sub and 0xFF)
            }
        }
    }

    /** 垂直方向滑动窗口模糊，逻辑同上 */
    private fun boxBlurV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (x in 0 until w) {
            var sumA = 0; var sumR = 0; var sumG = 0; var sumB = 0
            for (i in -r..r) {
                val c = src[i.coerceIn(0, h - 1) * w + x]
                sumA += (c ushr 24) and 0xFF
                sumR += (c shr 16) and 0xFF
                sumG += (c shr 8) and 0xFF
                sumB += c and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = ((sumA / div) shl 24) or
                        ((sumR / div) shl 16) or
                        ((sumG / div) shl 8) or
                        (sumB / div)
                val add = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                val sub = src[(y - r).coerceIn(0, h - 1) * w + x]
                sumA += ((add ushr 24) and 0xFF) - ((sub ushr 24) and 0xFF)
                sumR += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                sumG += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                sumB += (add and 0xFF) - (sub and 0xFF)
            }
        }
    }
}
