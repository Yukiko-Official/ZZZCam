package com.zzzcam.app.filter

import android.content.Context
import android.graphics.Bitmap

/**
 * 滤镜：富士胶片模拟（3D LUT 烙印，纯 CPU 三线性插值）。
 *
 * LUT 来源与许可（assets/luts/）：
 *  - ACROS        sguyader/FilmSim（CC0，HaldCLUT 转 cube）
 *  - VELVIA/ASTIA/经典负片(NC)/怀旧负片(NN)  abpy/FujifilmCameraProfiles（CC BY-NC-SA 4.0，禁止商用）
 *
 * 卡片缩略图为固定样张（Unsplash 人像）离线预套 LUT 的成品图，
 * 运行时零开销；重新生成用 luts/gen_filter_thumbs.py。
 */
enum class Filter(
    val label: String,
    internal val lutAsset: String?,
    val thumbRes: Int
) {
    NONE("原色", null, com.zzzcam.app.R.drawable.thumb_filter_none),

    /** 经典黑白胶片 */
    ACROS("ACROS", "luts/fuji_ACROS.cube", com.zzzcam.app.R.drawable.thumb_filter_acros),

    /** 浓郁艳丽的风光胶片 */
    VELVIA("VELVIA", "luts/fuji_VELVIA.cube", com.zzzcam.app.R.drawable.thumb_filter_velvia),

    /** 柔和细腻的人像胶片 */
    ASTIA("ASTIA", "luts/fuji_ASTIA.cube", com.zzzcam.app.R.drawable.thumb_filter_astia),

    /** 经典负片 NC */
    CLASSIC_NEG("经典负片 NC", "luts/fuji_CLASSIC_NEG.cube", com.zzzcam.app.R.drawable.thumb_filter_classic_neg),

    /** 怀旧负片 NN */
    NOSTALGIC_NEG("怀旧负片 NN", "luts/fuji_NOSTALGIC_NEG.cube", com.zzzcam.app.R.drawable.thumb_filter_nostalgic_neg);

    /** 应用滤镜，返回新的 Bitmap（不改原图；LUT 首次使用时加载并缓存） */
    fun apply(src: Bitmap, context: Context): Bitmap {
        val asset = lutAsset ?: return src.copy(Bitmap.Config.ARGB_8888, false) ?: src
        return CubeLut.load(context.applicationContext, asset).applyToBitmap(src)
    }
}
