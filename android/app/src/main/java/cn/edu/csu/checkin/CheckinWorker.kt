package cn.edu.csu.checkin

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 一次打卡执行：
 * 1. 先申请前台服务，避免长睡眠后被系统当成可随时冻结的后台任务；
 * 2. 跑 [CheckinFlow]（内部已把 IOException 归成 NETWORK）；
 * 3. 写回状态、发通知、刷新桌面卡片、排下一天；
 * 4. 只有网络类失败才 `retry()`，其余直接失败（避免把账号顶进图形码）。
 */
class CheckinWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): ListenableWorker.Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        val store = Store(app)
        val force = inputData.getBoolean(KEY_FORCE, false)
        val refreshOnly = inputData.getBoolean(KEY_REFRESH_ONLY, false)

        // 只续期：拿 CASTGC 静默换一张新票、换新 token，不碰打卡接口
        if (refreshOnly) return@withContext refreshSession(app, store)

        // 同一天已经成功过就不重复打（手动"立即打卡"会带 force）
        if (!force && store.lastOkToday) {
            Log.i(TAG, "今天已经打过卡，跳过")
            return@withContext ListenableWorker.Result.success()
        }

        // 周期兜底 / 闹钟回退 / 解锁补跑等自动路径先做本地时段判断。
        // 不在时段内直接跳过，不请求学校接口，也不写 E-BLOCK-02，避免 11:39 这类
        // 非打卡时间被当成一次失败并排 501 分钟重试。手动点击（force=true）保留原行为。
        if (!force) {
            if (!store.autoEnabled) {
                Log.i(TAG, "自动打卡未开启，跳过")
                return@withContext ListenableWorker.Result.success()
            }
            if (!Scheduler.isInWindow(store)) {
                Log.i(TAG, "当前不在打卡时段，跳过自动任务")
                store.log("自动任务：当前不在打卡时段，跳过（不请求学校接口）")
                Scheduler.enqueueNotWindowRetry(app, store)
                return@withContext ListenableWorker.Result.success()
            }
        }

        try {
            setForeground(foreground())
        } catch (e: Exception) {
            Log.w(TAG, "前台服务申请失败，继续后台执行：${e.message}")
        }

        val r = CheckinFlow.run(app) { line -> Log.i(TAG, line) }
        finish(app, store, r)

        when {
            r.ok -> ListenableWorker.Result.success()
            r.kind == CheckinFlow.Kind.NETWORK && runAttemptCount < MAX_ATTEMPTS -> {
                Log.i(TAG, "网络异常，第 ${runAttemptCount + 1} 次重试")
                ListenableWorker.Result.retry()
            }
            else -> ListenableWorker.Result.failure()
        }
    }

    /** 静默续期：每天时间窗前跑一次，把 token 续到下一个零点之后。 */
    private fun refreshSession(app: Context, store: Store): ListenableWorker.Result {
        val ok = SessionKeeper.refresh(app, store) { line -> Log.i(TAG, "续期：$line") }
        return if (ok) ListenableWorker.Result.success() else ListenableWorker.Result.failure()
    }

    private fun foreground(): ForegroundInfo {
        val n = Notify.progress(applicationContext)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(Notify.FG_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(Notify.FG_ID, n)
        }
    }

    companion object {
        private const val TAG = "CsuCheckin"
        const val KEY_FORCE = "force"
        const val KEY_REFRESH_ONLY = "refresh_only"
        private const val MAX_ATTEMPTS = 3

        /** 结果落库 + 通知 + 卡片 + 排下一次。 */
        fun finish(app: Context, store: Store, r: CheckinFlow.Result) {
            store.lastRunAt = System.currentTimeMillis()
            store.lastResult = if (r.code.isBlank()) "${r.title}：${r.detail}" else "${r.title}（${r.code}）：${r.detail}"
            store.lastKind = r.kind.name
            store.lastRunDay = dayKey()
            store.log(Err.tag(r.code, "打卡：${r.title}｜${r.detail}"))

            if (r.ok) {
                store.failStreak = 0
            } else if (r.kind != CheckinFlow.Kind.NOT_WINDOW &&
                r.kind != CheckinFlow.Kind.NO_CRED &&
                r.kind != CheckinFlow.Kind.GATE
            ) {
                store.failStreak += 1
            }

            Notify.show(app, r)
            CsuWidget.updateAll(app)
            Scheduler.scheduleNext(app, store)
            // 这次是"还没到学校时段"：别就此收工，排一个开窗后的重试（所有入口共用这里）
            if (r.kind == CheckinFlow.Kind.NOT_WINDOW) {
                Scheduler.enqueueNotWindowRetry(app, store)
            }

            if (store.failStreak >= 2 && !r.ok) {
                Notify.showAlert(
                    app, "自动打卡已暂停重试",
                    "连续 ${store.failStreak} 次失败：${r.detail}\n" +
                            "错误码 ${r.code}${if (r.hint.isNotBlank()) "；建议：${r.hint}" else ""}"
                )
            }
        }
    }
}
