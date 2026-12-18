package cn.edu.csu.checkin

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class OutcomeTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val nm get() = app.getSystemService(NotificationManager::class.java)!!
    private val ok = CheckinFlow.Result(CheckinFlow.Kind.OK, "", "成功", "完成")
    private val failed = CheckinFlow.Result(CheckinFlow.Kind.FAILED, "E-API-01", "服务端拒绝", "异常")
    private fun publish(s: Store, result: CheckinFlow.Result, time: Long): String {
        shadowOf(nm).setNotificationsEnabled(true)
        s.recordOutcome(result, time)
        Notify.show(app, result, s)
        return nm.activeNotifications.single().notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    }

    @Test fun successErrorThenAlready() {
        val s = Store(app)
        val at = SchoolTime.atMinute(System.currentTimeMillis(), 1237)
        assertEquals("今日已打卡", publish(s, ok, at))
        assertEquals("今日已有成功记录，请核对", publish(s, failed, at + 1))
        assertTrue(Store(app).lastOkToday)
        assertTrue(s.lastResult.contains("E-API-01"))
        assertEquals("今日已有成功记录", CsuWidget.state(app).status)
        assertEquals("今日已打卡", publish(s, ok.copy(kind = CheckinFlow.Kind.ALREADY), at + 60000))
        assertTrue(s.successSummary().startsWith("20:37"))
        assertFalse(s.conflictToday)
        assertEquals("今日已打卡", CsuWidget.state(app).status)
    }

    @Test fun firstConflictAndNewDayCanAlert() {
        val s = Store(app)
        val now = System.currentTimeMillis()
        fun muted() = nm.activeNotifications.single().notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0
        publish(s, failed, now - 86400000L)
        publish(s, failed, now)
        assertFalse(muted())
        publish(s, failed, now)
        assertTrue(muted())
        publish(s, ok, now)
        publish(s, failed, now)
        assertEquals(Notify.CHANNEL_ALERT, nm.activeNotifications.single().notification.channelId)
        assertFalse(muted())
        publish(s, failed, now)
        assertTrue(muted())
    }

    @Test fun beijingMidnightAcrossZones() {
        val original = java.util.TimeZone.getDefault()
        try {
            for (zone in listOf("UTC", "Asia/Shanghai", "America/New_York")) {
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(zone))
                assertEquals(zone, java.util.TimeZone.getDefault().id)
                println("Default zone=${java.util.TimeZone.getDefault().id}")
                val boundary = java.time.Instant.parse("2026-12-18T16:00:00Z").toEpochMilli()
                val s = Store(app)
                s.recordOutcome(ok, boundary - 1)
                assertEquals("2026-12-18", s.lastRunDay)
                s.recordOutcome(failed, boundary)
                assertEquals("2026-12-19", s.lastRunDay)
                assertTrue(s.okOn("2026-12-18"))
                assertFalse(s.okOn("2026-12-19"))
            }
        } finally { java.util.TimeZone.setDefault(original) }
    }

    @Test fun errorThenSuccess() {
        val s = Store(app)
        val now = System.currentTimeMillis()
        assertTrue(publish(s, failed, now).contains("E-API-01"))
        assertEquals("今日已打卡", publish(s, ok, now))
        assertFalse(s.conflictToday)
    }

    @Test fun legacyAndMidnight() {
        val s = Store(app)
        val now = System.currentTimeMillis()
        s.lastRunAt = now
        s.lastRunDay = dayKey(now)
        s.lastKind = "ALREADY"
        s.recordOutcome(failed, now)
        assertTrue(s.lastOkToday)
        s.recordOutcome(failed, now + 86400000L)
        assertTrue(s.okOn(dayKey(now)))
        assertFalse(s.okOn(dayKey(now + 86400000L)))
        s.recordOutcome(failed, now + 7 * 86400000L)
        assertFalse(s.okOn(dayKey(now)))
    }

    @Test fun simultaneousWriters() {
        val a = Store(app)
        val b = Store(app)
        val now = System.currentTimeMillis()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val jobs = listOf(pool.submit { a.recordOutcome(ok, now) }, pool.submit { b.recordOutcome(failed, now) })
            jobs.forEach { it.get() }
            assertTrue(Store(app).lastOkToday)
            assertEquals(a.lastKind == "FAILED", b.lastResult.contains("E-API-01"))
        } finally { pool.shutdownNow() }
    }
}
