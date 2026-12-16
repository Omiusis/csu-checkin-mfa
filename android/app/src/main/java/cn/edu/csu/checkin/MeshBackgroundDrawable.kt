package cn.edu.csu.checkin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * 默认背景：品牌色的"网格渐变"（酒红 / 粉 / 淡紫 / 淡蓝几团柔光）。
 *
 * 纯渐变底上玻璃什么都折射不出来，所以默认背景必须有颜色起伏。
 * 着色器只在尺寸变化时创建，draw() 只是 5 次 drawRect。
 */
class MeshBackgroundDrawable(private val night: Boolean) : Drawable() {

    constructor(ctx: Context) : this(GlassTone.isNight(ctx))
    private val base = Paint()
    private val blobs = Array(4) { Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG) }

    /** (cx, cy, 半径/宽) */
    private val layout = arrayOf(
        floatArrayOf(0.12f, 0.10f, 0.85f),
        floatArrayOf(0.95f, 0.34f, 0.80f),
        floatArrayOf(0.10f, 0.68f, 0.90f),
        floatArrayOf(0.88f, 0.92f, 0.75f),
    )
    private val colors: IntArray = if (night) {
        intArrayOf(0xCC7A1F33.toInt(), 0xB34A2A6E.toInt(), 0xB31F3F6B.toInt(), 0xB36A2346.toInt())
    } else {
        intArrayOf(0xB3D4566C.toInt(), 0xCCF4A6C0.toInt(), 0xBFC4B3F4.toInt(), 0xCCA6CDF6.toInt())
    }

    private var snapshot: Bitmap? = null
    private var snapshotKey = 0L

    init {
        base.color = if (night) 0xFF140C10.toInt() else 0xFFF6EEF3.toInt()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        for (i in blobs.indices) {
            val l = layout[i]
            val c = colors[i]
            blobs[i].shader = RadialGradient(
                bounds.left + l[0] * w, bounds.top + l[1] * h, (l[2] * w).coerceAtLeast(1f),
                intArrayOf(c, c and 0x00FFFFFF or (((c ushr 24) / 3) shl 24), c and 0x00FFFFFF),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawRect(b, base)
        for (p in blobs) if (p.shader != null) canvas.drawRect(b, p)
    }

    /**
     * T1 用：1/8 分辨率画一份再模糊，按尺寸缓存。小图只有几万像素，耗时远低于 2ms 的预算，
     * 且只在尺寸/明暗变化后的第一次调用里发生一次。
     */
    fun softSnapshot(w: Int, h: Int): Bitmap? {
        if (w <= 0 || h <= 0) return null
        val key = (w.toLong() shl 32) or h.toLong()
        snapshot?.let { if (key == snapshotKey) return it }
        val sw = (w / 8).coerceAtLeast(8)
        val sh = (h / 8).coerceAtLeast(8)
        val out = runCatching {
            val bmp = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
            val tmp = MeshBackgroundDrawable(night)
            tmp.setBounds(0, 0, sw, sh)
            tmp.draw(Canvas(bmp))
            Bg.saturate(Bg.boxBlur(bmp, 2, 2), Bg.SOFT_SATURATION)
        }.getOrNull()
        snapshot = out
        snapshotKey = key
        return out
    }

    override fun setAlpha(alpha: Int) {
        base.alpha = alpha
        blobs.forEach { it.alpha = alpha }
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        base.colorFilter = colorFilter
        blobs.forEach { it.colorFilter = colorFilter }
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
