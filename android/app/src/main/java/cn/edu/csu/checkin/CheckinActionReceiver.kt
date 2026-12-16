package cn.edu.csu.checkin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 卡片按钮 / 通知按钮 / 快捷方式背后的广播入口。
 * 走广播而不是直接起 Activity，是为了在锁屏、后台时也能立刻排一次打卡。
 */
class CheckinActionReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            ACTION_RUN_NOW -> Scheduler.enqueueRun(ctx, force = true)

            ACTION_OPEN_LOGIN -> {
                val i = Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(MainActivity.EXTRA_OPEN_LOGIN, true)
                ctx.startActivity(i)
            }
        }
    }

    companion object {
        const val ACTION_RUN_NOW = "cn.edu.csu.checkin.action.RUN_NOW"
        const val ACTION_OPEN_LOGIN = "cn.edu.csu.checkin.action.OPEN_LOGIN"
    }
}
