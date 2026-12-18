package cn.edu.csu.checkin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 通知分三档：
 * - `checkin`：日常结果（已打卡 / 不在时段）
 * - `checkin_alert`：需要人工处理（二次认证、图形码、连续失败），高优先级
 * - `checkin_alert_quiet`：同一类事情，但发生在深夜（23:00–07:00）——不响铃、不震动
 * - `checkin_bg`：前台服务占位通知（低优先级、不可滑掉）
 */
object Notify {

    const val CHANNEL_RESULT = "checkin"
    const val CHANNEL_ALERT = "checkin_alert"
    const val CHANNEL_ALERT_QUIET = "checkin_alert_quiet"
    const val CHANNEL_BG = "checkin_bg"

    const val FG_ID = 1

    private val ids = java.util.concurrent.atomic.AtomicInteger(1000)

    fun ensureChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_RESULT) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_RESULT, "打卡结果", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        if (nm.getNotificationChannel(CHANNEL_ALERT) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ALERT, "需要处理", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        if (nm.getNotificationChannel(CHANNEL_BG) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_BG, "后台执行", NotificationManager.IMPORTANCE_LOW)
            )
        }
        if (nm.getNotificationChannel(CHANNEL_ALERT_QUIET) == null) {
            val quiet = NotificationChannel(
                CHANNEL_ALERT_QUIET, "需要处理（夜间静音）", NotificationManager.IMPORTANCE_DEFAULT
            )
            quiet.setSound(null, null)
            quiet.enableVibration(false)
            nm.createNotificationChannel(quiet)
        }
    }

    private fun privateBuilder(ctx: Context, channel: String): Notification.Builder {
        val publicVersion = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("解锁后查看通知")
            .build()
        return Notification.Builder(ctx, channel)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
    }

    fun blocked(ctx: Context, channel: String = CHANNEL_ALERT): String? = try {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        when {
            nm == null -> "通知服务不可用"
            !nm.areNotificationsEnabled() -> "应用通知已关闭"
            nm.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE -> "通知渠道已关闭（$channel）"
            else -> null
        }
    } catch (_: RuntimeException) { "无法读取通知状态" }

    private inline fun attempt(ctx: Context, channel: String, send: () -> Unit): Boolean {
        return try {
            ensureChannels(ctx)
            val reason = blocked(ctx, channel)
            if (reason != null) {
                LogStore.append(ctx, "通知未提交：$reason")
                false
            } else {
                send()
                true
            }
        } catch (e: RuntimeException) {
            LogStore.append(ctx, "通知提交失败：$channel ${e.javaClass.simpleName}")
            false
        }
    }

    private const val REVIEW_ID = 92
    fun clearReview(ctx: Context) {
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(REVIEW_ID) }
    }

    fun postReview(ctx: Context) = attempt(ctx, CHANNEL_ALERT) {
        val n = privateBuilder(ctx, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("今日待核对")
            .setContentText(Review.MESSAGE)
            .setContentIntent(contentPi(ctx, false))
            .setOnlyAlertOnce(true).setAutoCancel(true).build()
        checkNotNull(ctx.getSystemService(NotificationManager::class.java)).notify(REVIEW_ID, n)
    }

    private const val OUTCOME_ID = 93

    fun show(ctx: Context, r: CheckinFlow.Result, store: Store) {
        val done = store.lastOkToday
        if (done) clearReview(ctx)
        val channel = if (done && r.ok) CHANNEL_RESULT else CHANNEL_ALERT
        val title = when {
            done && !r.ok -> "今日已有成功记录，请核对"
            done -> "今日已打卡"
            store.failStreak >= 2 -> "连续执行异常，请核对"
            r.code.isNotBlank() -> "${r.title}（${r.code}）"
            else -> r.title
        }
        val body = if (done) store.successSummary() else r.body
        val sent = attempt(ctx, channel) {
            val nm = checkNotNull(ctx.getSystemService(NotificationManager::class.java))
            val key = "${store.lastRunDay}|$channel|$title|${r.code}"
            val repeat = runCatching {
                nm.activeNotifications.any { it.id == OUTCOME_ID && it.tag == null &&
                    it.notification.extras.getString("outcome_key") == key }
            }.getOrDefault(false)
            val n = privateBuilder(ctx, channel)
                .addExtras(android.os.Bundle().apply { putString("outcome_key", key) })
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title).setContentText(body)
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setContentIntent(contentPi(ctx, !done && r.needAuth))
                .setOnlyAlertOnce(repeat).setAutoCancel(true).build()
            nm.notify(OUTCOME_ID, n)
        }
        if (!sent) runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(OUTCOME_ID) }
    }

    fun showAlert(
        ctx: Context,
        title: String,
        text: String,
        openLogin: Boolean = false,
        silent: Boolean = false
    ) = attempt(ctx, if (silent) CHANNEL_ALERT_QUIET else CHANNEL_ALERT) {
        val nm = checkNotNull(ctx.getSystemService(NotificationManager::class.java))
        val n = privateBuilder(ctx, if (silent) CHANNEL_ALERT_QUIET else CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(contentPi(ctx, openLogin = openLogin))
            .setAutoCancel(true)
            .build()
        nm.notify(ids.incrementAndGet(), n)
    }

    /** 前台服务用的占位通知。 */
    fun progress(ctx: Context): Notification {
        ensureChannels(ctx)
        return privateBuilder(ctx, CHANNEL_BG)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("正在打卡…")
            .setContentText("连接学校服务器，稍等")
            .setContentIntent(contentPi(ctx, openLogin = false))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    fun contentPi(ctx: Context, openLogin: Boolean): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_LOGIN, openLogin)
        return PendingIntent.getActivity(
            ctx, if (openLogin) 5001 else 5000, i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    fun retryPi(ctx: Context): PendingIntent {
        val i = Intent(ctx, RunService::class.java)
            .setAction(RunService.ACTION_RUN)
            .putExtra(RunService.EXTRA_FORCE, true)
        return PendingIntent.getForegroundService(
            ctx, 6001, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }
}
