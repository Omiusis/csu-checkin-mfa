package cn.edu.csu.checkin

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat

/**
 * 权限闸门：**权限不符合要求时直接拒绝服务**（用户 2026-12-01 的要求）。
 *
 * 为什么要这么硬：这个 App 的价值全在"没人看着也能跑"。缺通知 → 失败了你不知道；
 * 缺电池豁免/精确闹钟 → 半夜的闹钟会被吞掉；没确认自启动 → 重启后不再布防。
 * 与其让用户以为"开好了"，不如在点下去的那一刻就说清楚。
 *
 * 注意：后台服务（[RunService]、`CheckinWorker`）**不**走闸门——它可能在任何时候被系统拉起，
 * 拒绝执行只会让用户更晚知道；后台只记录 `E-GATE-01` 并提示。
 */
object Gate {

    data class Issue(
        /** 供点击跳转设置用。 */
        val key: String,
        val title: String,
        val detail: String
    )

    const val KEY_NOTIFY = "notify"
    const val KEY_BATTERY = "battery"
    const val KEY_ALARM = "alarm"
    const val KEY_BOOT = "boot"
    const val KEY_LOCATION = "location"

    /** 这些是"自动打卡能成立"的最小集合。 */
    fun issuesForAuto(ctx: Context, store: Store): List<Issue> = buildList {
        addAll(issuesForRun(ctx, store, requireAlarm = true))
    }

    /**
     * 前台动作所需的权限。
     *
     * @param requireAlarm 定时打卡才需要精确闹钟；立即续期不需要。
     * @param requireBoot 只有"自动打卡"才依赖自启动；前台一次性动作不依赖。
     */
    fun issuesForRun(
        ctx: Context,
        store: Store,
        requireAlarm: Boolean = true,
        requireBoot: Boolean = true
    ): List<Issue> = buildList {
        if (!notificationsEnabled(ctx)) add(
            Issue(KEY_NOTIFY, "通知权限未开启", "失败时无法提醒你，等于自动打卡裸奔。")
        )
        if (!ignoringBattery(ctx)) add(
            Issue(KEY_BATTERY, "未允许后台活动（忽略电池优化）", "ColorOS 会冻结 App，定时任务可能被推迟数小时。")
        )
        if (requireAlarm && !canExactAlarm(ctx)) add(
            Issue(KEY_ALARM, "精确闹钟不可用", "系统会把闹钟改成\"大概这个时间\"，可能错过打卡窗口。")
        )
        if (requireBoot && !store.bootConfirmed) add(
            Issue(KEY_BOOT, "自启动未确认", "ColorOS 不提供查询接口：请到系统设置里允许自启动，然后回来点\"我已设置\"。")
        )
    }

    fun issuesForLocation(ctx: Context): List<Issue> = buildList {
        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) add(
            Issue(KEY_LOCATION, "定位权限未开启", "开启后才能用『用当前位置填入』自动获取坐标。")
        )
    }

    fun notificationsEnabled(ctx: Context): Boolean {
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java) ?: return false
        return nm.areNotificationsEnabled()
    }

    fun ignoringBattery(ctx: Context): Boolean {
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    fun canExactAlarm(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return false
        return am.canScheduleExactAlarms()
    }

    /** 人话汇总，用于日志与详情弹窗标题。 */
    fun describe(issues: List<Issue>): String =
        issues.joinToString("；") { it.title }
}
