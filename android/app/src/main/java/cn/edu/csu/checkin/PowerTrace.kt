package cn.edu.csu.checkin

import android.content.*
import android.os.PowerManager
import androidx.core.content.ContextCompat

internal object PowerTrace : BroadcastReceiver() {
    fun install(app: Context) {
        runCatching {
            val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED).apply {
                addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            }
            ContextCompat.registerReceiver(app, this, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.onFailure { LogStore.append(app, "电源监听不可用 ${it.javaClass.simpleName}") }
        sample(app, "进程启动")
    }

    override fun onReceive(context: Context, intent: Intent) = sample(context, "电源广播")

    fun sample(ctx: Context, event: String) {
        runCatching {
            val pm = checkNotNull(ctx.getSystemService(PowerManager::class.java))
            LogStore.append(ctx, "[$event] 系统省电=${pm.isPowerSaveMode} 空闲=${pm.isDeviceIdleMode} 精确闹钟=${Scheduler.canExact(ctx)}")
        }.onFailure { LogStore.append(ctx, "[$event] 电源采样失败 ${it.javaClass.simpleName}") }
    }
}
