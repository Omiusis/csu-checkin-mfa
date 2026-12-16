package cn.edu.csu.checkin

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import java.lang.ref.WeakReference

/**
 * 独立染色按钮底：保留调用方的色相和透明度层级，仅叠加一小块随光源移动的柔光。
 *
 * 旧版在 draw() 里 new Path/RectF，并且每帧改写同一支画笔的颜色/线宽，
 * 导致第二帧起亮边状态错乱；现在所有路径/渐变都在 onBoundsChange 里建好，draw() 零分配。
 * 不画描边（用户明确不要灰/白边框），立体感全靠渐变。禁用态整体降到 40% 透明度。
 */
class TintedGlassDrawable(
    private val base: Int,
    private val density: Float = 3f,
    private val radiusDp: Float = 26f,
) : Drawable() {

    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val m = Matrix()
    private val loc = IntArray(2)
    private val light = FloatArray(2)
    private var hostRef: WeakReference<View>? = null

    /** 按钮本身：用来算它在屏幕上的位置（光源方向）。 */
    fun attachHost(v: View) {
        hostRef = WeakReference(v)
        GlassMotion.register(v)
    }
    private val rect = RectF()
    private val shape = Path()
    private var alphaMul = 255
    private var enabled = true

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val e = state.contains(android.R.attr.state_enabled)
        if (e == enabled) return false
        enabled = e
        applyAlpha()
        return true
    }

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        super.onBoundsChange(bounds)
        rect.set(bounds)
        if (rect.isEmpty) return
        val h = bounds.height().toFloat()
        val r = (radiusDp * density).coerceAtMost(h / 2f)
        shape.reset()
        shape.addRoundRect(rect, r, r, Path.Direction.CW)
        val baseA = base ushr 24
        body.shader = LinearGradient(
            0f, rect.top, 0f, rect.bottom,
            intArrayOf(channel(base, 0.055f, baseA), base, channel(base, -0.035f, baseA)),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        val gr = h * 0.75f
        glint.shader = RadialGradient(0f, 0f, gr, intArrayOf(0x24FFFFFF, 0x0AFFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        if (rect.isEmpty) return
        canvas.drawPath(shape, body)
        val v = hostRef?.get()
        if (v != null) {
            v.getLocationInWindow(loc)
            val root = v.rootView
            GlassMath.lightDir(
                loc[0] + rect.centerX(), loc[1] + rect.centerY(),
                (root?.width ?: 1).toFloat(), (root?.height ?: 1).toFloat(),
                GlassMotion.tiltX, GlassMotion.tiltY, light,
            )
        } else {
            light[0] = 0.5f; light[1] = -0.85f
        }
        val hw = rect.width() / 2f
        val hh = rect.height() / 2f
        m.setTranslate(rect.centerX() + light[0] * (hw - hh * 0.6f), rect.centerY() + light[1] * hh * 0.9f)
        glint.shader?.setLocalMatrix(m)
        canvas.drawPath(shape, glint)
    }

    override fun setAlpha(alpha: Int) {
        alphaMul = alpha
        applyAlpha()
    }

    private fun applyAlpha() {
        val a = if (enabled) alphaMul else alphaMul * 2 / 5
        body.alpha = a
        glint.alpha = a
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        body.colorFilter = colorFilter
        glint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private fun channel(c: Int, f: Float, a: Int): Int {
        val d = f * 255f
        val r = ((c shr 16 and 0xFF) + d).toInt().coerceIn(0, 255)
        val g = ((c shr 8 and 0xFF) + d).toInt().coerceIn(0, 255)
        val b = ((c and 0xFF) + d).toInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}
