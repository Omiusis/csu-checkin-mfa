package cn.edu.csu.checkin

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** 本地核对与提醒，不依赖网络、精确闹钟或业务任务。 */
class ReviewWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result = try {
        inspect(applicationContext)
        Result.success()
    } catch (e: Exception) {
        LogStore.append(applicationContext, "本地核对失败：${e.javaClass.simpleName}")
        Result.retry()
    }

    companion object {
        private const val NAME = "daily_local_review"

        internal fun inspect(ctx: Context, now: Long = System.currentTimeMillis()) {
            val store = Store(ctx)
            Review.check(ctx, store, now)
            if (store.autoEnabled) CsuWidget.updateAll(ctx)
        }

        fun sync(ctx: Context, enabled: Boolean) {
            if (!enabled) Notify.clearReview(ctx)
            runCatching {
                val manager = WorkManager.getInstance(ctx.applicationContext)
                if (enabled) manager.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<ReviewWorker>(15, TimeUnit.MINUTES).build())
                else manager.cancelUniqueWork(NAME)
            }.onFailure {
                LogStore.append(ctx, "本地核对排期异常：${it.javaClass.simpleName}")
                if (enabled) Notify.showAlert(ctx, "备用核对提醒不可用", "请使用系统时钟提醒自己核对学校记录。")
            }
        }
    }
}
