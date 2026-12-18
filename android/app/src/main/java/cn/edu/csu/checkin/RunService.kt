package cn.edu.csu.checkin

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import java.util.concurrent.Executors

/**
 * 闹钟到点后**直接**执行打卡/续期（不等 WorkManager）。
 *
 * 为什么需要它：WorkManager 的任务最终要交给系统的 JobScheduler；当 App 很少被打开、
 * 被 ColorOS 归入"很少使用"桶时，JobScheduler 会把任务推迟几小时甚至到第二天。
 * 而由 `setAlarmClock` 触发的广播会立刻把进程拉起来——既然进程已经起来了，
 * 就干脆在这里直接干活（前台服务保证不会被立刻杀掉），WorkManager 只当兜底。
 */
class RunService : Service() {

    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate() {
        super.onCreate()
        startForegroundCompat()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val refreshOnly = intent?.action == ACTION_REFRESH
        val force = intent?.getBooleanExtra(EXTRA_FORCE, false) ?: false
        io.execute {
            try {
                val store = Store(this)
                store.log(if (refreshOnly) "服务：开始续期" else "服务：开始打卡")
                if (refreshOnly) {
                    SessionKeeper.refresh(this, store) { line -> Log.i(TAG, line) }
                } else {
                    if (store.lastOkToday) {
                        store.log("服务：今天已经打过卡，跳过")
                    } else if (!force && !store.autoEnabled) {
                        store.log("服务：自动打卡未开启，跳过")
                    } else if (!force && !Scheduler.isInWindow(store)) {
                        store.log("服务：当前不在打卡时段，跳过（不请求学校接口）")
                        Scheduler.enqueueNotWindowRetry(this, store)
                    } else {
                        PowerTrace.sample(this, "前台服务/$startId")
                        val r = CheckinFlow.run(this) { line -> Log.i(TAG, line) }
                        CheckinWorker.finish(this, store, r, "前台服务/$startId")
                        if (r.kind == CheckinFlow.Kind.NOT_WINDOW) {
                            Scheduler.enqueueNotWindowRetry(this, store)
                        }
                    }
                    Scheduler.scheduleNext(this, store)
                }
                // 每次真正被唤醒时顺手体检：闹钟若已被系统清掉，这里能补回来并留痕
                Scheduler.audit(this, store)?.let { fix ->
                    store.log("体检：$fix")
                    // 闹钟被系统清掉是"用户看不见的故障"：每天最多提醒一次，让 TA 知道要改系统设置
                    if (store.alarmAlertDay != dayKey()) {
                        store.alarmAlertDay = dayKey()
                        Notify.showAlert(
                            this, "定时任务被系统清理，已自动重排",
                            "$fix\n如果经常出现：设置 → 应用 → CSU 打卡 → 耗电管理 → 允许后台活动，" +
                                "并把「自启动」打开。"
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "服务执行失败：${e.message}")
                runCatching { Store(this).log("服务执行失败：${e.message}") }
            } finally {
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val n: Notification = Notify.progress(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(Notify.FG_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(Notify.FG_ID, n)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CsuCheckin"
        const val ACTION_RUN = "cn.edu.csu.checkin.service.RUN"
        const val ACTION_REFRESH = "cn.edu.csu.checkin.service.REFRESH"
        const val EXTRA_FORCE = "force"

        /** 尽力直接执行；系统不允许从后台起前台服务时返回 false，调用方回退到 WorkManager。 */
        fun start(ctx: Context, refreshOnly: Boolean, force: Boolean = false): Boolean = try {
            val i = Intent(ctx, RunService::class.java)
                .setAction(if (refreshOnly) ACTION_REFRESH else ACTION_RUN)
                .putExtra(EXTRA_FORCE, force)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
            else ctx.startService(i)
            true
        } catch (e: Exception) {
            runCatching { Store(ctx).log("直接执行被系统拒绝：${e.javaClass.simpleName}") }
            false
        }
    }
}
