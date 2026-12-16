package cn.edu.csu.checkin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 闹钟到点：
 * - RUN：触发一次打卡；
 * - VERIFY：21:30 复查"今天还没打卡"；
 * - REFRESH：时间窗开始前静默续期（用 CASTGC 换新 token），失败才提醒人工；
 * - WATCH：每天早上的晨检，昨天没有成功记录就提醒（闹钟被系统吞掉时，这是最后一道网）；
 * - NUDGE：自动打卡没开启时，每天提醒一次"现在不会自动打卡"。
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        // 广播里抛异常会直接给用户弹"已停止运行"，全部兜住并留一条日志
        try {
            handle(ctx, intent)
        } catch (e: Throwable) {
            runCatching { Store(ctx).log("闹钟处理异常：${e.javaClass.simpleName} ${e.message}") }
        }
    }

    private fun handle(ctx: Context, intent: Intent) {
        when (intent.action) {
            ACTION_RUN -> {
                Store(ctx).log("闹钟：打卡时刻到")
                // 先直连执行（闹钟已经把进程拉起来了，别再看 JobScheduler 的脸色），失败才退给 WorkManager
                if (!RunService.start(ctx, refreshOnly = false)) {
                    Store(ctx).log("闹钟：直接执行不可用，改用 WorkManager")
                    Scheduler.enqueueRun(ctx)
                }
                Scheduler.scheduleNext(ctx)
            }

            ACTION_REFRESH -> {
                Store(ctx).log("闹钟：续期时刻到")
                if (!RunService.start(ctx, refreshOnly = true)) {
                    Store(ctx).log("闹钟：直接续期不可用，改用 WorkManager")
                    Scheduler.enqueueRun(ctx, refreshOnly = true)
                }
                Scheduler.scheduleNext(ctx)
            }

            ACTION_VERIFY -> {
                val store = Store(ctx)
                if (!store.autoEnabled) return
                // 注意：lastRunDay 在"失败"时也会被写，判断是否真的打过要用 lastOkToday
                val done = store.lastOkToday
                Store(ctx).log("闹钟：时间窗结束复查（今天${if (done) "已打卡" else "还没打卡"}）")
                if (!done) {
                    val last = store.lastResult.ifBlank { "从未成功执行" }
                    Notify.showAlert(ctx, "今天还没打卡", "上次结果：$last\n点开 App 可以手动补一次。")
                }
                Scheduler.scheduleNext(ctx, store)
            }

            ACTION_NUDGE -> {
                val store = Store(ctx)
                if (store.autoEnabled) return
                if (store.token.isBlank() && store.username.isBlank()) return
                store.log("闹钟：提醒（自动打卡未开启）")
                Notify.showAlert(
                    ctx, "自动打卡没有开启",
                    "今天不会自动打卡。点这里打开 App，把“自动打卡”开关打开；也可以先点「立即打卡」。"
                )
                Scheduler.scheduleNudge(ctx, store)
            }

            ACTION_WATCH -> {
                val store = Store(ctx)
                if (!store.autoEnabled) return
                val y = dayKey(System.currentTimeMillis() - 24L * 60 * 60 * 1000)
                store.log("闹钟：晨检（昨天 $y ${if (store.okOn(y)) "有记录" else "没有成功记录"}）")
                if (!store.okOn(y)) {
                    Notify.showAlert(
                        ctx, "昨天没有打卡记录",
                        "App 昨天没有跑成功，可能被系统拦截（省电策略 / 自启动被关）或手机当时关机。" +
                                "打开 App 检查“手机设置”里的四项，再手动补一次。"
                    )
                }
                Scheduler.scheduleNext(ctx, store)
            }
        }
    }

    companion object {
        const val ACTION_RUN = "cn.edu.csu.checkin.action.RUN"
        const val ACTION_VERIFY = "cn.edu.csu.checkin.action.VERIFY"
        const val ACTION_REFRESH = "cn.edu.csu.checkin.action.REFRESH"
        const val ACTION_WATCH = "cn.edu.csu.checkin.action.WATCH"
        const val ACTION_NUDGE = "cn.edu.csu.checkin.action.NUDGE"
    }
}
