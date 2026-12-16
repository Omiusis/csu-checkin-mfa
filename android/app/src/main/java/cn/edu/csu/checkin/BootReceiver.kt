package cn.edu.csu.checkin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val store = Store(ctx)
        runCatching {
            if (store.autoEnabled) {
                Scheduler.enable(ctx)
            } else {
                // 没开自动打卡时也要把"每天提醒"排上，否则用户会以为它会自己跑
                Scheduler.scheduleNudge(ctx, store)
            }
        }.onFailure { runCatching { store.log("开机重排失败：${it.javaClass.simpleName} ${it.message}") } }
        runCatching { CsuWidget.updateAll(ctx) }
    }
}
