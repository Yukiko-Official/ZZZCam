package com.zzzcam.app.filter

import android.content.Context
import android.graphics.Bitmap

/**
 * .cube 3D LUT 加载与应用（纯 CPU 三线性插值，无第三方依赖）。
 *
 * 支持 3D cube（LUT_3D_SIZE N，数据按 r 最快、g 次之、b 最慢排列），
 * 加载后常驻内存为 FloatArray（N^3 * 3 个 float，32 级约 393KB）。
 */
class CubeLut private constructor(
    val size: Int,
    /** 输出值顺序 [b][g][r]，索引 = ((b * size + g) * size + r) * 3 + channel */
    private val table: FloatArray
) {

    companion object {
        private val WS = Regex("\\s+")
        private val cache = HashMap<String, CubeLut>()

        /** 从 assets 加载（懒加载 + 缓存，线程安全） */
        fun load(context: Context, assetPath: String): CubeLut =
            synchronized(cache) {
                cache.getOrPut(assetPath) {
                    context.assets.open(assetPath).bufferedReader().use { parse(it) }
                }
            }

        /** 解析 .cube 文本：只认以数字开头且含 3 列浮点数的行，其余当关键字行跳过 */
        fun parse(reader: java.io.BufferedReader): CubeLut {
            var size = 0
            val values = ArrayList<Float>(32768 * 3)
            reader.forEachLine { raw ->
                val line = raw.trim()
                if (line.isEmpty()) return@forEachLine
                val c0 = line[0]
                if (!(c0.isDigit() || c0 == '.' || c0 == '-')) {
                    if (line.startsWith("LUT_3D_SIZE")) {
                        size = line.substringAfterLast(' ').trim().toInt()
                    }
                    return@forEachLine
                }
                val t = line.split(WS)
                if (t.size >= 3) {
                    values.add(t[0].toFloat())
                    values.add(t[1].toFloat())
                    values.add(t[2].toFloat())
                }
            }
            require(size > 1) { "cube: missing LUT_3D_SIZE" }
            require(values.size == size * size * size * 3) {
                "cube: expect ${size * size * size} entries, got ${values.size / 3}"
            }
            val arr = FloatArray(values.size)
            for (i in arr.indices) arr[i] = values[i]
            return CubeLut(size, arr)
        }
    }

    /**
     * 打包成 GPU 2D 图集纹理字节（RGBA8888，尺寸 N*N × N）：
     * 像素 (x, y) → 输入色 (r = x % N, b = x / N, g = y)，与 LutEffect 着色器约定一致。
     */
    fun textureBytes(): ByteArray {
        val n = size
        val out = ByteArray(n * n * n * 4)
        var p = 0
        for (g in 0 until n) {
            for (x in 0 until n * n) {
                val b = x / n
                val r = x % n
                val idx = ((b * n + g) * n + r) * 3
                out[p++] = (table[idx] * 255f).toInt().coerceIn(0, 255).toByte()
                out[p++] = (table[idx + 1] * 255f).toInt().coerceIn(0, 255).toByte()
                out[p++] = (table[idx + 2] * 255f).toInt().coerceIn(0, 255).toByte()
                out[p++] = 255.toByte()
            }
        }
        return out
    }

    /** 应用 LUT，返回新的 Bitmap（不改原图） */    fun applyToBitmap(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        val s = size
        val s2 = s * s
        val last = s - 1
        val scale = last / 255f
        val t = table

        for (i in pixels.indices) {
            val p = pixels[i]
            val rf = ((p shr 16) and 0xFF) * scale
            val gf = ((p shr 8) and 0xFF) * scale
            val bf = (p and 0xFF) * scale

            var ri = rf.toInt(); if (ri > last - 1) ri = last - 1
            var gi = gf.toInt(); if (gi > last - 1) gi = last - 1
            var bi = bf.toInt(); if (bi > last - 1) bi = last - 1
            val tr = rf - ri
            val tg = gf - gi
            val tb = bf - bi

            // 8 个角落的基索引（通道 0）
            val b00 = ((bi * s + gi) * s + ri) * 3
            val b10 = b00 + 3            // r+1
            val b01 = b00 + 3 * s        // g+1
            val b11 = b01 + 3            // r+1, g+1
            val bs = 3 * s2              // b+1 步长
            val b0_ = b00 + bs
            val b10_ = b10 + bs
            val b01_ = b01 + bs
            val b11_ = b11 + bs

            // 每通道：红方向插值 -> 绿方向 -> 蓝方向
            var c0 = t[b00] + (t[b10] - t[b00]) * tr
            var c1 = t[b01] + (t[b11] - t[b01]) * tr
            var c2 = t[b0_] + (t[b10_] - t[b0_]) * tr
            var c3 = t[b01_] + (t[b11_] - t[b01_]) * tr
            val lo0 = c0 + (c1 - c0) * tg
            val lo1 = c2 + (c3 - c2) * tg
            val nr = lo0 + (lo1 - lo0) * tb

            c0 = t[b00 + 1] + (t[b10 + 1] - t[b00 + 1]) * tr
            c1 = t[b01 + 1] + (t[b11 + 1] - t[b01 + 1]) * tr
            c2 = t[b0_ + 1] + (t[b10_ + 1] - t[b0_ + 1]) * tr
            c3 = t[b01_ + 1] + (t[b11_ + 1] - t[b01_ + 1]) * tr
            val lo2 = c0 + (c1 - c0) * tg
            val lo3 = c2 + (c3 - c2) * tg
            val ng = lo2 + (lo3 - lo2) * tb

            c0 = t[b00 + 2] + (t[b10 + 2] - t[b00 + 2]) * tr
            c1 = t[b01 + 2] + (t[b11 + 2] - t[b01 + 2]) * tr
            c2 = t[b0_ + 2] + (t[b10_ + 2] - t[b0_ + 2]) * tr
            c3 = t[b01_ + 2] + (t[b11_ + 2] - t[b01_ + 2]) * tr
            val lo4 = c0 + (c1 - c0) * tg
            val lo5 = c2 + (c3 - c2) * tg
            val nb = lo4 + (lo5 - lo4) * tb

            pixels[i] = (p and 0xFF000000.toInt()) or
                ((nr * 255f).coerceIn(0f, 255f).toInt() shl 16) or
                ((ng * 255f).coerceIn(0f, 255f).toInt() shl 8) or
                (nb * 255f).coerceIn(0f, 255f).toInt()
        }
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }
}
