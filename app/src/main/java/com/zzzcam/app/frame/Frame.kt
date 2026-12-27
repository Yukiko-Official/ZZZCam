package com.zzzcam.app.frame

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.zzzcam.app.R

/**
 * 边框引擎：整幅 PNG 素材（中心透明/镂空）叠加到照片上，纯 Canvas 绘制。
 *
 * 素材边框支持任意比例（16:9 横幅 / 近方形 / 竖屏），
 * 出图前会先按边框矩形裁剪照片（见 MainActivity.cropToFrameIfNeeded）。
 *
 * 缩略图为 PC 端预合成的静态图（样张+素材，见 luts/gen_frame_thumbs.py），
 * 运行时零解码开销，打开面板即显。
 *
 * TODO(新增边框)：往枚举里加一项 (label, R.drawable.frame_xxx, R.drawable.thumb_frame_xxx) 即可，顺序 = 菜单顺序。
 */
enum class Frame(val label: String, val artRes: Int?, val thumbRes: Int?) {
    NONE("无", null, null),

    // ========== 素材边框（PNG 整幅叠加） ==========

    STUNNING_FOOD("震撼美味！", R.drawable.frame_stunning_food, R.drawable.thumb_frame_stunning_food),
    STREET_INTERVIEW("街头采访", R.drawable.frame_street_interview, R.drawable.thumb_frame_street_interview),
    LOOK_AT_THIS("快来看这个！", R.drawable.frame_look_at_this, R.drawable.thumb_frame_look_at_this),
    ABSOLUTELY_PERFECT("完美无需多言", R.drawable.frame_absolutely_perfect, R.drawable.thumb_frame_absolutely_perfect),
    FAN_SUPPORT("狂热应援团", R.drawable.frame_fan_support, R.drawable.thumb_frame_fan_support),
    MOVIE("电影", R.drawable.frame_movie, R.drawable.thumb_frame_movie),
    FILM_ROLL("胶卷", R.drawable.frame_film_roll, R.drawable.thumb_frame_film_roll),
    GAME_LIFE("游戏人生", R.drawable.frame_game_life, R.drawable.thumb_frame_game_life),
    HOLLOW("空洞", R.drawable.frame_hollow, R.drawable.thumb_frame_hollow),
    STYLE("风格", R.drawable.frame_style, R.drawable.thumb_frame_style),
    SWEET_MEMORY("甜心回忆", R.drawable.frame_sweet_memory, R.drawable.thumb_frame_sweet_memory),
    MAGAZINE_COVER("杂志封面", R.drawable.frame_magazine_cover, R.drawable.thumb_frame_magazine_cover),
    POLAROID("拍立得", R.drawable.frame_polaroid, R.drawable.thumb_frame_polaroid),
    SUMMER_MEMORY("夏日留念", R.drawable.frame_summer_memory, R.drawable.thumb_frame_summer_memory),
    POSTER("海报", R.drawable.frame_poster, R.drawable.thumb_frame_poster),
    LIGHT_SQUARE("光映一平米", R.drawable.frame_light_square, R.drawable.thumb_frame_light_square),
    CLASSIC("经典常在", R.drawable.frame_classic, R.drawable.thumb_frame_classic),
    CITY_HEADLINE("都市头条", R.drawable.frame_city_headline, R.drawable.thumb_frame_city_headline),
    VINYL("黑胶专辑", R.drawable.frame_vinyl, R.drawable.thumb_frame_vinyl),
    PERSPECTIVE("透视格调", R.drawable.frame_perspective, R.drawable.thumb_frame_perspective),
    GILDED_MEMORY("拓金纪念", R.drawable.frame_gilded_memory, R.drawable.thumb_frame_gilded_memory),
    STARLIGHT("星辉时刻", R.drawable.frame_starlight, R.drawable.thumb_frame_starlight);

    /** 应用边框，返回新的 Bitmap（不改原图）；NONE 原样返回 */
    fun render(src: Bitmap, context: Context): Bitmap {
        val resId = artRes ?: return src
        return overlay(src, context, resId)
    }

    /** 整幅 PNG 素材按目标尺寸拉伸叠加（素材为带透明中心的边框图） */
    private fun overlay(src: Bitmap, context: Context, resId: Int): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true) ?: return src
        val art = BitmapFactory.decodeResource(context.resources, resId)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(art, null, Rect(0, 0, out.width, out.height), paint)
        art.recycle()
        return out
    }
}
