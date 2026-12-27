package chat.api.manyi.com.core.auth

/**
 * 二维码编码器（字节模式 / 纠错等级 M / 版本 1~10）
 *
 * ## 为什么要自己写
 *
 * 登录页需要在 WebView 里显示二维码，而网络受限、拿不到第三方库，
 * 也不该为一个二维码往 APK 里塞 zxing（约 200KB）。
 *
 * ## 之前那一版为什么扫不出来
 *
 * 上一版只做了「数据编码 + Reed-Solomon + 填格子」，
 * 漏了二维码规范里**两个必需部分**：
 *
 *   ① **格式信息（format information）**
 *      15 位的区域，告诉扫码器「纠错等级 + 用哪个掩码」。
 *      不写它，扫码器连怎么读都不知道，直接判定为无效码。
 *
 *   ② **掩码（mask）**
 *      数据区不能直接填原码，必须先按 8 种掩码之一做异或。
 *      目的是打散大片同色区域，否则扫码器很难定位模块边界。
 *
 * 看起来"就是一片黑白格子"、肉眼看很正常，实际扫不出来 —— 就是这个原因。
 *
 * 现在两者都补齐，并且掩码是**按规范评分选最优**（不是随便挑一个）。
 *
 * ## 为什么放在 Kotlin 侧算
 *
 * 计算逻辑放在 Kotlin 可以用单元测试验矩阵，页面只负责把布尔矩阵画成
 * canvas 格子。比把几百行算法塞进 HTML 字符串里可靠得多。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object QrEncoder {

    /** 纠错等级 M 的块结构：[每块纠错码字数, 分块表(块数, 每块数据码字数)...] */
    private data class BlockSpec(
        val ecPerBlock: Int,
        val groups: List<Pair<Int, Int>>,
    )

    /** 版本 1~10（只覆盖这十档，登录 URL 用不到更大） */
    private val BLOCKS = mapOf(
        1 to BlockSpec(10, listOf(1 to 16)),
        2 to BlockSpec(16, listOf(1 to 28)),
        3 to BlockSpec(26, listOf(1 to 44)),
        4 to BlockSpec(18, listOf(2 to 32)),
        5 to BlockSpec(24, listOf(2 to 43)),
        6 to BlockSpec(16, listOf(4 to 27)),
        7 to BlockSpec(18, listOf(4 to 31)),
        8 to BlockSpec(22, listOf(2 to 38, 2 to 39)),
        9 to BlockSpec(22, listOf(3 to 36, 2 to 37)),
        10 to BlockSpec(26, listOf(4 to 43, 1 to 44)),
    )

    /** 对齐图案中心坐标（版本 1 没有） */
    private val ALIGN_POS = mapOf(
        1 to intArrayOf(),
        2 to intArrayOf(6, 18),
        3 to intArrayOf(6, 22),
        4 to intArrayOf(6, 26),
        5 to intArrayOf(6, 30),
        6 to intArrayOf(6, 34),
        7 to intArrayOf(6, 22, 38),
        8 to intArrayOf(6, 24, 42),
        9 to intArrayOf(6, 26, 46),
        10 to intArrayOf(6, 28, 50),
    )

    /** 该版本的数据码字总数 */
    private fun dataCodewords(ver: Int): Int =
        BLOCKS.getValue(ver).groups.sumOf { it.first * it.second }

    /**
     * 编码成布尔矩阵。
     *
     * @param text 要编码的内容
     * @param forceMask 指定掩码（0~7）；传 -1 表示按规范评分自动选最优
     * @return `matrix[y][x]`，true 为黑；内容过长时返回 null
     */
    fun encode(text: String, forceMask: Int = -1): Array<BooleanArray>? {
        val bytes = text.toByteArray(Charsets.UTF_8)

        // ---- 选版本 ----
        var ver = 0
        for (v in 1..10) {
            val headerBits = 4 + (if (v <= 9) 8 else 16)
            if (headerBits + bytes.size * 8 <= dataCodewords(v) * 8) {
                ver = v
                break
            }
        }
        if (ver == 0) return null

        val codewords = buildCodewords(bytes, ver)
        val size = 17 + ver * 4

        // 先建两张表：模块值 + 是否属于功能图形
        val modules = Array(size) { BooleanArray(size) }
        val isFunction = Array(size) { BooleanArray(size) }

        drawFunctionPatterns(modules, isFunction, ver)
        placeData(modules, isFunction, codewords)

        // ---- 选掩码 ----
        val mask = if (forceMask in 0..7) forceMask else pickBestMask(modules, isFunction, size, ver)

        // ---- 应用到矩阵 ----
        applyMask(modules, isFunction, mask)

        // ---- 写格式信息（这一步之前完全缺失，所以扫不出来）----
        drawFormatInfo(modules, mask)
        if (ver >= 7) drawVersionInfo(modules, ver)

        return modules
    }

    // ================= 数据编码 =================

    private fun buildCodewords(bytes: ByteArray, ver: Int): IntArray {
        val capBits = dataCodewords(ver) * 8
        val bits = ArrayList<Boolean>(capBits)

        fun push(value: Int, len: Int) {
            for (i in len - 1 downTo 0) bits.add((value shr i) and 1 == 1)
        }

        push(4, 4)                                   // 字节模式
        push(bytes.size, if (ver <= 9) 8 else 16)    // 长度
        for (b in bytes) push(b.toInt() and 0xFF, 8)

        // 结束符（最多 4 位），然后补到字节边界
        val term = minOf(4, capBits - bits.size)
        push(0, term)
        while (bits.size % 8 != 0) bits.add(false)

        // 填充字节 0xEC / 0x11 交替
        val pad = intArrayOf(0xEC, 0x11)
        var i = 0
        while (bits.size < capBits) {
            push(pad[i % 2], 8)
            i++
        }

        // 转成码字
        val dcw = IntArray(bits.size / 8)
        for (k in dcw.indices) {
            var v = 0
            for (j in 0 until 8) {
                v = (v shl 1) or (if (bits[k * 8 + j]) 1 else 0)
            }
            dcw[k] = v
        }

        // ---- 分块 + RS 纠错 + 交织 ----
        val spec = BLOCKS.getValue(ver)
        val dataBlocks = ArrayList<IntArray>()
        val ecBlocks = ArrayList<IntArray>()
        var off = 0
        for ((count, per) in spec.groups) {
            repeat(count) {
                val d = dcw.copyOfRange(off, off + per)
                off += per
                dataBlocks.add(d)
                ecBlocks.add(rsEncode(d, spec.ecPerBlock))
            }
        }

        val maxDataLen = dataBlocks.maxOf { it.size }
        val out = IntArray(0).toMutableList()
        for (i in 0 until maxDataLen) {
            for (b in dataBlocks) if (i < b.size) out.add(b[i])
        }
        for (i in 0 until spec.ecPerBlock) {
            for (e in ecBlocks) out.add(e[i])
        }
        return out.toIntArray()
    }

    // ================= Reed-Solomon（GF(256)）=================

    private val expTable = IntArray(512)
    private val logTable = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            expTable[i] = x
            logTable[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) expTable[i] = expTable[i - 255]
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else expTable[logTable[a] + logTable[b]]

    private fun rsEncode(data: IntArray, ecCount: Int): IntArray {
        // 生成多项式
        var gen = intArrayOf(1)
        for (i in 0 until ecCount) {
            val next = IntArray(gen.size + 1)
            for (j in gen.indices) {
                next[j] = next[j] xor gen[j]
                next[j + 1] = next[j + 1] xor gfMul(gen[j], expTable[i])
            }
            gen = next
        }

        val buf = IntArray(data.size + ecCount)
        data.copyInto(buf)
        for (i in data.indices) {
            val coef = buf[i]
            if (coef == 0) continue
            for (j in gen.indices) {
                buf[i + j] = buf[i + j] xor gfMul(gen[j], coef)
            }
        }
        return buf.copyOfRange(data.size, buf.size)
    }

    // ================= 功能图形 =================

    private fun drawFunctionPatterns(
        m: Array<BooleanArray>,
        fn: Array<BooleanArray>,
        ver: Int,
    ) {
        val size = m.size

        // 三个定位角（含分隔白边）
        drawFinder(m, fn, 0, 0)
        drawFinder(m, fn, 0, size - 7)
        drawFinder(m, fn, size - 7, 0)

        // 时序线
        for (i in 8 until size - 8) {
            val on = i % 2 == 0
            m[6][i] = on; fn[6][i] = true
            m[i][6] = on; fn[i][6] = true
        }

        // 对齐图案（跳过与定位角重叠的位置）
        val pos = ALIGN_POS[ver] ?: intArrayOf()
        for (r in pos) {
            for (c in pos) {
                if (fn[r][c]) continue
                for (dr in -2..2) {
                    for (dc in -2..2) {
                        val rr = r + dr
                        val cc = c + dc
                        if (rr !in 0 until size || cc !in 0 until size) continue
                        m[rr][cc] = maxOf(kotlin.math.abs(dr), kotlin.math.abs(dc)) != 1
                        fn[rr][cc] = true
                    }
                }
            }
        }

        // 格式信息区域先占位（稍后写真正值）
        for (i in 0 until 9) {
            if (i != 6) {
                fn[8][i] = true; fn[i][8] = true
            }
        }
        for (i in 0 until 8) {
            fn[8][size - 1 - i] = true
            fn[size - 1 - i][8] = true
        }
        fn[8][6] = true; fn[6][8] = true
        fn[size - 8][8] = true

        // 版本信息区域（7 及以上）
        if (ver >= 7) {
            for (i in 0 until 6) {
                for (j in 0 until 3) {
                    fn[size - 11 + j][i] = true
                    fn[i][size - 11 + j] = true
                }
            }
        }
    }

    /** 定位角：7×7 的「回」字，外侧留一圈白边 */
    private fun drawFinder(
        m: Array<BooleanArray>,
        fn: Array<BooleanArray>,
        top: Int,
        left: Int,
    ) {
        val size = m.size
        for (dr in -1..7) {
            for (dc in -1..7) {
                val r = top + dr
                val c = left + dc
                if (r !in 0 until size || c !in 0 until size) continue
                val on = dr in 0..6 && dc in 0..6 &&
                        (dr == 0 || dr == 6 || dc == 0 || dc == 6 ||
                                (dr in 2..4 && dc in 2..4))
                m[r][c] = on
                fn[r][c] = true
            }
        }
    }

    // ================= 数据填充 =================

    private fun placeData(
        m: Array<BooleanArray>,
        fn: Array<BooleanArray>,
        codewords: IntArray,
    ) {
        val size = m.size
        var bitIndex = 0
        var upward = true

        var col = size - 1
        while (col > 0) {
            if (col == 6) col--   // 跳过竖直时序线
            for (k in 0 until size) {
                val row = if (upward) size - 1 - k else k
                for (c2 in 0..1) {
                    val cc = col - c2
                    if (cc < 0 || fn[row][cc]) continue
                    val bit = if (bitIndex < codewords.size * 8) {
                        (codewords[bitIndex ushr 3] ushr (7 - (bitIndex and 7))) and 1 == 1
                    } else {
                        false
                    }
                    m[row][cc] = bit
                    bitIndex++
                }
            }
            upward = !upward
            col -= 2
        }
    }

    // ================= 掩码 =================

    /** 8 种掩码函数（i=行, j=列） */
    private fun maskBit(mask: Int, i: Int, j: Int): Boolean = when (mask) {
        0 -> (i + j) % 2 == 0
        1 -> i % 2 == 0
        2 -> j % 3 == 0
        3 -> (i + j) % 3 == 0
        4 -> (i / 2 + j / 3) % 2 == 0
        5 -> (i * j) % 2 + (i * j) % 3 == 0
        6 -> ((i * j) % 2 + (i * j) % 3) % 2 == 0
        7 -> ((i * j) % 3 + (i + j) % 2) % 2 == 0
        else -> false
    }

    private fun applyMask(
        m: Array<BooleanArray>,
        fn: Array<BooleanArray>,
        mask: Int,
    ) {
        val size = m.size
        for (i in 0 until size) {
            for (j in 0 until size) {
                if (fn[i][j]) continue
                if (maskBit(mask, i, j)) m[i][j] = !m[i][j]
            }
        }
    }

    /**
     * 按规范的四条评分规则选最优掩码。
     *
     * 规则（ISO/IEC 18004）：
     *   ① 同色连续 5 个以上：每段扣 3 + (长度 - 5)
     *   ② 2×2 同色块：每块扣 3
     *   ③ 出现 1:1:3:1:1 的类定位角图案：每处扣 40
     *   ④ 黑色占比偏离 50%：按 5% 档扣分
     */
    private fun pickBestMask(
        base: Array<BooleanArray>,
        fn: Array<BooleanArray>,
        size: Int,
        ver: Int,
    ): Int {
        var bestMask = 0
        var bestScore = Int.MAX_VALUE

        for (mask in 0..7) {
            // 在副本上试
            val m = Array(size) { base[it].copyOf() }
            applyMask(m, fn, mask)
            drawFormatInfo(m, mask)
            if (ver >= 7) drawVersionInfo(m, ver)

            val score = penalty(m, size)
            if (score < bestScore) {
                bestScore = score
                bestMask = mask
            }
        }
        return bestMask
    }

    private fun penalty(m: Array<BooleanArray>, size: Int): Int {
        var score = 0

        // ---- 规则 1：行 / 列 连续同色 ----
        for (i in 0 until size) {
            var runColor = m[i][0]
            var runLen = 1
            for (j in 1 until size) {
                if (m[i][j] == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runColor = m[i][j]
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }
        for (j in 0 until size) {
            var runColor = m[0][j]
            var runLen = 1
            for (i in 1 until size) {
                if (m[i][j] == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runColor = m[i][j]
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }

        // ---- 规则 2：2×2 同色块 ----
        for (i in 0 until size - 1) {
            for (j in 0 until size - 1) {
                val v = m[i][j]
                if (m[i][j + 1] == v && m[i + 1][j] == v && m[i + 1][j + 1] == v) {
                    score += 3
                }
            }
        }

        // ---- 规则 3：类定位角图案 1:1:3:1:1 ----
        val pattern = booleanArrayOf(true, false, true, true, true, false, true)
        for (i in 0 until size) {
            for (j in 0..size - 7) {
                var ok = true
                for (k in 0..6) {
                    if (m[i][j + k] != pattern[k]) { ok = false; break }
                }
                if (ok) {
                    // 两侧要有 4 格空白才算
                    val leftClear = (j - 4 < 0) || (j - 1 downTo maxOf(0, j - 4)).all { !m[i][it] }
                    val rightClear = (j + 7 + 3 > size - 1) ||
                            ((j + 7)..minOf(size - 1, j + 10)).all { !m[i][it] }
                    if (leftClear || rightClear) score += 40
                }
            }
        }
        for (j in 0 until size) {
            for (i in 0..size - 7) {
                var ok = true
                for (k in 0..6) {
                    if (m[i + k][j] != pattern[k]) { ok = false; break }
                }
                if (ok) {
                    val upClear = (i - 4 < 0) || ((i - 1) downTo maxOf(0, i - 4)).all { !m[it][j] }
                    val downClear = (i + 10 > size - 1) ||
                            ((i + 7)..minOf(size - 1, i + 10)).all { !m[it][j] }
                    if (upClear || downClear) score += 40
                }
            }
        }

        // ---- 规则 4：黑色占比 ----
        var dark = 0
        for (i in 0 until size) for (j in 0 until size) if (m[i][j]) dark++
        val percent = dark * 100 / (size * size)
        val dev = kotlin.math.abs(percent - 50) / 5
        score += dev * 10

        return score
    }

    // ================= 格式信息 / 版本信息 =================

    /**
     * 写格式信息 —— **上一版缺失的关键一步**。
     *
     * 15 位 = 5 位数据 + 10 位 BCH 纠错，最后异或 0x5412。
     * 数据 5 位 = 2 位纠错等级（M = 00）+ 3 位掩码号。
     */
    private fun drawFormatInfo(m: Array<BooleanArray>, mask: Int) {
        val size = m.size
        val ecLevelM = 0   // M 等级 = 00b
        val data = (ecLevelM shl 3) or mask

        // BCH(15,5)，生成多项式 0x537，结果再异或 0x5412
        var d = data shl 10
        while (bchDigit(d) - bchDigit(0x537) >= 0) {
            d = d xor (0x537 shl (bchDigit(d) - bchDigit(0x537)))
        }
        val bits = ((data shl 10) or d) xor 0x5412

        // 两处写入（顺序与 ISO 一致）
        for (i in 0 until 15) {
            val on = (bits ushr i) and 1 == 1

            // ① 左上角周围
            when {
                i < 6 -> m[i][8] = on
                i < 8 -> m[i + 1][8] = on
                else -> m[size - 15 + i][8] = on
            }

            // ② 右上 / 左下
            when {
                i < 8 -> m[8][size - i - 1] = on
                i == 8 -> m[8][15 - i - 1 + 1] = on
                else -> m[8][15 - i - 1] = on
            }
        }

        // 暗模块（固定为黑）
        m[size - 8][8] = true
    }

    private fun bchDigit(x: Int): Int {
        var v = x
        var n = 0
        while (v != 0) {
            n++
            v = v ushr 1
        }
        return n
    }

    /** 版本信息（7 及以上才需要），18 位 BCH */
    private fun drawVersionInfo(m: Array<BooleanArray>, ver: Int) {
        val size = m.size
        var d = ver shl 12
        while (bchDigit(d) - bchDigit(0x1F25) >= 0) {
            d = d xor (0x1F25 shl (bchDigit(d) - bchDigit(0x1F25)))
        }
        val bits = (ver shl 12) or d

        for (i in 0 until 18) {
            val on = (bits ushr i) and 1 == 1
            val r = size - 11 + (i % 3)
            val c = i / 3
            m[r][c] = on
            m[c][r] = on
        }
    }

    /**
     * 把矩阵压成紧凑字符串，供页面渲染。
     *
     * 每行一个字符串，'1' = 黑、'0' = 白。比传 JSON 数组省一半体积。
     */
    fun toCompact(matrix: Array<BooleanArray>): String =
        matrix.joinToString("\n") { row ->
            row.joinToString("") { if (it) "1" else "0" }
        }
}
