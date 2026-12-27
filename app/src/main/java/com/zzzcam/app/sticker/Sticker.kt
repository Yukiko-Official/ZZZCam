package com.zzzcam.app.sticker

import com.zzzcam.app.R

/**
 * 贴纸素材（糖包正式版，37 张）。label 用作者起的中文名，resId 对应 drawable-nodpi 素材。
 * 素材统一裁边 + 最长边 512px。
 */
enum class Sticker(val label: String, val resId: Int) {
    SAFETY("安全第一", R.drawable.sticker_safety),
    STARE("盯—", R.drawable.sticker_stare),
    SHADES("墨镜", R.drawable.sticker_shades),
    DROWSY("困镜", R.drawable.sticker_drowsy),
    BIGEYES("大眼萌", R.drawable.sticker_bigeyes),
    PIG("霸气猪", R.drawable.sticker_pig),
    HP("体力值", R.drawable.sticker_hp),
    POW("力量", R.drawable.sticker_pow),
    BLAM("砰！", R.drawable.sticker_blam),
    ZENLESS("绝区零", R.drawable.sticker_zenless),
    OHH("OHH", R.drawable.sticker_ohh),
    ZZZ("睡了", R.drawable.sticker_zzz),
    TAPE("封条", R.drawable.sticker_tape),
    PANIC("惊慌", R.drawable.sticker_panic),
    KO("K.O.", R.drawable.sticker_ko),
    MUSTACHE("胡子", R.drawable.sticker_mustache),
    BUNNYBELT("萌兔", R.drawable.sticker_bunnybelt),
    KAOMOJI("气泡", R.drawable.sticker_kaomoji),
    HEARTLOOP("心心", R.drawable.sticker_heartloop),
    STARS("星星", R.drawable.sticker_stars),
    HEARTSRAIN("心链", R.drawable.sticker_heartsrain),
    JI("极", R.drawable.sticker_ji),
    KEJI("克己慎独", R.drawable.sticker_keji),
    HANDZ("手势Z", R.drawable.sticker_handz),
    PEACE("比耶", R.drawable.sticker_peace),
    ROSE("赠人玫瑰", R.drawable.sticker_rose),
    RECOMMEND("倾情推荐", R.drawable.sticker_recommend),
    BANGBOO("小小伊埃斯", R.drawable.sticker_bangboo),
    SWEAT("流汗", R.drawable.sticker_sweat),
    SHHH("嘘", R.drawable.sticker_shhh),
    THINKING("思考中", R.drawable.sticker_thinking),
    WOW("哇哦！", R.drawable.sticker_wow),
    ENNE("嗯呢？", R.drawable.sticker_enne),
    CARAMEL("三倍焦糖…", R.drawable.sticker_caramel),
    INSTANT("秒了！", R.drawable.sticker_instant),
    MEOW("喵呜", R.drawable.sticker_meow),
    ANGRY("勃然小怒", R.drawable.sticker_angry),
}
