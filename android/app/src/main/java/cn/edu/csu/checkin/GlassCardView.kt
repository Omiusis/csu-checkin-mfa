package cn.edu.csu.checkin

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.widget.FrameLayout
import java.util.Collections
import java.util.WeakHashMap

/**
 * 卡片玻璃（v1.14.0）：交给 [GlassRenderer]——实时取卡片**背后**的背景层，GPU 模糊 + 透镜。
 *
 * v1.13.0 的问题根因：BitmapShader 的缩放写成了 `位图宽 / 取样宽`（应是 `视图宽 / 取样宽`），
 * 卡片里贴的是被放大了好几倍的错位背景；而且页面背景本身已经是模糊图，玻璃再模糊也看不出"玻璃"。
 */
class GlassCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private val glass = GlassRenderer(this, GlassSpec.CARD)

    val tier: GlassTier get() = glass.lastTier

    init {
        registry.add(this)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        registry.add(this)
        glass.onAttached()
    }

    override fun onDetachedFromWindow() {
        registry.remove(this)
        glass.onDetached()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        glass.onSizeChanged(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        glass.draw(canvas)
        super.onDraw(canvas)
    }

    companion object {
        private val registry: MutableSet<GlassCardView> =
            Collections.newSetFromMap(WeakHashMap<GlassCardView, Boolean>())

        @JvmStatic
        fun refreshAll() {
            for (v in registry.toList()) runCatching { v.invalidate() }
        }

        fun currentTier(): GlassTier? = registry.firstOrNull()?.tier
    }
}
