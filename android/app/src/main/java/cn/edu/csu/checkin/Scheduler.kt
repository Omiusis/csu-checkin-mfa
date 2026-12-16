package cn.edu.csu.checkin

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.Calendar
import java.util.Locale
import java.util.Random
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * 调度：AlarmManager 精确闹钟（主）+ WorkManager 周期任务（兜底）。
 *
 * WorkManager 的周期任务在 Doze / ColorOS 上会被推迟几小时，所以主路径是
 * `setExactAndAllowWhileIdle`；精确闹钟权限被撤时降级为 `setAndAllowWhileIdle`，
 * 再不行就只剩周期任务，不会崩。
 */
object Scheduler {

    const val UNIQUE_BACKSTOP = "csu_daily_backstop"
    const val UNIQUE_RUN = "csu_run_once"
    const val UNIQUE_REFRESH = "csu_refresh_once"
    const val UNIQUE_REFRESH_KEEPALIVE = "csu_refresh_keepalive"
    const val UNIQUE_REFRESH_RETRY = "csu_refresh_retry"
    const val UNIQUE_NOT_WINDOW = "csu_notwindow_retry"

    /** 1.0.0 用过的 unique name，升级后要清掉，避免一天跑两次。 */
    private const val OLD_UNIQUE = "csu_daily_checkin"

    private const val REQ_RUN = 2001
    private const val REQ_RUN2 = 2004
    private const val REQ_RUN3 = 2005
    private const val REQ_VERIFY = 2002
    private const val REQ_REFRESH = 2003
    private const val REQ_WATCH = 2006
    private const val REQ_NUDGE = 2007

    /** 计划时刻过去多久还没执行，就认为“那次唤醒被系统吞了”。 */
    private const val OVERDUE_GRACE_MS = 45L * 60 * 1000
    private const val WATCH_SKIP_MS = 2L * 60 * 60 * 1000

    /** 每天早上的“晨检”时刻：看看昨天到底有没有跑成。 */
    const val WATCH_HOUR = 8
    const val WATCH_MINUTE = 0

    /** 时间窗开始前多少分钟先静默续期一次，让打卡时手里已经有当天的新 token。 */
    const val REFRESH_LEAD_MIN = 20

    /** 21:30 的"今天还没打卡"复查。 */
    private const val VERIFY_HOUR = 21
    private const val VERIFY_MINUTE = 30

    /**
     * 旧版本遗留任务的清理。WorkManager 在某些机型/测试环境里可能没初始化，
     * 这里整体兜住——它不该成为启动崩溃的原因。
     */
    fun migrate(ctx: Context) {
        runCatching {
            val store = Store(ctx)
            if (store.migrated) return
            WorkManager.getInstance(ctx).cancelUniqueWork(OLD_UNIQUE)
            store.migrated = true
        }
    }

    fun enable(ctx: Context, store: Store = Store(ctx)) {
        migrate(ctx)
        store.autoEnabled = true
        cancelNudge(ctx)
        scheduleNext(ctx, store)
        val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val backstop = PeriodicWorkRequestBuilder<CheckinWorker>(1, TimeUnit.DAYS, 2, TimeUnit.HOURS)
            .setConstraints(net)
            .build()
        WorkManager.getInstance(ctx)
            .enqueueUniquePeriodicWork(UNIQUE_BACKSTOP, ExistingPeriodicWorkPolicy.UPDATE, backstop)
        // 2 小时保活续期：CAS 的 TGT 是"空闲超时"，6 小时太长；token 只到当天 24:00 也一并解决
        val keepalive = PeriodicWorkRequestBuilder<RefreshWorker>(2, TimeUnit.HOURS)
            .setConstraints(net)
            .build()
        WorkManager.getInstance(ctx)
            .enqueueUniquePeriodicWork(UNIQUE_REFRESH_KEEPALIVE, ExistingPeriodicWorkPolicy.UPDATE, keepalive)
    }

    fun disable(ctx: Context) {
        val store = Store(ctx)
        store.autoEnabled = false
        store.nextPlanAt = 0
        cancelAlarms(ctx)
        scheduleNudge(ctx, store)
        WorkManager.getInstance(ctx).cancelUniqueWork(UNIQUE_BACKSTOP)
        WorkManager.getInstance(ctx).cancelUniqueWork(UNIQUE_REFRESH_KEEPALIVE)
        WorkManager.getInstance(ctx).cancelUniqueWork(UNIQUE_REFRESH_RETRY)
    }

    /** 续期失败后 15 分钟重试一次：多数失败只是 Doze 里没网，没必要等到两小时后。 */
    fun enqueueRefreshSoon(ctx: Context, delayMin: Long = 15) {
        val req = OneTimeWorkRequestBuilder<RefreshWorker>()
            .setInitialDelay(delayMin, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(ctx)
            .enqueueUniqueWork(UNIQUE_REFRESH_RETRY, ExistingWorkPolicy.REPLACE, req)
    }

    /** 手动 / 卡片 / 快捷方式触发一次打卡（带 force，跳过"今天已打过"的判断）。 */
    fun runNow(ctx: Context) = enqueueRun(ctx, force = true)

    fun enqueueRun(ctx: Context, force: Boolean = false, refreshOnly: Boolean = false) {
        val req = OneTimeWorkRequestBuilder<CheckinWorker>()
            .setInputData(
                workDataOf(
                    CheckinWorker.KEY_FORCE to force,
                    CheckinWorker.KEY_REFRESH_ONLY to refreshOnly
                )
            )
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
            .build()
        val unique = if (refreshOnly) UNIQUE_REFRESH else UNIQUE_RUN
        WorkManager.getInstance(ctx).enqueueUniqueWork(unique, ExistingWorkPolicy.KEEP, req)
    }

    /**
     * 排下一次：时间窗内**三个**打卡闹钟（每次都会先查"今天是否已经打过"，重复触发是廉价的空跑）
     * + 窗口前 20 分钟的续期闹钟 + 21:30 复查。
     *
     * 为什么是三个：ColorOS / Doze 偶尔会漏掉一次唤醒，单点闹钟一旦被漏就没有第二次机会。
     * 三个不同时刻的闹钟把"漏掉一次"的概率压到很低，而多出来的那次最多花 1 秒判断后退出。
     */
    fun scheduleNext(ctx: Context, store: Store = Store(ctx)) {
        if (!store.autoEnabled) return
        val now = System.currentTimeMillis()
        val slots = nextSlots(store, now, 3)
        val reqCodes = intArrayOf(REQ_RUN, REQ_RUN2, REQ_RUN3)
        for (i in slots.indices) {
            setAlarm(ctx, reqCodes[i], AlarmReceiver.ACTION_RUN, slots[i])
        }
        store.nextPlanAt = slots.firstOrNull() ?: 0L
        setAlarm(ctx, REQ_VERIFY, AlarmReceiver.ACTION_VERIFY, verifyAt(store, now))
        setAlarm(ctx, REQ_REFRESH, AlarmReceiver.ACTION_REFRESH, refreshAt(store, now))
        setAlarm(ctx, REQ_WATCH, AlarmReceiver.ACTION_WATCH, watchAt(now))
    }

    /** 今天（或明天）时间窗内的打卡时刻：三等分区间内各自随机，同一天重排不抖动。 */
    /**
     * 真正用于排期的时段 = 用户时间窗 ∩ 服务端打卡时段。
     *
     * 服务端时段未知时（还没成功查过一次班次）就用用户时间窗；
     * 两者完全不相交（比如用户把窗设在 07:00-08:00）则退回服务端时段，否则永远排不出能打卡的点。
     */
    fun effectiveWindow(store: Store): Pair<Int, Int> {
        var start = store.winStartMin.coerceIn(0, 23 * 60 + 59)
        var end = store.winEndMin.coerceIn(0, 23 * 60 + 59)
        if (end <= start) end = (start + 60).coerceAtMost(23 * 60 + 59)
        val srvStart = store.serverWinStartMin
        val srvEnd = store.serverWinEndMin
        if (srvStart in 0..1439 && srvEnd in 0..1439 && srvEnd > srvStart) {
            val lo = maxOf(start, srvStart)
            val hi = minOf(end, srvEnd)
            if (hi - lo >= 10) {
                start = lo
                end = hi
            } else {
                start = srvStart
                end = srvEnd
            }
        }
        return start to end
    }

    /**
     * 当前是否落在实际可打卡时段内。
     *
     * “用户时间窗 ∩ 已学到的学校时段”才算有效时段；学校时段尚未学会时只用用户时间窗。
     * 自动任务（WorkManager 兜底、闹钟、解锁补跑）先做这个本地判断，避免在 11:39 这类
     * 非打卡时间请求学校接口、触发 E-BLOCK-02，再被误记成一次失败重试。
     */
    fun isInWindow(store: Store, now: Long = System.currentTimeMillis()): Boolean {
        val (start, end) = effectiveWindow(store)
        return isInWindow(start, end, now)
    }

    /** 纯时间判断，方便单测；结束分钟按左闭右开处理。 */
    fun isInWindow(startMin: Int, endMin: Int, now: Long): Boolean {
        val start = startMin.coerceIn(0, 23 * 60 + 59)
        val end = endMin.coerceIn(0, 23 * 60 + 59)
        if (end <= start) return isInWindow(start, (start + 60).coerceAtMost(23 * 60 + 59), now)
        val startAt = atMinute(now, start)
        val endAt = atMinute(now, end)
        return now >= startAt && now < endAt
    }

    fun slotsForDay(store: Store, dayMillis: Long): List<Long> {
        val (start, declaredEnd) = effectiveWindow(store)
        var end = declaredEnd
        if (end <= start) end = (start + 60).coerceAtMost(23 * 60 + 59)
        val span = (end - start).coerceAtLeast(1)
        val seedBase = dayKey(dayMillis).hashCode().toLong() * 31L + start
        return (0 until 3).map { i ->
            val lo = start + span * i / 3
            val hi = start + span * (i + 1) / 3
            val minute = if (hi <= lo) lo else lo + Random(seedBase + i).nextInt(hi - lo + 1)
            atMinute(dayMillis, minute)
        }.distinct()
    }

    /** 从现在起接下来的 [count] 个打卡时刻（跨天补足）。 */
    fun nextSlots(store: Store, now: Long, count: Int): List<Long> {
        val out = mutableListOf<Long>()
        var day = now
        while (out.size < count) {
            for (t in slotsForDay(store, day)) if (t > now && out.size < count) out.add(t)
            day = nextDayMillis(day)
        }
        return out
    }

    private fun atMinute(dayMillis: Long, minuteOfDay: Int): Long {
        val c = SchoolTime.cal()
        c.timeInMillis = dayMillis
        c.set(Calendar.HOUR_OF_DAY, (minuteOfDay / 60).coerceIn(0, 23))
        c.set(Calendar.MINUTE, minuteOfDay % 60)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    /** 下一次"静默续期"的时刻：时间窗开始前 [REFRESH_LEAD_MIN] 分钟，已过则顺延到明天。 */
    /** 复查时刻：时间窗结束后 10 分钟（跟着用户设的窗口走，不再固定 21:30）。 */
    fun verifyAt(store: Store, now: Long = System.currentTimeMillis()): Long {
        val c = SchoolTime.cal()
        c.timeInMillis = windowEndToday(store, now)
        c.add(Calendar.MINUTE, 10)
        while (c.timeInMillis <= now) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    fun refreshAt(store: Store, now: Long = System.currentTimeMillis()): Long {
        val c = SchoolTime.cal()
        c.timeInMillis = windowStartToday(store, now)
        c.add(Calendar.MINUTE, -REFRESH_LEAD_MIN)
        while (c.timeInMillis <= now) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    /** 给界面用的"下一次静默续期"描述。 */
    fun describeRefresh(store: Store): String {
        if (!store.autoEnabled) return "未开启"
        val c = SchoolTime.cal()
        c.timeInMillis = refreshAt(store)
        val f = SchoolTime.fmt("HH:mm")
        val prefix = if (dayKey(c.timeInMillis) == dayKey(System.currentTimeMillis())) "今天 " else "明天 "
        val head = prefix + f.format(c.time)
        return if (SchoolTime.needsLocalHint()) "$head（北京时间 · ${SchoolTime.localHint(c.timeInMillis)}）" else head
    }

    /** 某一天的计划时刻：时间窗内按日期做种子随机，同一天重排不抖动。 */
    fun planForDay(store: Store, dayMillis: Long): Long =
        planForDay(store.winStartMin, store.winEndMin, dayMillis)

    /** 纯函数版本，方便单测。 */
    fun planForDay(startMin: Int, endMin: Int, dayMillis: Long): Long {
        val start = startMin.coerceIn(0, 23 * 60 + 59)
        var end = endMin.coerceIn(0, 23 * 60 + 59)
        if (end <= start) end = (start + 60).coerceAtMost(23 * 60 + 59)
        val span = (end - start).coerceAtLeast(1)
        val seed = dayKey(dayMillis).hashCode().toLong() * 31L + start
        val minuteOfDay = start + Random(seed).nextInt(span + 1)
        val c = SchoolTime.cal()
        c.timeInMillis = dayMillis
        c.set(Calendar.HOUR_OF_DAY, minuteOfDay / 60)
        c.set(Calendar.MINUTE, minuteOfDay % 60)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    /**
     * 今天"真正能打卡"的时间窗起点（毫秒）：用户时间窗与学校时段取交集。
     * 以前这里只用 store.winStartMin，导致用户窗 19:30 开始时就在 19:3x 触发一次必然"不在时段"的打卡。
     */
    fun windowStartToday(store: Store, now: Long = System.currentTimeMillis()): Long {
        val (start, _) = effectiveWindow(store)
        return atMinute(now, start)
    }

    /** 今天"真正能打卡"的时间窗终点（毫秒）：同样取交集。 */
    fun windowEndToday(store: Store, now: Long = System.currentTimeMillis()): Long {
        val (_, end) = effectiveWindow(store)
        return atMinute(now, end)
    }

    fun nextDayMillis(now: Long): Long {
        val c = SchoolTime.cal()
        c.timeInMillis = now
        c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    /** 今天/明天 [hour]:[minute] 的下一次（严格晚于 now）。 */
    fun nextAt(hour: Int, minute: Int, now: Long = System.currentTimeMillis()): Long {
        val c = SchoolTime.cal()
        c.timeInMillis = now
        c.set(Calendar.HOUR_OF_DAY, hour)
        c.set(Calendar.MINUTE, minute)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    fun millisUntil(hour: Int, minute: Int): Long = nextAt(hour, minute) - System.currentTimeMillis()

    /** "自动打卡未开启"的每日提醒时刻：时间窗开始后 5 分钟。 */
    fun nudgeAt(store: Store, now: Long = System.currentTimeMillis()): Long {
        val m = (store.winStartMin + 5).coerceIn(0, 23 * 60 + 59)
        return nextAt(m / 60, m % 60, now)
    }

    /**
     * 自动打卡没开时排一个每日提醒闹钟；开了就取消。
     * 还没登录过（连账号都没填）时不提醒——否则新装用户每天被"去开自动打卡"骚扰，却连登录都没做。
     */
    fun scheduleNudge(ctx: Context, store: Store = Store(ctx)) {
        val notSetUp = store.token.isBlank() && store.username.isBlank()
        if (store.autoEnabled || notSetUp) {
            cancelNudge(ctx)
            return
        }
        setAlarm(ctx, REQ_NUDGE, AlarmReceiver.ACTION_NUDGE, nudgeAt(store))
    }

    fun cancelNudge(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        alarmPi(ctx, REQ_NUDGE, AlarmReceiver.ACTION_NUDGE, create = false)?.let { am.cancel(it) }
    }

    /**
     * 顶部状态卡用的"下次执行"：优先用已排期的时间；若存储的值缺失或已过期（比如刚升级、刚清过后台），
     * 就地按当前时间窗重算一个，不再显示成空白。
     */
    fun plannedAt(store: Store, now: Long = System.currentTimeMillis()): Long {
        if (!store.autoEnabled) return 0L
        if (store.nextPlanAt > now) return store.nextPlanAt
        return runCatching { nextSlots(store, now, 1).firstOrNull() ?: 0L }.getOrDefault(0L)
    }

    /** 带日期与"今天/明天"的完整描述（状态卡与卡片共用）。 */
    fun describeNextFull(store: Store, now: Long = System.currentTimeMillis()): String {
        if (!store.autoEnabled) return "未开启"
        val at = plannedAt(store, now)
        if (at <= 0L) return "待排期"
        val suffix = when (dayKey(at)) {
            dayKey(now) -> "（今天）"
            dayKey(now + 86_400_000L) -> "（明天）"
            else -> ""
        }
        val head = SchoolTime.fmt().format(java.util.Date(at)) + suffix
        return if (SchoolTime.needsLocalHint()) "$head（北京时间 · ${SchoolTime.localHint(at)}）" else "$head（北京时间）"
    }

    /** 给界面/卡片用的"下一次"描述。 */
    fun describeNext(store: Store): String {
        val at = store.nextPlanAt
        if (at <= 0 || !store.autoEnabled) return "未开启"
        val c = SchoolTime.cal()
        c.timeInMillis = at
        val f = SchoolTime.fmt("HH:mm")
        val today = dayKey(System.currentTimeMillis())
        val day = dayKey(at)
        val prefix = if (day == today) "今天 " else "明天 "
        return prefix + f.format(c.time)
    }

    /** 每天的晨检时刻（默认 08:00，严格晚于 now）。 */
    fun watchAt(now: Long = System.currentTimeMillis()): Long {
        val t = nextAt(WATCH_HOUR, WATCH_MINUTE, now)
        // 今天 08:00 之后的两小时内说明晨检刚跑过，直接排明天，避免同一天重复提醒
        return if (t - now < WATCH_SKIP_MS) nextAt(WATCH_HOUR, WATCH_MINUTE, t + 1000) else t
    }

    /**
     * 这次因为"还没到打卡时段"而没打成：算出现在离服务端时段开始还有多久，
     * 排一次 OneTime 任务在时段开始后 1 分钟重试（同时保留闹钟）。
     *
     * @return 排入的重试延迟（分钟）；无法计算（时段未知且已过）时返回 0 表示没排。
     */
    fun enqueueNotWindowRetry(ctx: Context, store: Store = Store(ctx)): Long {
        val now = System.currentTimeMillis()
        // 用“用户时间窗 ∩ 学校时段”的起点，既不提前撞 E-BLOCK-02，也不会在未知时段时
        // 每 15 分钟空跑一次。到点后仍由 CheckinFlow 向服务端确认一次。
        val (startMin, _) = effectiveWindow(store)
        val todayStart = atMinute(now, startMin)
        val target = if (now < todayStart) todayStart else atMinute(nextDayMillis(now), startMin)
        val delayMin = ((target - now) / 60000L + 1L).coerceIn(1L, 24L * 60L)
        val req = OneTimeWorkRequestBuilder<CheckinWorker>()
            .setInitialDelay(delayMin, java.util.concurrent.TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(UNIQUE_NOT_WINDOW, ExistingWorkPolicy.REPLACE, req)
        store.log("不在打卡时段：已排 ${delayMin} 分钟后自动重试")
        return delayMin
    }

    /** 六个闹钟：名称 ↔ requestCode/action 一一对应。 */
    private fun alarmSpec(): List<Triple<Int, String, String>> = listOf(
        Triple(REQ_RUN, AlarmReceiver.ACTION_RUN, "打卡①"),
        Triple(REQ_RUN2, AlarmReceiver.ACTION_RUN, "打卡②"),
        Triple(REQ_RUN3, AlarmReceiver.ACTION_RUN, "打卡③"),
        Triple(REQ_REFRESH, AlarmReceiver.ACTION_REFRESH, "续期"),
        Triple(REQ_VERIFY, AlarmReceiver.ACTION_VERIFY, "复查"),
        Triple(REQ_WATCH, AlarmReceiver.ACTION_WATCH, "晨检")
    )

    /** 当前还排在系统里的闹钟里，哪些已经不见了（多半是被系统清掉）。 */
    fun missingAlarms(ctx: Context): List<String> =
        alarmSpec().filter { alarmPi(ctx, it.first, it.second, create = false) == null }
            .map { it.third }

    /**
     * 体检：闹钟缺失就立刻重排，并返回一句人话（一切正常返回 null）。
     * 打开 App、跑完一次前台服务后都会调用——这是“被系统悄悄清掉”唯一能自己发现的机会。
     */
    fun audit(ctx: Context, store: Store = Store(ctx)): String? {
        if (!store.autoEnabled) return null
        val now = System.currentTimeMillis()
        val missing = missingAlarms(ctx)
        // nextPlanAt 只会在“闹钟真的响了并重排”时前进；它停在过去，说明那次唤醒没发生
        val planAt = store.nextPlanAt
        val overdue = planAt > 0 && now > planAt + OVERDUE_GRACE_MS
        if (missing.isEmpty() && !overdue) return null
        scheduleNext(ctx, store)
        val rest = missingAlarms(ctx)
        val parts = mutableListOf<String>()
        if (missing.isNotEmpty()) {
            parts.add(
                if (rest.isEmpty()) "闹钟缺失 ${missing.size} 个（已重排：${missing.joinToString("/")}）"
                else "闹钟缺失且重排后仍不完整：${rest.joinToString("/")}"
            )
        }
        if (overdue) {
            val f = SchoolTime.fmt("MM-dd HH:mm")
            val mins = (now - planAt) / 60000
            parts.add("上次计划 ${f.format(java.util.Date(planAt))} 已过 $mins 分钟仍无执行记录（已重排）")
        }
        val msg = parts.joinToString("；")
        store.log("体检：$msg")
        return msg
    }

    /** 给界面/诊断用的一句话。 */
    fun healthText(ctx: Context, store: Store): String {
        if (!store.autoEnabled) return "自动打卡未开启"
        val missing = missingAlarms(ctx)
        return if (missing.isEmpty()) {
            "闹钟：6 个全部就位（打卡×3 / 续期 / 复查 / 晨检）"
        } else {
            "闹钟：缺失 ${missing.size} 个（${missing.joinToString("/")}）"
        }
    }

    private fun setAlarm(ctx: Context, reqCode: Int, action: String, at: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = alarmPi(ctx, reqCode, action) ?: return
        try {
            // setAlarmClock 是系统里最高优先级的定时方式：不受 Doze 限制、不需要精确闹钟权限，
            // ColorOS 这类省电策略对它的压制也最轻（代价是状态栏会显示闹钟图标）。
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, showPi(ctx)), pi)
        } catch (e: Exception) {
            try {
                val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
                if (exact) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                }
            } catch (e2: SecurityException) {
                runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
            }
        }
    }

    /** setAlarmClock 需要一个"点闹钟图标时打开哪"的 PendingIntent。 */
    private fun showPi(ctx: Context): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
        return PendingIntent.getActivity(
            ctx, 3001, i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun cancelAlarms(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        alarmPi(ctx, REQ_RUN, AlarmReceiver.ACTION_RUN, create = false)?.let { am.cancel(it) }
        alarmPi(ctx, REQ_RUN2, AlarmReceiver.ACTION_RUN, create = false)?.let { am.cancel(it) }
        alarmPi(ctx, REQ_RUN3, AlarmReceiver.ACTION_RUN, create = false)?.let { am.cancel(it) }
        alarmPi(ctx, REQ_VERIFY, AlarmReceiver.ACTION_VERIFY, create = false)?.let { am.cancel(it) }
        alarmPi(ctx, REQ_REFRESH, AlarmReceiver.ACTION_REFRESH, create = false)?.let { am.cancel(it) }
        alarmPi(ctx, REQ_WATCH, AlarmReceiver.ACTION_WATCH, create = false)?.let { am.cancel(it) }
        alarmPi(ctx, REQ_NUDGE, AlarmReceiver.ACTION_NUDGE, create = false)?.let { am.cancel(it) }
    }

    private fun alarmPi(ctx: Context, reqCode: Int, action: String, create: Boolean = true): PendingIntent? {
        val intent = Intent(ctx, AlarmReceiver::class.java).setAction(action)
        val flags = PendingIntent.FLAG_IMMUTABLE or
                (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE)
        return PendingIntent.getBroadcast(ctx, reqCode, intent, flags)
    }

    /** 精确闹钟权限是否可用（API 31+ 可被用户撤销）。 */
    fun canExact(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return false
        return am.canScheduleExactAlarms()
    }

    /** 仅供调试：当前时区。 */
    fun tz(): String = SchoolTime.TZ.id
}
