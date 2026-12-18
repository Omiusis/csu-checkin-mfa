package cn.edu.csu.checkin

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ReviewTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private fun sample() = Store(app).apply {
        autoEnabled = true
        winStartMin = 1220
        winEndMin = 1260
        serverWinStartMin = 1200
        serverWinEndMin = 1410
    }
    private fun evening() = SchoolTime.cal().apply {
        clear()
        set(2026, 11, 17, 22, 45)
    }.timeInMillis

    @Test fun windowAndDeadline() {
        assertEquals(Review.State.NONE, Review.state(true,false,1269,1260,1410))
        assertEquals(Review.State.DUE, Review.state(true,false,1270,1260,1410))
        assertEquals(Review.State.DUE, Review.state(true,false,1380,1410,1410))
        assertEquals(Review.State.CLOSED, Review.state(true,false,1410,1260,1410))
        assertEquals(Review.State.NONE, Review.state(false,false,1365,1260,1410))
        assertEquals(Review.State.NONE, Review.state(true,true,1365,1260,1410))
    }

    @Test fun deniedThenAllowedAndNextDay() {
        val s = sample()
        val now = evening()
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val shadow = shadowOf(nm)
        val prefs = app.getSharedPreferences("review_state", Context.MODE_PRIVATE)
        shadow.setNotificationsEnabled(false)
        Review.check(app,s,now)
        assertFalse(prefs.contains("posted"))
        assertEquals(0, nm.activeNotifications.size)
        shadow.setNotificationsEnabled(true)
        Review.check(app,s,now)
        assertEquals("2026-12-17", prefs.getString("posted",null))
        assertEquals(1, nm.activeNotifications.size)
        nm.cancelAll()
        Review.check(app,s,now)
        assertEquals(0, nm.activeNotifications.size)
        Review.check(app,s,now+86400000L)
        assertEquals(1, nm.activeNotifications.size)
        s.lastRunDay = "2026-12-18"
        s.lastKind = "OK"
        Review.check(app,s,now+86400000L)
        assertEquals(0, nm.activeNotifications.size)
    }

    @Test fun offlineReviewWithoutAlarmOrActivity() {
        val s = sample()
        val nm = app.getSystemService(NotificationManager::class.java)!!
        shadowOf(nm).setNotificationsEnabled(true)
        ReviewWorker.inspect(app, evening())
        assertEquals(1, nm.activeNotifications.size)
        Review.check(app, s, evening())
        assertEquals(1, nm.activeNotifications.size)
        s.autoEnabled = false
        ReviewWorker.inspect(app, evening())
        assertEquals(0, nm.activeNotifications.size)
    }

    @Test fun rebootEvidence() {
        android.provider.Settings.Global.putInt(app.contentResolver,"boot_count",8)
        Review.recordBoot(app)
        assertTrue(Review.bootStatus(app).contains("最近开机广播"))
        android.provider.Settings.Global.putInt(app.contentResolver,"boot_count",9)
        assertTrue(Review.bootStatus(app).contains("未记录"))
    }
}
