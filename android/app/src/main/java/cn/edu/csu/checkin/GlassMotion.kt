package cn.edu.csu.checkin

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Choreographer
import android.view.View
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.exp

/**
 * 玻璃的"动"（v1.15.0）：全局共享一份，所有玻璃视图读它。
 *
 *  - **滚动惯性**：滚动时水滴里的"水"向反方向晃（[sloshY]），一侧边缘变厚、彩边变宽，
 *    停下后按欠阻尼弹簧回弹一两下再静止；
 *  - **陀螺仪**：手机倾斜时光源偏移（[tiltX]/[tiltY]），高光和焦散沿边缘滑动。
 *    用重力传感器，无需权限；只在界面可见时监听（[start]/[stop]），且可在菜单里关掉。
 *
 * 只在"还在动"时跑 Choreographer 帧回调，静止后自动停，不空转耗电。
 */
object GlassMotion {

    /** 玻璃强度（菜单可调）：乘到折射、色散、焦散、放大上。 */
    @Volatile var strength = 1f

    var tiltX = 0f; private set
    var tiltY = 0f; private set
    var sloshY = 0f; private set
    private var sloshV = 0f

    private var targetTiltX = 0f
    private var targetTiltY = 0f
    private var baseX = Float.NaN
    private var baseY = Float.NaN

    /** 每次状态变化 +1；renderer 用它判断要不要重建效果。 */
    var version = 0L; private set

    private val views: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())
    private var running = false
    private var lastFrameNs = 0L
    private var sensorManager: SensorManager? = null

    // 弹簧：约 2.2Hz、阻尼比 0.32 → 回弹一两下
    private const val OMEGA = (2.0 * Math.PI * 2.2).toFloat()
    private const val ZETA = 0.32f
    private const val SLOSH_MAX = 0.45f

    fun register(v: View) { views.add(v) }
    fun unregister(v: View) { views.remove(v) }

    /** 滚动了 dy 像素（内容向上滚为正）。水因惯性往反方向晃。 */
    fun onScroll(dyPx: Int, density: Float) {
        if (dyPx == 0) return
        applyScroll(dyPx, density)
        schedule()
    }

    /** 只改弹簧速度，不排帧（单测直接调用）。 */
    internal fun applyScroll(dyPx: Int, density: Float) {
        val dp = dyPx / density
        sloshV = (sloshV - dp * 0.018f).coerceIn(-6f, 6f)
    }

    /** 测试用：设陀螺仪目标。 */
    internal fun tiltTargetForTest(x: Float, y: Float) { targetTiltX = x; targetTiltY = y }

    /**
     * 弹簧前进 dt 秒（半隐式欧拉）。返回是否还在动。独立出来便于单测。
     */
    fun step(dt: Float): Boolean {
        val h = dt.coerceIn(0f, 0.05f)
        val acc = -OMEGA * OMEGA * sloshY - 2f * ZETA * OMEGA * sloshV
        sloshV += acc * h
        sloshY = (sloshY + sloshV * h).coerceIn(-SLOSH_MAX, SLOSH_MAX)
        if (abs(sloshY) >= SLOSH_MAX) sloshV *= 0.5f
        val a = 1f - exp(-h * 14f)
        tiltX += (targetTiltX - tiltX) * a
        tiltY += (targetTiltY - tiltY) * a
        val moving = abs(sloshY) > 1e-3f || abs(sloshV) > 1e-3f ||
            abs(targetTiltX - tiltX) > 2e-3f || abs(targetTiltY - tiltY) > 2e-3f
        if (!moving) {
            sloshY = 0f; sloshV = 0f
        }
        version++
        return moving
    }

    /** 测试用：把状态清零。 */
    fun resetForTest() {
        sloshY = 0f; sloshV = 0f; tiltX = 0f; tiltY = 0f; targetTiltX = 0f; targetTiltY = 0f
        baseX = Float.NaN; baseY = Float.NaN
    }

    /** 测试用：直接给一个惯性冲量。 */
    fun kickForTest(v: Float) { sloshV = v }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            val dt = if (lastFrameNs == 0L) 1f / 60f else (now - lastFrameNs) / 1e9f
            lastFrameNs = now
            val moving = step(dt)
            for (v in views.toList()) {
                v.invalidate()
                (v.parent as? View)?.invalidate() // 投影画在视图外，父视图也要重画
            }
            if (moving) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                running = false
                lastFrameNs = 0L
            }
        }
    }

    private fun schedule() {
        if (running) return
        running = runCatching {
            Choreographer.getInstance().postFrameCallback(frame)
            true
        }.getOrDefault(false)
    }

    // ---------------- 陀螺仪（重力方向） ----------------

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val gx = e.values[0] / SensorManager.GRAVITY_EARTH
            val gy = e.values[1] / SensorManager.GRAVITY_EARTH
            if (baseX.isNaN()) { baseX = gx; baseY = gy }
            // 基准慢慢跟上当前姿势：倾斜的那一下有反应，拿稳后又回到中间（和 iOS 视差一样）
            baseX += (gx - baseX) * 0.02f
            baseY += (gy - baseY) * 0.02f
            targetTiltX = ((baseX - gx) * 2.5f).coerceIn(-1f, 1f)
            targetTiltY = ((gy - baseY) * 2.5f).coerceIn(-1f, 1f)
            if (abs(targetTiltX - tiltX) > 2e-3f || abs(targetTiltY - tiltY) > 2e-3f) schedule()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /** 界面可见时调用。enabled=false 时只确保传感器已停。返回是否真的开始监听。 */
    fun start(ctx: Context, enabled: Boolean): Boolean {
        stop()
        if (!enabled) return false
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return false
        val s = sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return false
        val ok = runCatching { sm.registerListener(sensorListener, s, SensorManager.SENSOR_DELAY_UI) }.getOrDefault(false)
        if (ok) sensorManager = sm
        return ok
    }

    fun stop() {
        sensorManager?.let { runCatching { it.unregisterListener(sensorListener) } }
        sensorManager = null
        baseX = Float.NaN; baseY = Float.NaN
        targetTiltX = 0f; targetTiltY = 0f
        schedule() // 让光源平滑回正
    }
}
