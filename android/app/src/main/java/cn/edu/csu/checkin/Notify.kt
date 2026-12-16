package cn.edu.csu.checkin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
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

    fun show(ctx: Context, r: CheckinFlow.Result) {
        ensureChannels(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val alert = r.needAuth || r.kind == CheckinFlow.Kind.FAILED
        val channel = if (alert) CHANNEL_ALERT else CHANNEL_RESULT

        val title = if (r.code.isBlank()) r.title else "${r.title}（${r.code}）"
        val n = privateBuilder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(r.detail)
            .setStyle(Notification.BigTextStyle().bigText(r.body))
            .setContentIntent(contentPi(ctx, r.needAuth))
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(ctx, R.drawable.ic_stat), "立即重试", retryPi(ctx)
                ).build()
            )
            .setAutoCancel(true)
            .build()
        try {
            nm.notify(ids.incrementAndGet(), n)
        } catch (e: SecurityException) {
            // 用户关了通知权限，忽略
        }
    }

    fun showAlert(
        ctx: Context,
        title: String,
        text: String,
        openLogin: Boolean = false,
        silent: Boolean = false
    ) {
        ensureChannels(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val n = privateBuilder(ctx, if (silent) CHANNEL_ALERT_QUIET else CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(contentPi(ctx, openLogin = openLogin))
            .setAutoCancel(true)
            .build()
        try {
            nm.notify(ids.incrementAndGet(), n)
        } catch (e: SecurityException) {
        }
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
