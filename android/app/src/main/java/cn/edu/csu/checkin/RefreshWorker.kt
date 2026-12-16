package cn.edu.csu.checkin

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 6 小时一次的保活续期：只换 token，不打卡。
 *
 * 为什么需要它：平台的 JWT 只到当天 24:00，而 CAS 的 CASTGC 也可能有空闲超时。
 * 定时（每 6 小时）续一次既能保证 token 是新的，也顺手把 CASTGC 的计时推后，
 * 这样绝大多数时候"再也不会需要人工登录"。
 */
class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): ListenableWorker.Result = withContext(Dispatchers.IO) {
        val store = Store(applicationContext)
        val ok = SessionKeeper.refresh(applicationContext, store) { line ->
            Log.i("CsuCheckin", "保活续期：$line")
        }
        // 2 小时一次的保活是"另一条链路"：即使闹钟被系统清掉，这里也能把布防补回来
        Scheduler.audit(applicationContext, store)?.let { fix ->
            store.log("体检（保活）：$fix")
            if (store.alarmAlertDay != dayKey()) {
                store.alarmAlertDay = dayKey()
                Notify.showAlert(
                    applicationContext, "定时任务被系统清理，已自动重排",
                    "$fix\n请检查「耗电管理 → 允许后台活动」与「自启动」。"
                )
            }
        }
        if (ok) ListenableWorker.Result.success() else ListenableWorker.Result.failure()
    }
}
