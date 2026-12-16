package cn.edu.csu.checkin

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SchedulerWindowTest {

    private fun at(hour: Int, minute: Int): Long {
        val c = SchoolTime.cal()
        c.set(2026, Calendar.MARCH, 1, hour, minute, 2)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    @Test
    fun effectiveWindow_intersectsUserWindowAndLearnedServerWindow() {
        val app: Application = RuntimeEnvironment.getApplication()
        val store = Store(app)
        store.winStartMin = 19 * 60 + 30
        store.winEndMin = 21 * 60
        store.serverWinStartMin = 20 * 60
        store.serverWinEndMin = 23 * 60 + 30

        assertFalse(Scheduler.isInWindow(store, at(11, 39)))
        assertFalse(Scheduler.isInWindow(store, at(19, 45)))
        assertTrue(Scheduler.isInWindow(store, at(20, 5)))
        assertFalse(Scheduler.isInWindow(store, at(21, 5)))
    }
}
