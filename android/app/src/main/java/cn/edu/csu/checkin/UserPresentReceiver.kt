package cn.edu.csu.checkin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 解锁补跑：ColorOS 的省电策略经常让定时任务错过时间窗，
 * 但用户一解锁手机，进程就会被放出来——这时补一次最有效。
 *
 * 只在"已开启自动打卡 + 今天还没成功 + 已过时间窗起点 + 连续失败没超标"时触发。
 */
class UserPresentReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_USER_PRESENT) return
        val store = Store(ctx)
        if (!store.autoEnabled) return

        val now = System.currentTimeMillis()
        val inWindow = now >= Scheduler.windowStartToday(store, now) &&
                now <= Scheduler.windowEndToday(store, now)

        if (!inWindow) {
            // 窗口外解锁：token 过期、或超过 4 小时没续期成功过，就顺手静默续一次
            val stale = store.lastRefreshAt == 0L || now - store.lastRefreshAt > 4 * 3600_000L
            if (store.tokenExpired || stale) {
                store.log("解锁补续期（token 过期=${store.tokenExpired}, stale=$stale）")
                if (!RunService.start(ctx, refreshOnly = true)) {
                    Scheduler.enqueueRun(ctx, refreshOnly = true)
                }
            }
            return
        }

        if (store.lastOkToday) return
        if (store.failStreak >= 2) return
        store.log("解锁补打卡（窗口内且今天未成功）")
        if (!RunService.start(ctx, refreshOnly = false)) Scheduler.enqueueRun(ctx)
    }
}
