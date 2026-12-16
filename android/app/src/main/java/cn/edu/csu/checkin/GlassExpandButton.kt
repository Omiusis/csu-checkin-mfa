package cn.edu.csu.checkin

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.interpolator.view.animation.FastOutSlowInInterpolator

/**
 * 首页“账号与位置设置”的玻璃折叠按钮：复用卡片的染色玻璃材质，
 * 不再使用 MaterialButton 的 Tonal 填充，避免与卡片和底栏的材质割裂。
 */
class GlassExpandButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    private val label: TextView
    private val chevron: ImageView
    private var expanded = false
    private val density = resources.displayMetrics.density

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        minimumHeight = dp(56)
        setPadding(dp(20), 0, dp(14), 0)

        label = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setSingleLine(true)
        }
        addView(label, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        chevron = ImageView(context).apply {
            setImageResource(R.drawable.ic_expand_more)
            scaleType = ImageView.ScaleType.CENTER
        }
        addView(chevron, LayoutParams(dp(24), dp(24)))
        applyTheme()
        applyState(false, animate = false)
    }

    fun isExpanded(): Boolean = expanded

    fun setExpanded(expanded: Boolean, animate: Boolean) {
        if (this.expanded == expanded && label.text.isNotEmpty()) return
        applyState(expanded, animate)
    }

    private fun applyState(value: Boolean, animate: Boolean) {
        expanded = value
        label.text = context.getString(if (value) R.string.action_hide_details else R.string.action_show_details)
        contentDescription = context.getString(if (value) R.string.cd_hide_details else R.string.cd_show_details)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            stateDescription = context.getString(if (value) R.string.state_expanded else R.string.state_collapsed)
        }
        chevron.animate().cancel()
        if (animate) {
            chevron.animate()
                .rotation(if (value) 180f else 0f)
                .setDuration(220L)
                .setInterpolator(FastOutSlowInInterpolator())
                .start()
        } else {
            chevron.rotation = if (value) 180f else 0f
        }
    }

    private fun applyTheme() {
        val night = GlassTone.isNight(context)
        val primary = resolveColor(android.R.attr.colorPrimary, 0xFF8C1B23.toInt())
        val alpha = if (night) 0x33 else 0x1F
        val base = Color.argb(alpha, Color.red(primary), Color.green(primary), Color.blue(primary))
        val textColor = resolveColor(com.google.android.material.R.attr.colorOnSurface, if (night) Color.WHITE else Color.BLACK)
        label.setTextColor(textColor)
        chevron.imageTintList = ColorStateList.valueOf(textColor)
        val glass = TintedGlassDrawable(base, density, 26f)
        glass.attachHost(this)
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), glass, null)
    }

    private fun resolveColor(attr: Int, fallback: Int): Int {
        val value = TypedValue()
        return if (context.theme.resolveAttribute(attr, value, true)) {
            if (value.type >= TypedValue.TYPE_FIRST_COLOR_INT && value.type <= TypedValue.TYPE_LAST_COLOR_INT) value.data
            else fallback
        } else fallback
    }

    private fun dp(v: Int): Int = (v * density + 0.5f).toInt()
}
