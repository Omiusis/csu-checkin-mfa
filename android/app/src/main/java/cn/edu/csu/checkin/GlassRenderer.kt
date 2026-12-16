package cn.edu.csu.checkin

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 一块玻璃的绘制器，GlassCardView / GlassAppBar / GlassBottomBar 共用。
 *
 * 核心思路（和 iOS 的 Liquid Glass 一致）：玻璃不"贴图"，而是**实时看它背后的东西**。
 * 背后的东西 = 背景层 [BackdropLayer]（栏目还要加上滚动内容）。在硬件画布上，我们把它们
 * 录进一个 RenderNode（只是记录显示列表，几乎不花时间），再交给 GPU 做模糊 + 水滴透镜。
 *
 * v1.15.0 起光学是"动"的：光源固定在屏幕右上方外，玻璃位置变 → 光照角度变；
 * 陀螺仪倾斜与滚动惯性来自 [GlassMotion]。T3 还会在视图外画投影和聚光亮斑，
 * 所以宿主不再 clipToOutline（形状由着色器的 alpha 决定），T1/T2 自己按圆角裁切。
 *
 * 约束（Q6 黑屏事故）：onDraw 里不分配位图、不逐像素循环、不 new BitmapShader；
 * GPU 路径出错就降档并记日志，永远有 T1 兜底。
 */
private const val GLINT_TEX = 64
private val glintTex = arrayOfNulls<Bitmap>(2)

/** 径向高光贴图（浅/深各建一次，ARGB_8888 白色 + 透明度；ALPHA_8 在软件画布上反而更慢）。 */
private fun glintTexture(night: Boolean): Bitmap {
    val idx = if (night) 1 else 0
    glintTex[idx]?.let { return it }
    val n = GLINT_TEX
    val peak = if (night) 0x2E else 0x47
    val px = IntArray(n * n)
    for (y in 0 until n) for (x in 0 until n) {
        val dx = (x + 0.5f) / (n / 2f) - 1f
        val dy = (y + 0.5f) / (n / 2f) - 1f
        val r = kotlin.math.sqrt(dx * dx + dy * dy)
        val a = when {
            r >= 1f -> 0f
            r <= 0.45f -> 1f + (0.28f - 1f) * (r / 0.45f)
            else -> 0.28f * (1f - (r - 0.45f) / 0.55f)
        }
        px[y * n + x] = ((a * peak + 0.5f).toInt() shl 24) or 0xFFFFFF
    }
    val b = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    glintTex[idx] = b
    return b
}

class GlassRenderer(private val host: View, private val spec: GlassSpec) {

    private val density = host.resources.displayMetrics.density
    val radiusPx = spec.radiusDp * density

    private val fogPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val clip = Path()
    private val matrix = Matrix()
    private val glintMatrix = Matrix()
    private val hostLoc = IntArray(2)
    private val srcLoc = IntArray(2)
    private val light = FloatArray(2)
    private val params = LensParams()

    private var softShader: BitmapShader? = null
    private var softBitmap: Bitmap? = null
    private var glintKey = -1L

    private var hw: Any? = null
    private var capturing = false

    private var backdropRef: WeakReference<View>? = null
    private var contentRef: WeakReference<View>? = null

    /** 最近一次实际用的档位，诊断页显示。 */
    var lastTier: GlassTier = GlassTier.T1
        private set

    /** 档位变化时回调（在主线程 post 出去，不在 onDraw 里改视图属性）。 */
    var onTierChanged: ((GlassTier) -> Unit)? = null

    private val scrollListener = ViewTreeObserver.OnScrollChangedListener { host.invalidate() }

    init {
        // T1 的饱和度已在缓存位图里烘焙好（Bg.SOFT_SATURATION），这里不挂 ColorFilter。
        host.setWillNotDraw(false)
        if (spec.radiusDp > 0f) {
            host.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
        }
        host.clipToOutline = false
    }

    fun onAttached() {
        runCatching { host.viewTreeObserver.addOnScrollChangedListener(scrollListener) }
        GlassMotion.register(host)
    }

    fun onDetached() {
        runCatching { host.viewTreeObserver.removeOnScrollChangedListener(scrollListener) }
        GlassMotion.unregister(host)
        backdropRef = null
        contentRef = null
    }

    fun onSizeChanged(w: Int, h: Int) {
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        clip.reset()
        if (radiusPx > 0f) clip.addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW) else clip.addRect(rect, Path.Direction.CW)
        glintKey = -1L
        host.invalidateOutline()
    }

    fun draw(canvas: Canvas) {
        val w = host.width
        val h = host.height
        if (w <= 1 || h <= 1 || capturing) return
        if (rect.width() != w.toFloat() || rect.height() != h.toFloat()) onSizeChanged(w, h)
        val night = GlassTone.isNight(host.context)

        // 光源方向：按玻璃在屏幕上的位置 + 陀螺仪
        host.getLocationInWindow(hostLoc)
        val root = host.rootView
        val sw = (root?.width ?: w).coerceAtLeast(1).toFloat()
        val sh = (root?.height ?: h).coerceAtLeast(1).toFloat()
        GlassMath.lightDir(hostLoc[0] + w / 2f, hostLoc[1] + h / 2f, sw, sh, GlassMotion.tiltX, GlassMotion.tiltY, light)
        params.set(spec, density, w, h, GlassMotion.strength, light[0], light[1], 0f, GlassMotion.sloshY)

        val before = lastTier
        val tier = GlassEngine.bestTier()
        var drew = false
        if (tier != GlassTier.T1 && canvas.isHardwareAccelerated && Build.VERSION.SDK_INT >= 31) {
            drew = drawHardware(canvas, w, h, tier, night)
        }
        if (!drew) {
            drawSoft(canvas)
            lastTier = GlassTier.T1
        }
        if (lastTier != GlassTier.T3) overlays(canvas, w, h, night)
        if (lastTier != before) onTierChanged?.let { cb -> val t = lastTier; host.post { cb(t) } }
    }

    // ---------------- T3 / T2 ----------------

    @RequiresApi(31)
    private fun drawHardware(canvas: Canvas, w: Int, h: Int, tier: GlassTier, night: Boolean): Boolean {
        val sources = sources()
        if (sources.isEmpty()) return false
        val g = (hw as? HwGlass) ?: HwGlass().also { hw = it }
        capturing = true
        return try {
            lastTier = g.draw(canvas, w, h, tier, sources, hostLoc, srcLoc, spec, params, density, clip,
                if (night) spec.fogDark else spec.fogLight)
            true
        } catch (t: Throwable) {
            GlassEngine.realtimeFailed(t.javaClass.simpleName + ": " + (t.message ?: ""))
            false
        } finally {
            capturing = false
        }
    }

    private fun sources(): List<View> {
        val root = host.rootView ?: return emptyList()
        val bd = backdropRef?.get() ?: root.findViewById<View>(R.id.bgLayer)?.also { backdropRef = WeakReference(it) }
        val list = ArrayList<View>(2)
        if (bd != null && bd.visibility == View.VISIBLE && !isAncestor(bd)) list.add(bd)
        if (spec.seesContent) {
            val c = contentRef?.get() ?: root.findViewById<View>(R.id.scroll)?.also { contentRef = WeakReference(it) }
            if (c != null && c.visibility == View.VISIBLE && !isAncestor(c)) list.add(c)
        }
        return list
    }

    private fun isAncestor(v: View): Boolean {
        var p = host.parent
        while (p != null) {
            if (p === v) return true
            p = p.parent
        }
        return v === host
    }

    // ---------------- T1 ----------------

    private fun drawSoft(canvas: Canvas) {
        val layer = (backdropRef?.get() ?: host.rootView?.findViewById<View>(R.id.bgLayer)) as? BackdropLayer
        // 不用 clipPath：软件画布上抗锯齿裁剪要额外生成遮罩，直接画带 shader 的圆角矩形
        val rr = spec.radiusDp * density
        val b = layer?.softBackdrop(matrix)
        if (b != null && layer.width > 0) {
            if (b !== softBitmap) {
                softBitmap = b
                softShader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            layer.getLocationInWindow(srcLoc)
            matrix.postTranslate((srcLoc[0] - hostLoc[0]).toFloat(), (srcLoc[1] - hostLoc[1]).toFloat())
            softShader?.setLocalMatrix(matrix)
            imgPaint.shader = softShader
            canvas.drawRoundRect(rect, rr, rr, imgPaint)
            imgPaint.shader = null
            val scrim = layer.scrimColor()
            if (scrim != 0) {
                fogPaint.color = scrim
                canvas.drawRoundRect(rect, rr, rr, fogPaint)
            }
        }
    }

    // ---------------- T1/T2：雾面 + 随光源移动的高光（零分配） ----------------

    private fun overlays(canvas: Canvas, w: Int, h: Int, night: Boolean) {
        val rr = spec.radiusDp * density
        fogPaint.color = if (night) spec.fogDark else spec.fogLight
        canvas.drawRoundRect(rect, rr, rr, fogPaint)
        if (spec.specular <= 0f) return
        glintPaint.alpha = (255f * spec.specular).toInt().coerceIn(0, 255)
        val key = (w.toLong() shl 32) or (h.toLong() shl 1) or (if (night) 1L else 0L)
        val gr = min(w, h) * 0.7f + spec.bezelDp * density
        if (key != glintKey) {
            glintKey = key
            // 软件画布上 RadialGradient 很慢（Robolectric 实测 21ms/整卡），改用 64×64 贴图放大；贴图全进程只建一次。
            glintPaint.shader = BitmapShader(glintTexture(night), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            glintPaint.isFilterBitmap = true
        }
        // 高光中心落在"朝光源那一侧"的边上，光源一动它就沿边滑
        val gx = w / 2f + light[0] * w * 0.5f
        val gy = h / 2f + light[1] * h * 0.5f
        val sc = max(gr, 1f) / (GLINT_TEX / 2f)
        glintMatrix.setScale(sc, sc)
        glintMatrix.postTranslate(gx - max(gr, 1f), gy - max(gr, 1f))
        glintPaint.shader?.setLocalMatrix(glintMatrix)
        // 高光限定在玻璃形状内：圆角矩形 + 贴图 shader；再用矩形裁剪（便宜）只画高光所在的方块
        val g = max(gr, 1f)
        val cs = canvas.save()
        canvas.clipRect(gx - g, gy - g, gx + g, gy + g)
        canvas.drawRoundRect(rect, rr, rr, glintPaint)
        canvas.restoreToCount(cs)
    }

    companion object {
        fun saturation(s: Float): ColorMatrixColorFilter =
            ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(s) })
    }
}

/** 硬件路径：单独成类，Android 12 以下根本不会加载它。 */
@RequiresApi(31)
private class HwGlass {
    private val node = RenderNode("glass")
    private var shader: RuntimeShader? = null
    private var blur: RenderEffect? = null
    private var blurPxCached = -1f
    private var t2Effect: RenderEffect? = null
    private var t2Key = -1f
    private var effectTier = GlassTier.T2

    // 上一次写进着色器的动态量；变化超过阈值才重建效果
    private var kW = -1; private var kH = -1; private var kM = -1
    private var kLx = 9f; private var kLy = 9f; private var kSx = 9f; private var kSy = 9f
    private var kStrength = -1f; private var kFog = 0; private var kTier: GlassTier? = null

    fun draw(
        canvas: Canvas, w: Int, h: Int, want: GlassTier, sources: List<View>,
        hostLoc: IntArray, srcLoc: IntArray, spec: GlassSpec, p: LensParams,
        density: Float, clip: Path, fog: Int,
    ): GlassTier {
        val blurPx = (spec.blurDp * density).coerceAtMost(80f)
        val shadow = if (want == GlassTier.T3) p.shadow else 0f
        val m = max(ceil(blurPx * 2f + p.bezel * 1.5f + 2f).toInt(), ceil(shadow + 2f).toInt())
        val nw = w + 2 * m
        val nh = h + 2 * m
        node.setPosition(0, 0, nw, nh)
        val rc = node.beginRecording(nw, nh)
        try {
            for (s in sources) {
                if (s.width <= 0 || s.height <= 0) continue
                s.getLocationInWindow(srcLoc)
                val save = rc.save()
                rc.translate(
                    (m + srcLoc[0] - hostLoc[0] - s.scrollX).toFloat(),
                    (m + srcLoc[1] - hostLoc[1] - s.scrollY).toFloat(),
                )
                if (s is android.view.ViewGroup && s is androidx.core.view.ScrollingView) {
                    // v1.15.1：滚动容器只录它的子 View，绝不调用 s.draw()。
                    // NestedScrollView.draw() 会画越界拉伸（EdgeEffect stretch），而拉伸作用在
                    // "当前正在录制的 RenderNode" 上——那正是本玻璃的节点，于是滑到顶/底时
                    // 顶栏、底栏整块被拉出屏幕。只录子 View 就没有这段副作用。
                    for (i in 0 until s.childCount) {
                        val c = s.getChildAt(i)
                        if (c.visibility != View.VISIBLE) continue
                        val cs = rc.save()
                        rc.translate(c.left.toFloat(), c.top.toFloat())
                        c.draw(rc)
                        rc.restoreToCount(cs)
                    }
                } else {
                    s.draw(rc)
                }
                rc.restoreToCount(save)
            }
        } finally {
            node.endRecording()
        }

        if (blur == null || blurPx != blurPxCached) {
            blurPxCached = blurPx
            blur = RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
            t2Effect = null
            kTier = null
        }

        var tier = GlassTier.T2
        if (want == GlassTier.T3 && Build.VERSION.SDK_INT >= 33) {
            if (updateLens(w, h, m, p, fog)) tier = GlassTier.T3
        }
        if (tier == GlassTier.T2 && kTier != GlassTier.T2) {
            if (t2Effect == null || t2Key != spec.saturation) {
                t2Key = spec.saturation
                t2Effect = RenderEffect.createChainEffect(
                    RenderEffect.createColorFilterEffect(GlassRenderer.saturation(spec.saturation)),
                    blur!!,
                )
            }
            node.setRenderEffect(t2Effect)
            kTier = GlassTier.T2
        }
        effectTier = tier

        val save = canvas.save()
        if (tier == GlassTier.T3) {
            // 形状与外侧投影由着色器给出 alpha，这里只裁到投影范围
            canvas.clipRect(-shadow, -shadow, w + shadow, h + shadow)
        } else {
            canvas.clipPath(clip)
        }
        canvas.translate(-m.toFloat(), -m.toFloat())
        canvas.drawRenderNode(node)
        canvas.restoreToCount(save)
        return effectTier
    }

    @RequiresApi(33)
    private fun updateLens(w: Int, h: Int, m: Int, p: LensParams, fog: Int): Boolean {
        val changed = kTier != GlassTier.T3 || w != kW || h != kH || m != kM || fog != kFog ||
            abs(p.lightX - kLx) > 0.01f || abs(p.lightY - kLy) > 0.01f ||
            abs(p.sloshX - kSx) > 0.004f || abs(p.sloshY - kSy) > 0.004f ||
            p.thick != kStrength
        if (!changed) return true
        return try {
            val sh = shader ?: RuntimeShader(GlassShader.AGSL).also { shader = it }
            sh.setFloatUniform("uOffset", m.toFloat(), m.toFloat())
            sh.setFloatUniform("uSize", w.toFloat(), h.toFloat())
            sh.setFloatUniform("uRadius", p.radius)
            sh.setFloatUniform("uBezel", p.bezel)
            sh.setFloatUniform("uThick", p.thick)
            sh.setFloatUniform("uIor", p.ior)
            sh.setFloatUniform("uDisp", p.disp)
            sh.setFloatUniform("uMag", p.mag)
            sh.setFloatUniform("uSat", p.sat)
            sh.setFloatUniform("uSpec", p.spec)
            sh.setFloatUniform("uCaustic", p.caustic)
            sh.setFloatUniform("uShadow", p.shadow)
            sh.setFloatUniform("uLight", p.lightX, p.lightY)
            sh.setFloatUniform("uSlosh", p.sloshX, p.sloshY)
            sh.setFloatUniform(
                "uFog",
                (fog shr 16 and 0xFF) / 255f, (fog shr 8 and 0xFF) / 255f, (fog and 0xFF) / 255f, (fog ushr 24) / 255f,
            )
            sh.setFloatUniform("uFogEdge", p.fogEdge)
            val lens = RenderEffect.createRuntimeShaderEffect(sh, "content")
            node.setRenderEffect(RenderEffect.createChainEffect(lens, blur!!))
            kTier = GlassTier.T3; kW = w; kH = h; kM = m; kFog = fog
            kLx = p.lightX; kLy = p.lightY; kSx = p.sloshX; kSy = p.sloshY; kStrength = p.thick
            true
        } catch (t: Throwable) {
            GlassEngine.shaderFailed(t.javaClass.simpleName + ": " + (t.message ?: "").take(80))
            kTier = null
            false
        }
    }
}
