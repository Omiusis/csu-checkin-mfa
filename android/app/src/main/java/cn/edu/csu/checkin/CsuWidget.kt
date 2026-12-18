package cn.edu.csu.checkin

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/**
 * 桌面卡片的状态与刷新。
 *
 * 只做标准 AppWidget：ColorOS 的"原子组件"没有公开 SDK，第三方个性化卡片
 * 靠的是应用商店白名单，个人自签名 APK 拿不到。标准卡片仍可进"添加组件"列表、
 * 长按改尺寸，并且在系统桌面、负一屏都能用。
 */
object CsuWidget {

    enum class Mode { RUN, LOGIN, OPEN }

    data class State(
        val status: String,
        val sub: String,
        val button: String,
        val mode: Mode,
        val accent: Int
    )

    fun state(ctx: Context): State {
        val s = Store(ctx)
        val review = Review.current(s)
        return when {
            review != Review.State.NONE -> State("今日待核对",
                if (review == Review.State.CLOSED) "已过参考截止时间，请核对" else "本机无成功记录，请核对学校页面",
                "查看", Mode.OPEN, android.graphics.Color.parseColor("#FFB080"))
            s.conflictToday -> State("今日已有成功记录", s.successSummary(), "查看", Mode.OPEN, android.graphics.Color.parseColor("#FFB080"))
            s.lastOkToday -> State("今日已打卡", s.successSummary(), "查看", Mode.OPEN, android.graphics.Color.parseColor("#7FE3A0"))
            !s.autoEnabled ->
                State("未开启", "自动打卡未开启 · 点这里去开启", "去开启", Mode.OPEN, android.graphics.Color.parseColor("#FFD166"))

            s.lastKind == CheckinFlow.Kind.NEED_AUTH.name ->
                State("需要认证", "点这里完成一次短信验证", "去认证", Mode.LOGIN, android.graphics.Color.parseColor("#FFD166"))

            s.failStreak >= 2 ->
                State("打卡失败", lastLine(s), "重试", Mode.RUN, android.graphics.Color.parseColor("#FF8A80"))

            else ->
                State("待打卡", "下次：${Scheduler.describeNextFull(s)}", "立即打卡", Mode.RUN, android.graphics.Color.parseColor("#FFD166"))
        }
    }

    fun updateAll(ctx: Context) {
        // 桌面卡片在广播/Worker 里刷新，任何一个 RemoteViews 异常都不能把进程带下去
        runCatching {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val comp = ComponentName(ctx, CsuWidgetProvider::class.java)
            val ids = mgr.getAppWidgetIds(comp)
            if (ids == null || ids.isEmpty()) return
            val st = state(ctx)
            val next = Scheduler.describeNextFull(Store(ctx))
            for (id in ids) {
                runCatching { mgr.updateAppWidget(id, build(ctx, st, next, id)) }
            }
        }.onFailure { runCatching { Store(ctx).log("卡片刷新失败：${it.javaClass.simpleName} ${it.message}") } }
    }

    private fun build(ctx: Context, st: State, next: String, widgetId: Int): RemoteViews {
        val v = RemoteViews(ctx.packageName, R.layout.widget_checkin)
        v.setTextViewText(R.id.tvStatus, st.status)
        v.setTextViewText(R.id.tvSub, st.sub)
        v.setTextViewText(R.id.tvNext, if (next == "未开启") "" else "自动 · $next")
        v.setTextViewText(R.id.btnAction, st.button)
        v.setTextColor(R.id.tvStatus, st.accent)
        v.setOnClickPendingIntent(R.id.btnAction, actionPi(ctx, st.mode, widgetId))
        v.setOnClickPendingIntent(R.id.widget_root, openPi(ctx, false, widgetId))
        return v
    }

    private fun actionPi(ctx: Context, mode: Mode, widgetId: Int): PendingIntent {
        val i = when (mode) {
            Mode.LOGIN -> Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(MainActivity.EXTRA_OPEN_LOGIN, true)

            // 直接起前台服务：点卡片本身就是用户交互，允许启动 FGS，且不必等 WorkManager 排队
            Mode.RUN -> Intent(ctx, RunService::class.java)
                .setAction(RunService.ACTION_RUN)

            Mode.OPEN -> Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return if (mode == Mode.RUN) {
            PendingIntent.getForegroundService(ctx, 7000 + widgetId, i, flags)
        } else {
            PendingIntent.getActivity(ctx, 7100 + widgetId, i, flags)
        }
    }

    private fun openPi(ctx: Context, openLogin: Boolean, widgetId: Int): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MainActivity.EXTRA_OPEN_LOGIN, openLogin)
        return PendingIntent.getActivity(
            ctx, 7200 + widgetId, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun lastLine(s: Store): String {
        val r = s.lastResult
        return if (r.isBlank()) "还没有执行记录" else r.take(60)
    }
}
