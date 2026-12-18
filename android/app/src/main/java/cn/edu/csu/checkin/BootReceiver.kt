package cn.edu.csu.checkin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val event = if (intent.action == Intent.ACTION_BOOT_COMPLETED) "开机" else if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) "更新" else return
        LogStore.append(ctx, "收到${event}广播")
        if (event == "开机") Review.recordBoot(ctx)
        runCatching {
            val store = Store(ctx)
            ReviewWorker.sync(ctx, store.autoEnabled)
            Review.check(ctx, store)
            if (store.autoEnabled) {
                Scheduler.enable(ctx)
            } else {
                // 没开自动打卡时也要把"每天提醒"排上，否则用户会以为它会自己跑
                Scheduler.scheduleNudge(ctx, store)
            }
        }.onSuccess { LogStore.append(ctx, "${event}排期调用结束，实际触发待确认") }
            .onFailure {
                LogStore.append(ctx, "${event}初始化失败：${it.javaClass.simpleName}")
                Notify.showAlert(ctx, "${event}后排期异常", "请打开应用检查提醒状态，并核对学校记录。")
            }
        runCatching { CsuWidget.updateAll(ctx) }
    }
}
