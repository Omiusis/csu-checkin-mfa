package cn.edu.csu.checkin

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.util.AttributeSet
import android.widget.FrameLayout
import com.google.android.material.appbar.MaterialToolbar
import java.util.Collections
import java.util.WeakHashMap

/**
 * 顶栏工具条：只是一层内容容器，玻璃材质由外层 GlassAppBar 统一绘制，
 * 这样从状态栏到工具条底部是同一块玻璃。
 */
class GlassToolbar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.toolbarStyle,
) : MaterialToolbar(context, attrs, defStyleAttr) {

    init {
        setBackgroundColor(Color.TRANSPARENT)
        elevation = 0f
    }

    fun rebuild() = Unit

    fun refreshGlass() = Unit
}

/**
 * 底栏：悬浮胶囊玻璃（最厚的一块）。实时透出背景 + 从下面滚过的卡片，
 * 一圈柔和的系统阴影把它"托"起来，不画任何描边。
 */
class GlassBottomBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private val glass = GlassRenderer(this, GlassSpec.BOTTOM_BAR)

    init {
        val d = resources.displayMetrics.density
        elevation = 6f * d
        if (Build.VERSION.SDK_INT >= 28) {
            outlineSpotShadowColor = 0x40000000
            outlineAmbientShadowColor = 0x26000000
        }
        registry.add(this)
        // T3 由着色器画投影（含聚光亮斑），系统阴影关掉避免两层
        glass.onTierChanged = { t -> elevation = if (t == GlassTier.T3) 0f else 6f * d }
    }

    fun rebuild() = invalidate()

    fun refreshGlass() = invalidate()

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
        private val registry: MutableSet<GlassBottomBar> =
            Collections.newSetFromMap(WeakHashMap<GlassBottomBar, Boolean>())

        fun refreshAll() {
            for (v in registry.toList()) runCatching { v.invalidate() }
        }
    }
}

object GlassTone {
    fun isNight(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
}
