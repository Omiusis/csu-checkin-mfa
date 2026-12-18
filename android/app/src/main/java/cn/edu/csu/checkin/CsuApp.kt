package cn.edu.csu.checkin

import android.app.Application
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate

/**
 * 应用入口：启动时按用户设置应用明暗模式，并在后台线程预热壁纸毛玻璃底。
 * 系统或用户切换明暗后，通知所有玻璃视图重新采样（描边/高光的深浅色不同）。
 */
class CsuApp : Application() {

    override fun onCreate() {
        super.onCreate()
        installCrashLog()
        PowerTrace.install(this)
        runCatching { AppCompatDelegate.setDefaultNightMode(ThemeMode.toDelegate(Store(this).themeMode)) }
        Thread {
        }.apply { isDaemon = true }.start()
    }

    /** 仅保留最近一次崩溃的类型和栈帧，排除可能携带请求内容的异常消息、线程名。 */
    private fun installCrashLog() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val report = LogPrivacy.crashReport(e)
                java.io.File(noBackupFilesDir, "last-crash.txt").writeText(report)
                // 日志里带上前几行（异常类 + 栈帧，不含异常消息），方便定位按钮崩溃。
                val brief = report.lineSequence().take(8).joinToString(" | ")
                LogStore.append(this, "崩溃：" + brief)
            }
            prev?.uncaughtException(t, e)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 明暗切换（系统或手动）后，玻璃描边与 surface 取色都要重新算一遍。
        runCatching { GlassCardView.refreshAll() }
        runCatching { GlassAppBar.refreshAll() }
    }
}
