package cn.edu.csu.checkin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * 页面最底层：网格渐变（默认）或用户选的**清晰**背景图 + 一层很淡的 scrim。
 * 所有玻璃都把它当作"背后的世界"来折射；它自己不做任何模糊。
 */
class BackdropLayer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    private val mesh = MeshBackgroundDrawable(context)
    private val image = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        visibility = View.GONE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val scrim = View(context).apply {
        setBackgroundColor(context.getColor(R.color.bg_scrim))
        visibility = View.GONE
    }
    private val crop = FloatArray(3)
    private var photo: Bitmap? = null

    /** 系统壁纸模式：本层完全透明，让窗口后面的壁纸露出来。 */
    var wallpaperMode = false
        private set

    init {
        background = mesh
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun showPhoto(bmp: Bitmap?) {
        photo = bmp
        image.setImageBitmap(bmp)
        image.visibility = if (bmp != null && !wallpaperMode) View.VISIBLE else View.GONE
        scrim.visibility = image.visibility
        GlassCardView.refreshAll()
        GlassAppBar.refreshAll()
        GlassBottomBar.refreshAll()
    }

    fun setWallpaper(on: Boolean) {
        wallpaperMode = on
        background = if (on) null else mesh
        image.visibility = if (photo != null && !on) View.VISIBLE else View.GONE
        scrim.visibility = image.visibility
        invalidate()
    }

    fun hasPhoto(): Boolean = image.visibility == View.VISIBLE

    /** T1 兜底：返回模糊小图，并把"小图 → 本视图坐标"的映射写进 out。onDraw 调用，不解码。 */
    fun softBackdrop(out: Matrix): Bitmap? {
        if (wallpaperMode || width <= 0 || height <= 0) return null
        val b = (if (hasPhoto()) Bg.peekBlurred() else null) ?: mesh.softSnapshot(width, height) ?: return null
        GlassMath.centerCrop(b.width, b.height, width, height, crop)
        out.setScale(crop[0], crop[0])
        out.postTranslate(crop[1], crop[2])
        return b
    }

    fun scrimColor(): Int = if (hasPhoto()) context.getColor(R.color.bg_scrim) else 0
}
