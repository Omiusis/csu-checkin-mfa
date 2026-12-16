package cn.edu.csu.checkin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.net.Uri
import java.io.File

/**
 * 背景图（**只给页面背景用，绝不进卡片**）。
 *
 * 历史教训：v1.6–v1.8 让卡片自己在 onDraw 里采样同一张图，于是
 * "卡片继承背景图 / 滚动鬼影 / 边缘画成灰线" 三个问题一起出现。
 * v1.14.0 起：页面背景显示**清晰原图**（BackdropLayer）；玻璃在 GPU 上实时取它背后的那一块再模糊，
 * 模糊小图只给 T1（Android 11 及以下 / 软件画布）兜底使用。
 */
object Bg {
    /** T1 静态磨砂的烘焙饱和度（介于卡片 1.3 与底栏 1.6 之间）。 */
    const val SOFT_SATURATION = 1.4f

    @Volatile
    var version: Long = 0
        private set

    @Volatile
    var lastError: String? = null
        private set

    private var cache: Bitmap? = null

    private var sharpCache: Bitmap? = null

    /** 只取已缓存的模糊图，绝不解码（给 onDraw 用）。 */
    fun peekBlurred(): Bitmap? = cache

    /** 只取已缓存的清晰图。 */
    fun peekSharp(): Bitmap? = sharpCache

    /**
     * 后台线程解码"清晰图（页面背景用）+ 模糊小图（T1 玻璃用）"，完成后回到主线程。
     * 解码一张手机照片要几十毫秒，不能放在主线程。
     */
    fun loadAsync(ctx: Context, targetW: Int, done: (Bitmap?) -> Unit) {
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        GlassEngine.execute {
            val sharp = runCatching { sharp(app, targetW) }.getOrNull()
            runCatching { blurred(app) }
            main.post { done(sharp) }
        }
    }

    /** 页面背景用的清晰图：按屏幕宽度取最接近的 2 的幂采样，不糊也不爆内存。 */
    @Synchronized
    fun sharp(ctx: Context, targetW: Int): Bitmap? {
        sharpCache?.let { return it }
        val path = Store(ctx).bgImage
        if (path.isBlank()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(ctx, path, bounds)
        var sample = 1
        val w = bounds.outWidth
        if (w > 0) while (w / (sample * 2) >= targetW.coerceAtLeast(360)) sample *= 2
        val bmp = open(ctx, path, BitmapFactory.Options().apply { inSampleSize = sample })
        if (bmp == null) lastError = "图片解码失败（格式可能不被支持）"
        sharpCache = bmp
        return bmp
    }

    private fun open(ctx: Context, path: String, opts: BitmapFactory.Options): Bitmap? = runCatching {
        if (path.startsWith("content://")) {
            ctx.contentResolver.openInputStream(Uri.parse(path))?.use { BitmapFactory.decodeStream(it, null, opts) }
        } else {
            BitmapFactory.decodeFile(path, opts)
        }
    }.onFailure { lastError = it.javaClass.simpleName + ": " + (it.message ?: "") }.getOrNull()

    /** 把背景图缩小 + 模糊（1080p 上大约 20px 的磨砂感）。 */
    @Synchronized
    fun blurred(ctx: Context, maxWidth: Int = 480): Bitmap? {
        cache?.let { return it }
        val src = raw(ctx) ?: return null
        val w = maxWidth.coerceAtMost(src.width)
        val h = (w.toLong() * src.height / src.width).toInt().coerceIn(120, 2000)
        val scaled = runCatching { Bitmap.createScaledBitmap(src, w, h, true) }.getOrNull()
            ?: return null
        val out = runCatching { saturate(boxBlur(scaled, 4, 2), SOFT_SATURATION) }.getOrNull()
        cache = out
        return out
    }

    @Synchronized
    fun reload(ctx: Context) {
        cache = null
        sharpCache = null
        lastError = null
        version++
    }

    private fun raw(ctx: Context): Bitmap? {
        val path = Store(ctx).bgImage
        if (path.isBlank()) return null
        return runCatching {
            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
            val bmp = if (path.startsWith("content://")) {
                ctx.contentResolver.openInputStream(Uri.parse(path))?.use { BitmapFactory.decodeStream(it, null, opts) }
            } else {
                BitmapFactory.decodeFile(path, opts)
            }
            if (bmp == null) lastError = "图片解码失败（格式可能不被支持）" else null
            bmp
        }.onFailure { lastError = it.javaClass.simpleName + ": " + (it.message ?: "") }
            .getOrNull()
    }

    fun save(ctx: Context, bmp: Bitmap): Boolean = runCatching {
        val f = File(ctx.filesDir, "bg.jpg")
        java.io.FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 86, out) }
        Store(ctx).bgImage = f.absolutePath
        reload(ctx)
        true
    }.onFailure { lastError = "保存失败：" + (it.message ?: "") }.getOrDefault(false)

    /**
     * 原地提饱和（整数数组运算，只在生成缓存时跑一次，后台线程）。
     * T1 兜底不再用 ColorMatrixColorFilter 逐帧算：部分软件栅格化器上它极慢（实测 Robolectric 2.8s/帧）。
     */
    internal fun saturate(bmp: Bitmap, s: Float): Bitmap {
        if (s == 1f) return bmp
        val w = bmp.width
        val h = bmp.height
        val pix = IntArray(w * h)
        bmp.getPixels(pix, 0, w, 0, 0, w, h)
        for (i in pix.indices) {
            val p = pix[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val nr = (l + (r - l) * s).toInt().coerceIn(0, 255)
            val ng = (l + (g - l) * s).toInt().coerceIn(0, 255)
            val nb = (l + (b - l) * s).toInt().coerceIn(0, 255)
            pix[i] = (p and -0x1000000) or (nr shl 16) or (ng shl 8) or nb
        }
        if (!bmp.isMutable) return Bitmap.createBitmap(pix, w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pix, 0, w, 0, 0, w, h)
        return bmp
    }

    /** 两步模糊（先横后竖），radius 是"半分辨率上的像素"。 */
    internal fun boxBlur(src: Bitmap, radius: Int, passes: Int): Bitmap {
        var cur = src
        repeat(passes) {
            val w = cur.width
            val h = cur.height
            val pix = IntArray(w * h)
            cur.getPixels(pix, 0, w, 0, 0, w, h)
            val tmp = IntArray(w * h)
            for (y in 0 until h) {
                var r = 0
                var g = 0
                var b = 0
                val row = y * w
                for (x in -radius..radius) {
                    val p = pix[row + x.coerceIn(0, w - 1)]
                    r += (p shr 16) and 0xFF
                    g += (p shr 8) and 0xFF
                    b += p and 0xFF
                }
                val n = 2 * radius + 1
                for (x in 0 until w) {
                    tmp[row + x] = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
                    val add = pix[row + (x + radius + 1).coerceIn(0, w - 1)]
                    val sub = pix[row + (x - radius).coerceIn(0, w - 1)]
                    r += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                    g += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                    b += (add and 0xFF) - (sub and 0xFF)
                }
            }
            for (x in 0 until w) {
                var r = 0
                var g = 0
                var b = 0
                for (y in -radius..radius) {
                    val p = tmp[y.coerceIn(0, h - 1) * w + x]
                    r += (p shr 16) and 0xFF
                    g += (p shr 8) and 0xFF
                    b += p and 0xFF
                }
                val n = 2 * radius + 1
                for (y in 0 until h) {
                    pix[y * w + x] = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
                    val add = tmp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                    val sub = tmp[(y - radius).coerceIn(0, h - 1) * w + x]
                    r += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                    g += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                    b += (add and 0xFF) - (sub and 0xFF)
                }
            }
            cur = Bitmap.createBitmap(pix, w, h, Bitmap.Config.ARGB_8888)
        }
        return cur
    }
}
