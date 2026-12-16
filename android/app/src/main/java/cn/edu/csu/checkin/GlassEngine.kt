package cn.edu.csu.checkin

import android.content.Context
import android.os.Build
import android.view.WindowManager
import java.util.concurrent.Executors

/**
 * 玻璃的"离屏计算"与"失败即降级"。
 *
 * v1.10.2 的教训：把重活放在 `onDraw` 里同步跑，首帧就把主线程堵死。
 * 现在：解码/模糊进这条单线程队列；GPU 路径失败两次就降一档，并写日志（[失败] 玻璃降级 ...）。
 */
object GlassEngine {

    private val pool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "glass").apply { isDaemon = true }
    }

    /** 实时玻璃连续失败两次后永久关掉，退回 T1。 */
    @Volatile
    var opticsOff: Boolean = false
        private set

    /** T3 着色器失败后只用 T2。 */
    @Volatile
    var shaderOff: Boolean = false
        private set

    @Volatile
    var lastDowngrade: String? = null
        private set

    private var fails = 0

    /** 降级时写一条日志；由 CsuApp/MainActivity 注入，避免这里依赖 Store。 */
    @Volatile
    var logger: ((String) -> Unit)? = null

    fun execute(task: () -> Unit) {
        pool.execute { runCatching(task) }
    }

    /** 当前机器能跑到的最高档。 */
    fun bestTier(): GlassTier = when {
        opticsOff || Build.VERSION.SDK_INT < 31 -> GlassTier.T1
        shaderOff || Build.VERSION.SDK_INT < 33 -> GlassTier.T2
        else -> GlassTier.T3
    }

    @Synchronized
    fun shaderFailed(reason: String) {
        if (shaderOff) return
        shaderOff = true
        report("[失败] 玻璃降级 T3→T2：$reason")
    }

    @Synchronized
    fun realtimeFailed(reason: String) {
        if (opticsOff) return
        fails++
        if (fails >= 2) {
            opticsOff = true
            report("[失败] 玻璃降级 T2→T1：$reason")
        }
    }

    private fun report(msg: String) {
        lastDowngrade = msg
        runCatching { logger?.invoke(msg) }
    }

    /** 跨窗口模糊（ColorOS/原生 Android 12+）：只能运行时探测，厂商可在系统属性里关掉。 */
    fun crossWindowBlur(ctx: Context): String {
        if (Build.VERSION.SDK_INT < 31) return "不支持（Android 12 以下）"
        val wm = ctx.getSystemService(WindowManager::class.java) ?: return "不支持（取不到 WindowManager）"
        return if (runCatching { wm.isCrossWindowBlurEnabled }.getOrDefault(false)) {
            "支持"
        } else {
            "不支持（系统未开启：机型不支持、省电模式或开发者选项关闭）"
        }
    }
}
