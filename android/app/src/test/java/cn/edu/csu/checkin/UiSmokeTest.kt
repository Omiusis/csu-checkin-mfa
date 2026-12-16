package cn.edu.csu.checkin

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 首帧冒烟 + 视觉快照（v1.14.0）。
 *
 *  - `*.png`        软件画布（T1 兜底路径），等同 Android 11 及以下真机；
 *  - `*-hw.png`     Robolectric 硬件渲染（PixelCopy，真 RenderNode + GPU 模糊），走 T2；
 *                   Robolectric 不实现 RuntimeShaderEffect，所以 T3 会按设计自动降到 T2——这本身就是降级测试；
 *  - `lens-cpu-reference.png` 用 GlassMath（= AGSL 的 JVM 镜像）逐像素算的 T3 透镜参考图（仅测试用）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiSmokeTest {

    private val dir = File("build/reports/ui-sim").apply { mkdirs() }

    @Before
    fun hw() {
        if (System.getenv("CI") != null) return
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
    }

    @After
    fun clear() {
        System.clearProperty("robolectric.pixelCopyRenderMode")
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun lightRendersAndSavesPng() = renderAndSave("light", seed = false)

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun lightWithPhoto() = renderAndSave("light-photo", seed = true)

    @Test
    @Config(qualifiers = "w411dp-h891dp-night-xxhdpi")
    fun darkRendersAndSavesPng() = renderAndSave("dark", seed = false)

    @Test
    @Config(qualifiers = "w411dp-h891dp-night-xxhdpi")
    fun darkWithPhoto() = renderAndSave("dark-photo", seed = true)

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun compactScreen() = renderAndSave("compact", seed = false, w = 720, h = 1280)

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun lensCpuReference() {
        val density = 3f
        val spec = GlassSpec.CARD
        val sc = GlassShaderCpuReference.scene(seedBitmap(), 1080, 2400, (spec.blurDp * density).toInt())
        // 单帧大图（卡片 + 底栏规格各一）
        val card = GlassShaderCpuReference.frame(sc, 540f, 900f, 990, 420, 60, density, spec, 1f, 0f)
        save(card, "lens-cpu-reference.png")
        val bar = GlassShaderCpuReference.frame(sc, 540f, 2150f, 1008, 200, 60, density, GlassSpec.BOTTOM_BAR, 1f, 0f)
        save(bar, "lens-cpu-reference-bar.png")

        // 滚动 0→600px（每帧 40px）后松手回弹：卡片随内容上移、背景不动
        GlassMotion.resetForTest()
        val frames = ArrayList<Bitmap>()
        var cy = 1500f
        var maxSlosh = 0f
        for (i in 0 until 30) {
            if (i < 15) { GlassMotion.applyScroll(40, density); cy -= 40f }
            GlassMotion.step(1f / 30f)
            maxSlosh = maxOf(maxSlosh, abs(GlassMotion.sloshY))
            val f = GlassShaderCpuReference.frame(sc, 540f, cy, 990, 420, 60, density, spec, 1f, GlassMotion.sloshY)
            frames.add(Bitmap.createScaledBitmap(f, f.width / 2, f.height / 2, true))
        }
        GlassMotion.resetForTest()
        GlassShaderCpuReference.writeFrames(frames, File(dir, "droplet-frames"))
        // 拼长图：滚动中 4 帧 + 回弹 2 帧
        val pick = intArrayOf(0, 5, 10, 14, 18, 29)
        val fw = frames[0].width
        val fh = frames[0].height
        val montage = Bitmap.createBitmap(fw, fh * pick.size + 6 * (pick.size - 1), Bitmap.Config.ARGB_8888)
        val mc = Canvas(montage)
        mc.drawColor(Color.WHITE)
        pick.forEachIndexed { k, idx -> mc.drawBitmap(frames[idx], 0f, (k * (fh + 6)).toFloat(), null) }
        save(montage, "droplet-scroll-montage.png")

        assertTrue("滑动应产生惯性形变：$maxSlosh", maxSlosh > 0.02f)
        // 滚动前后两帧应明显不同（光照角度 + 背景位置）
        var diff = 0
        val a = frames[0]; val z = frames[14]
        for (y in 0 until fh step 8) for (x in 0 until fw step 8) if (a.getPixel(x, y) != z.getPixel(x, y)) diff++
        assertTrue("帧间应有变化：$diff", diff > 100)
        // 卡片中心不透明、颜色有效
        assertEquals(255, Color.alpha(card.getPixel(card.width / 2, card.height / 2)))
    }

    private fun renderAndSave(name: String, seed: Boolean, w: Int = 1080, h: Int = 2280) {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        if (seed) seedBackgroundImage() else {
            Store(app).bgImage = ""
            Bg.reload(app)
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val root = activity.findViewById<View>(android.R.id.content)
        assertNotNull(root)
        val layer = activity.findViewById<BackdropLayer>(R.id.bgLayer)
        // 背景图在后台线程解码：等它回到主线程
        if (seed) {
            val timeout = if (System.getenv("CI") != null) 15000L else 5000L
            val deadline = System.currentTimeMillis() + timeout
            while (!layer.hasPhoto() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
                ShadowLooper.idleMainLooper()
            }
            assertTrue("背景图没有加载出来", layer.hasPhoto())
        }

        layoutAt(root, w, h)
        ShadowLooper.idleMainLooper()
        layoutAt(root, w, h)
        assertTrue("root 没有布局出来", root.width > 0 && root.height > 0)

        // 1) 软件画布：T1 兜底
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        assertTrue("画面几乎是纯色（可能 onDraw 没生效）", !isFlat(bmp))
        save(bmp, "$name.png")

        // 单张卡片软件绘制耗时（第二次，缓存已热）< 16ms
        val card = firstCard(root)
        if (card != null) {
            val cb = Bitmap.createBitmap(card.width.coerceAtLeast(1), card.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            // 只计玻璃本身（子控件文字/芯片在 Robolectric 的软件栅格化里本来就慢，与玻璃无关）
            val vis = (0 until card.childCount).map { card.getChildAt(it).visibility }
            for (i in 0 until card.childCount) card.getChildAt(i).visibility = View.INVISIBLE
            val cv = Canvas(cb)
            card.draw(cv)
            // JIT/类加载预热：Robolectric 软件路径第一次绘制可能远慢于稳态，不计入耗时。
            repeat(3) { card.draw(cv) }
            var ms = Double.MAX_VALUE
            repeat(6) {
                val t0 = System.nanoTime()
                card.draw(cv)
                ms = minOf(ms, (System.nanoTime() - t0) / 1e6)
            }
            vis.forEachIndexed { i, v -> card.getChildAt(i).visibility = v }
            println("GLASS soft card draw ${"%.2f".format(ms)}ms")
            // CI 共享 CPU 的性能抖动不应让功能性测试失败；本地仍保留 16ms 门槛。
            if (System.getenv("CI") == null) {
                assertTrue("玻璃绘制 ${ms}ms 超过一帧", ms < 16.0)
            }
        }

        // 2) 硬件渲染（真窗口尺寸）
        val decor = activity.window.decorView
        layoutAt(root, decor.width, decor.height)
        ShadowLooper.idleMainLooper()
        assertEquals(decor.width, root.width)
        assertEquals(decor.height, root.height)
        val details = activity.findViewById<View>(R.id.details)
        val toggle = activity.findViewById<cn.edu.csu.checkin.GlassExpandButton>(R.id.showDetails)
        assertEquals(View.GONE, details.visibility)
        assertFalse(toggle.isExpanded())
        toggle.performClick()
        assertEquals(View.VISIBLE, details.visibility)
        assertTrue(toggle.isExpanded())
        assertTrue(toggle.contentDescription?.toString()?.contains("收起") == true)
        toggle.performClick()
        assertEquals(View.GONE, details.visibility)
        assertFalse(toggle.isExpanded())
        assertTrue(activity.assets.open("notices.txt").bufferedReader().use { it.readText() }.contains("Apache License"))
        // GitHub 的 Linux runner 没有 GPU，PixelCopy 的硬件回调在部分 Robolectric 版本上
        // 会在 idleMainLooper 时异步抛错；CI 只跑软件画布冒烟，硬件快照留到本地。
        val hw = if (System.getenv("CI") == null) pixelCopy(activity) else null
        if (hw != null) {
            save(hw, "$name-hw.png")
            if (System.getenv("CI") == null) {
                assertTrue("硬件渲染是纯色", !isFlat(hw))
            }
            // 只看玻璃本身：把第一张卡片的子控件藏起来再拍一张，沿中线检查有无硬边
            firstCard(activity.findViewById(android.R.id.content))?.let { card ->
                val vis = (0 until card.childCount).map { card.getChildAt(it).visibility }
                for (i in 0 until card.childCount) card.getChildAt(i).visibility = View.INVISIBLE
                pixelCopy(activity)?.let { bare ->
                    save(bare, "$name-hw-glass-only.png")
                    if (System.getenv("CI") == null) assertNoHardSeam(bare, activity)
                }
                vis.forEachIndexed { i, v -> card.getChildAt(i).visibility = v }
            }
            // 滚动后再拍一张：卡片里的画面必须跟着"背后的背景"变，而不是跟着卡片走
            val scroll = activity.findViewById<View>(R.id.scroll)
            scroll.scrollTo(0, 520)
            ShadowLooper.idleMainLooper()
            pixelCopy(activity)?.let { save(it, "$name-hw-scrolled.png") }
            scroll.scrollTo(0, 0)
        }
    }

    private fun layoutAt(root: View, w: Int, h: Int) {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, w, h)
    }

    private fun pixelCopy(activity: MainActivity): Bitmap? {
        if (System.getenv("CI") != null) return null
        val decor = activity.window.decorView
        ShadowLooper.idleMainLooper()
        if (decor.width <= 0 || decor.height <= 0) return null
        val bmp = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        var res = -1
        runCatching {
            PixelCopy.request(activity.window, bmp, { res = it }, Handler(Looper.getMainLooper()))
        }
        ShadowLooper.idleMainLooper()
        return if (res == PixelCopy.SUCCESS) bmp else null
    }

    /** 卡片内部不允许出现"光学不一致的矩形"：沿卡片中线逐像素看，相邻 2px 亮度跳变要小。 */
    private fun assertNoHardSeam(bmp: Bitmap, activity: MainActivity) {
        val card = firstCard(activity.findViewById(android.R.id.content)) ?: return
        val loc = IntArray(2)
        card.getLocationInWindow(loc)
        val y = (loc[1] + card.height / 2).coerceIn(0, bmp.height - 1)
        val x0 = (loc[0] + card.width / 6).coerceIn(0, bmp.width - 1)
        val x1 = (loc[0] + card.width * 5 / 6).coerceIn(0, bmp.width - 1)
        var maxJump = 0.0
        // 子控件已隐藏：卡片内部只剩模糊后的背景 + 雾面，任何 2px 内的大跳变都是"矩形接缝"
        for (fy in listOf(0.35, 0.5, 0.65)) {
            val yy = (loc[1] + (card.height * fy).toInt()).coerceIn(0, bmp.height - 1)
            var x = x0
            while (x + 2 < x1) {
                maxJump = maxOf(maxJump, abs(lum(bmp.getPixel(x, yy)) - lum(bmp.getPixel(x + 2, yy))))
                x += 2
            }
        }
        val xm = (loc[0] + card.width / 2).coerceIn(0, bmp.width - 1)
        var yv = (loc[1] + card.height / 6).coerceIn(0, bmp.height - 1)
        val yEnd = (loc[1] + card.height * 5 / 6).coerceIn(0, bmp.height - 1)
        while (yv + 2 < yEnd) {
            maxJump = maxOf(maxJump, abs(lum(bmp.getPixel(xm, yv)) - lum(bmp.getPixel(xm, yv + 2))))
            yv += 2
        }
        println("GLASS seam maxJump=${"%.1f".format(maxJump)} y=$y")
        assertTrue("卡片内出现硬边/矩形接缝：跳变 $maxJump", maxJump < 24.0)
    }

    private fun isText(p: Int): Boolean {
        val l = lum(p)
        return l < 70 || l > 250
    }

    private fun lum(p: Int): Double = 0.2126 * Color.red(p) + 0.7152 * Color.green(p) + 0.0722 * Color.blue(p)

    private fun firstCard(v: View): GlassCardView? {
        if (v is GlassCardView) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) firstCard(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun save(b: Bitmap, file: String) {
        File(dir, file).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun seedBitmap(): Bitmap {
        val w = 720
        val h = 1600
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        for (y in 0 until h step 4) {
            val f = y.toFloat() / h
            paint.color = Color.rgb(
                (246 + 8 * f).toInt().coerceIn(0, 255),
                (222 + 18 * f).toInt().coerceIn(0, 255),
                (236 + 10 * (1 - f)).toInt().coerceIn(0, 255),
            )
            c.drawRect(0f, y.toFloat(), w.toFloat(), (y + 4).toFloat(), paint)
        }
        paint.color = Color.rgb(255, 176, 160); c.drawCircle(w * 0.2f, h * 0.18f, 150f, paint)
        paint.color = Color.rgb(150, 190, 255); c.drawCircle(w * 0.85f, h * 0.42f, 190f, paint)
        paint.color = Color.rgb(180, 240, 190); c.drawRect(w * 0.1f, h * 0.66f, w * 0.55f, h * 0.82f, paint)
        paint.color = Color.rgb(250, 220, 130)
        c.drawRect(w * 0.6f, h * 0.84f, w * 0.95f, h * 0.98f, paint)
        // 细条纹：在玻璃里最容易看出折射弯曲
        paint.color = Color.rgb(140, 27, 35)
        for (i in 0 until 12) c.drawRect(w * 0.05f + i * 56f, h * 0.30f, w * 0.05f + i * 56f + 14f, h * 0.36f, paint)
        return bmp
    }

    /** 造一张"桌面截图"写进 filesDir/bg.jpg，让玻璃有东西可折射。 */
    private fun seedBackgroundImage() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val f = File(app.filesDir, "bg.jpg").apply { parentFile?.mkdirs() }
        f.outputStream().use { seedBitmap().compress(Bitmap.CompressFormat.JPEG, 92, it) }
        Store(app).bgImage = f.absolutePath
        Bg.reload(app)
    }

    private fun isFlat(b: Bitmap): Boolean {
        val stepX = (b.width / 24).coerceAtLeast(1)
        val stepY = (b.height / 40).coerceAtLeast(1)
        var first = 0
        var diff = 0
        var y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                val p = b.getPixel(x, y)
                if (first == 0) first = p else if (p != first) diff++
                x += stepX
            }
            y += stepY
        }
        return diff < 5
    }
}

/**
 * T3 水滴透镜的 CPU 参考实现（只在测试里用，逐像素）：与 AGSL（GlassShader.AGSL）同一套公式——
 * 轻模糊 → 三色折射取样 → 饱和 → 中心雾 → 焦散 → 菲涅尔 + 高光 → 外侧投影与聚光亮斑。
 * 背景固定、玻璃随滚动移动，所以每帧光照角度不同（光源在屏幕右上方外侧）。
 */
object GlassShaderCpuReference {

    class Scene(val bg: IntArray, val bw: Int, val bh: Int)

    /** 把背景铺满 screenW×screenH 并轻模糊（与真机 T3 的 blurDp 同量级）。 */
    fun scene(src: Bitmap, screenW: Int, screenH: Int, blurPx: Int): Scene {
        val scaled = Bitmap.createScaledBitmap(src, screenW, screenH, true)
        val c = Canvas(scaled)
        val grid = android.graphics.Paint().apply { color = Color.argb(70, 40, 20, 30); strokeWidth = 3f }
        var x = 0f
        while (x < screenW) { c.drawLine(x, 0f, x, screenH.toFloat(), grid); x += 90f }
        var y = 0f
        while (y < screenH) { c.drawLine(0f, y, screenW.toFloat(), y, grid); y += 90f }
        val blurred = if (blurPx > 0) Bg.boxBlur(scaled, (blurPx / 3).coerceAtLeast(1), 2) else scaled
        val px = IntArray(screenW * screenH)
        blurred.getPixels(px, 0, screenW, 0, 0, screenW, screenH)
        return Scene(px, screenW, screenH)
    }

    /**
     * 画一帧：玻璃中心在屏幕 (cx, cy)，大小 w×h；输出以玻璃为中心、四周留 pad 的区域。
     */
    fun frame(
        sc: Scene, cx: Float, cy: Float, w: Int, h: Int, pad: Int, density: Float, spec: GlassSpec,
        strength: Float, sloshY: Float,
    ): Bitmap {
        val ow = w + 2 * pad
        val oh = h + 2 * pad
        val out = IntArray(ow * oh)
        val light = FloatArray(2)
        GlassMath.lightDir(cx, cy, sc.bw.toFloat(), sc.bh.toFloat(), 0f, 0f, light)
        val P = LensParams().apply { set(spec, density, w, h, strength, light[0], light[1], 0f, sloshY) }
        val o = FloatArray(GlassMath.OUT_SIZE)
        val sh = FloatArray(2)
        val fa = Color.alpha(spec.fogLight) / 255f
        val fr = Color.red(spec.fogLight) / 255f
        val fg = Color.green(spec.fogLight) / 255f
        val fb = Color.blue(spec.fogLight) / 255f
        val n = FloatArray(2)
        fun bgAt(sx: Float, sy: Float): Int {
            val ix = sx.toInt().coerceIn(0, sc.bw - 1)
            val iy = sy.toInt().coerceIn(0, sc.bh - 1)
            return sc.bg[iy * sc.bw + ix]
        }
        for (yy in 0 until oh) for (xx in 0 until ow) {
            val sx = cx - ow / 2f + xx + 0.5f
            val sy = cy - oh / 2f + yy + 0.5f
            val px = sx - cx
            val py = sy - cy
            val under = bgAt(sx, sy)
            var ur = Color.red(under) / 255f; var ug = Color.green(under) / 255f; var ub = Color.blue(under) / 255f
            // 外侧投影 + 亮斑
            GlassMath.shadow(px, py, P, sh)
            val spot = sh[0]; val oa = sh[1]
            val outR = spot * 0.98f; val outG = spot * 0.96f; val outB = spot * 0.90f
            ur = outR + ur * (1f - oa); ug = outG + ug * (1f - oa); ub = outB + ub * (1f - oa)
            GlassMath.lens(px, py, P, o)
            val a = o[GlassMath.ALPHA]
            if (a <= 0f) {
                out[yy * ow + xx] = Color.rgb(c255(ur), c255(ug), c255(ub)); continue
            }
            var r = Color.red(bgAt(sx + o[GlassMath.O_RX], sy + o[GlassMath.O_RY])) / 255f
            var g = Color.green(bgAt(sx + o[GlassMath.O_GX], sy + o[GlassMath.O_GY])) / 255f
            var b = Color.blue(bgAt(sx + o[GlassMath.O_BX], sy + o[GlassMath.O_BY])) / 255f
            val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
            r = l + (r - l) * spec.saturation; g = l + (g - l) * spec.saturation; b = l + (b - l) * spec.saturation
            val t = o[GlassMath.T]
            val fogA = fa * (spec.fogEdge + (1f - spec.fogEdge) * GlassMath.smoothstep(0f, 1f, t))
            r += (fr - r) * fogA; g += (fg - g) * fogA; b += (fb - b) * fogA
            val ca = o[GlassMath.CAUSTIC]
            r = r * (1f + 0.30f * ca) + 0.06f * ca; g = g * (1f + 0.30f * ca) + 0.05f * ca; b = b * (1f + 0.30f * ca) + 0.03f * ca
            val fres = o[GlassMath.FRESNEL]
            r += (minOf(r + 0.35f, 1f) - r) * fres; g += (minOf(g + 0.35f, 1f) - g) * fres; b += (minOf(b + 0.35f, 1f) - b) * fres
            val sp = minOf(o[GlassMath.SPEC], 1f)
            r = (r + (1f - r) * sp).coerceIn(0f, 1f); g = (g + (1f - g) * sp).coerceIn(0f, 1f); b = (b + (1f - b) * sp).coerceIn(0f, 1f)
            r = r * a + ur * (1f - a); g = g * a + ug * (1f - a); b = b * a + ub * (1f - a)
            out[yy * ow + xx] = Color.rgb(c255(r), c255(g), c255(b))
        }
        GlassMath.normal(0f, 0f, 1f, 1f, 0f, n)
        val bmp = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        bmp.setPixels(out, 0, ow, 0, 0, ow, oh)
        return bmp
    }

    private fun c255(v: Float) = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()

    /** 旧接口：单帧参考图。 */
    fun render(src: Bitmap, x0: Int, y0: Int, w: Int, h: Int, density: Float, spec: GlassSpec): Bitmap {
        val sc = scene(src, 1080, 2400, (spec.blurDp * density).toInt())
        return frame(sc, x0 + w / 2f + 240f, y0 + h / 2f + 600f, w, h, 0, density, spec, 1f, 0f)
    }

    /** 写逐帧 PNG（编译期拿不到 javax.imageio，动图由 tmp/make_gif.py 拼）。 */
    fun writeFrames(frames: List<Bitmap>, dir: File) {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        frames.forEachIndexed { i, f ->
            File(dir, "frame-%02d.png".format(i)).outputStream().use { f.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
