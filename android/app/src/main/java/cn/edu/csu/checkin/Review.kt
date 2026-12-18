package cn.edu.csu.checkin

import android.content.Context
import android.provider.Settings
import java.util.Date

/** 只使用本地记录。复查不发起网络请求，也不改变打卡结果。 */
internal object Review {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("review_state", Context.MODE_PRIVATE)

    private fun bootCount(ctx: Context) = runCatching {
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    fun recordBoot(ctx: Context) {
        runCatching {
            prefs(ctx).edit().putInt("boot", bootCount(ctx))
                .putLong("received", System.currentTimeMillis()).apply()
        }.onFailure { LogStore.append(ctx, "开机诊断记录失败") }
    }

    fun bootStatus(ctx: Context): String = runCatching {
        val p = prefs(ctx)
        val count = bootCount(ctx)
        val time = p.getLong("received", 0)
        when {
            time == 0L -> "尚无开机广播记录"
            count >= 0 && p.getInt("boot", -1) in 0 until count -> "本次重启后未记录开机广播"
            else -> "最近开机广播 ${SchoolTime.fmt().format(Date(time))}（北京时间）"
        }
    }.getOrDefault("无法读取开机记录")

    enum class State { NONE, DUE, CLOSED }

    fun state(enabled: Boolean, done: Boolean, minute: Int, localEnd: Int, schoolEnd: Int): State {
        if (!enabled || done) return State.NONE
        val deadline = schoolEnd.takeIf { it in 1..1439 }
        if (deadline != null && minute >= deadline) return State.CLOSED
        val check = minOf(localEnd + 10, deadline?.minus(30) ?: 1439).coerceIn(0, 1439)
        return if (minute >= check) State.DUE else State.NONE
    }

    fun current(s: Store, now: Long = System.currentTimeMillis()): State {
        val c = SchoolTime.cal().apply { timeInMillis = now }
        val minute = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
        return state(s.autoEnabled, s.okOn(dayKey(now)), minute, Scheduler.effectiveWindow(s).second, s.serverWinEndMin)
    }

    const val MESSAGE = "本机未见今日成功记录，请到学校官方页面核对。"

    @Synchronized fun check(ctx: Context, s: Store, now: Long = System.currentTimeMillis()) {
        runCatching {
            val p = prefs(ctx)
            val today = dayKey(now)
            if (current(s, now) != State.DUE) {
                Notify.clearReview(ctx)
                return
            }
            if (p.getString("posted", null) == today) return
            if (Notify.postReview(ctx)) {
                p.edit().putString("posted", today).apply()
                LogStore.append(ctx, "今日核对提醒已提交系统，送达情况未知")
            }
        }.onFailure { LogStore.append(ctx, "核对提醒异常 ${it.javaClass.simpleName}") }
    }
}
