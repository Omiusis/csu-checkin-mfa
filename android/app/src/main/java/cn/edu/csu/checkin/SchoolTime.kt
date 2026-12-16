package cn.edu.csu.checkin

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 学校（中南大学）用的是北京时间，打卡时段、班次、JWT 到期都以它为准。
 *
 * 手机可能在外地/国外，系统时区不等于北京时间：如果直接用 `Calendar.getInstance()`，
 * 20:00-23:30 会被理解成"手机本地 20:00"，出国后就会整体错位。
 * 所以排期、判"今天/明天"、显示时刻全部走这里；日志时间戳仍用手机本地时间（方便对照现场）。
 */
object SchoolTime {

    val TZ: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

    fun cal(): Calendar = Calendar.getInstance(TZ)

    fun fmt(pattern: String = "MM-dd HH:mm"): SimpleDateFormat =
        SimpleDateFormat(pattern, Locale.CHINA).apply { timeZone = TZ }

    fun day(ms: Long): String = fmt("yyyy-MM-dd").format(Date(ms))

    fun hhmm(ms: Long): String = fmt("HH:mm").format(Date(ms))

    /** 手机时区相对北京时间差多少分钟（东八区为 0）。 */
    fun deviceOffsetMinutes(): Int {
        val now = System.currentTimeMillis()
        return ((TimeZone.getDefault().getOffset(now) - TZ.getOffset(now)) / 60_000L).toInt()
    }

    /** 手机不在东八区时才需要在界面上补一行"本地时间"。 */
    fun needsLocalHint(): Boolean = deviceOffsetMinutes() != 0

    /** 同一时刻在手机本地的写法，例如"本地 12-03 22:13"。 */
    fun localHint(ms: Long): String =
        "本地 " + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(ms))

    /** 把小时:分钟按北京时间解析成"今天/明天"的绝对时刻。 */
    fun atMinute(dayMillis: Long, minuteOfDay: Int): Long {
        val c = cal()
        c.timeInMillis = dayMillis
        c.set(Calendar.HOUR_OF_DAY, (minuteOfDay / 60).coerceIn(0, 23))
        c.set(Calendar.MINUTE, minuteOfDay % 60)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }
}
