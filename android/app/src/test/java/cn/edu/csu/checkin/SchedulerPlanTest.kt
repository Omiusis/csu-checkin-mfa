package cn.edu.csu.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class SchedulerPlanTest {

    private fun dayAt(y: Int, m: Int, d: Int): Long {
        val c = Calendar.getInstance()
        c.set(y, m - 1, d, 12, 0, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    private fun minuteOfDay(millis: Long): Int {
        val c = Calendar.getInstance()
        c.timeInMillis = millis
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
    }

    @Test
    fun planForDay_alwaysInsideWindow() {
        val start = 19 * 60 + 30
        val end = 21 * 60
        for (d in 1..28) {
            val at = Scheduler.planForDay(start, end, dayAt(2026, 3, d))
            val m = minuteOfDay(at)
            assertTrue("$m 不在 [$start, $end]", m in start..end)
            // 秒和毫秒必须归零，否则闹钟时间看起来会奇怪
            val c = Calendar.getInstance()
            c.timeInMillis = at
            assertEquals(0, c.get(Calendar.SECOND))
            assertEquals(0, c.get(Calendar.MILLISECOND))
        }
    }

    @Test
    fun planForDay_isStableForSameDay() {
        val day = dayAt(2026, 3, 15)
        val a = Scheduler.planForDay(19 * 60 + 30, 21 * 60, day)
        val b = Scheduler.planForDay(19 * 60 + 30, 21 * 60, day)
        assertEquals(a, b)
    }

    @Test
    fun planForDay_variesAcrossDays() {
        val times = (1..10).map { Scheduler.planForDay(19 * 60 + 30, 21 * 60, dayAt(2026, 4, it)) }
        assertTrue("10 天应该有不止一个时刻：$times", times.distinct().size > 1)
    }

    @Test
    fun planForDay_handlesInvertedWindow() {
        // 结束早于开始时，自动退化成 start+60 分钟
        val at = Scheduler.planForDay(22 * 60, 8 * 60, dayAt(2026, 5, 1))
        val m = minuteOfDay(at)
        assertTrue("$m 应在 [1320, 1380]", m in 22 * 60..(22 * 60 + 60).coerceAtMost(23 * 60 + 59))
    }

    @Test
    fun nextAt_isStrictlyFuture() {
        val now = System.currentTimeMillis()
        val at = Scheduler.nextAt(23, 59, now)
        assertNotEquals(now, at)
        assertTrue(at > now)
    }

    @Test
    fun isInWindow_excludesLateMorningForEveningWindow() {
        val c = SchoolTime.cal()
        c.set(2026, Calendar.MARCH, 1, 11, 39, 2)
        c.set(Calendar.MILLISECOND, 0)
        val morning = c.timeInMillis
        assertFalse(Scheduler.isInWindow(19 * 60 + 30, 21 * 60, morning))
    }

    @Test
    fun isInWindow_isLeftClosedRightOpen() {
        val c = SchoolTime.cal()
        c.set(2026, Calendar.MARCH, 1, 20, 0, 0)
        c.set(Calendar.MILLISECOND, 0)
        val start = c.timeInMillis
        val end = start + 60 * 60 * 1000L
        assertTrue(Scheduler.isInWindow(20 * 60, 21 * 60, start))
        assertFalse(Scheduler.isInWindow(20 * 60, 21 * 60, end))
    }
}
