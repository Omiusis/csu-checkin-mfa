package cn.edu.csu.checkin

import android.app.Application
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DriftRadiusPersistenceTest {

    @Test
    fun editingDriftRadiusPersistsWithoutClickingAnotherButton() {
        val app: Application = RuntimeEnvironment.getApplication()
        Store(app).driftRadiusM = 100.0

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val field = controller.get().findViewById<EditText>(R.id.etDriftRadius)
        field.setText("250")

        // 输入后立即写入，不依赖“立即打卡/保存”按钮。
        assertEquals(250.0, Store(app).driftRadiusM, 0.01)
        controller.pause().destroy()
        assertEquals(250.0, Store(app).driftRadiusM, 0.01)
    }
}
