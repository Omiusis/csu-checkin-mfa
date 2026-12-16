package cn.edu.csu.checkin

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.util.AttributeSet
import com.google.android.material.appbar.AppBarLayout

/**
 * 顶栏（含状态栏那一条）：同一块玻璃从屏幕顶端一直到工具条底部，
 * 实时透出背景和从它下面滚过的卡片，所以状态栏与顶栏永远是同一种颜色。
 */
class GlassAppBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.appBarLayoutStyle,
) : AppBarLayout(context, attrs, defStyleAttr) {

    private val glass = GlassRenderer(this, GlassSpec.TOP_BAR)
    private val fade = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }

    init {
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        stateListAnimator = null
        elevation = 0f
        registry[this] = true
    }

    fun refreshGlass() = invalidate()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        registry[this] = true
        glass.onAttached()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        glass.onSizeChanged(w, h)
        val end = h.toFloat()
        val start = end - minOf(end * 0.35f, 22f * resources.displayMetrics.density)
        fade.shader = if (h > 0) LinearGradient(0f, start, 0f, end,
            Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP) else null
    }

    override fun onDraw(canvas: Canvas) {
        // 只淡出玻璃底层，标题、图标与下方滚动内容不参与遮罩。
        val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        glass.draw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fade)
        canvas.restoreToCount(layer)
        super.onDraw(canvas)
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        registry.remove(this)
        glass.onDetached()
        super.onDetachedFromWindow()
    }

    companion object {
        private val registry = java.util.WeakHashMap<GlassAppBar, Boolean>()

        fun refreshAll() {
            registry.keys.toList().forEach { runCatching { it.refreshGlass() } }
        }
    }
}
