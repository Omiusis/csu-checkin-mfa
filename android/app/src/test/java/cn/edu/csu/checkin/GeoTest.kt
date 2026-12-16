package cn.edu.csu.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

class GeoTest {

    @Test
    fun wgs84ToGcj02_matchesKnownReference() {
        // eviltransform 的经典对照点：北京 WGS84 → GCJ-02
        val p = Geo.wgs84ToGcj02(116.404, 39.915)
        assertEquals(116.41024449916938, p[0], 5e-5)
        assertEquals(39.91640428150164, p[1], 5e-5)
    }

    @Test
    fun wgs84ToGcj02_keepsOverseasPoints() {
        val p = Geo.wgs84ToGcj02(139.6917, 35.6895) // 东京
        assertEquals(139.6917, p[0], 1e-9)
        assertEquals(35.6895, p[1], 1e-9)
    }

    @Test
    fun offsetPoint_movesRoughlyTheRequestedMeters() {
        val lng = 112.9388
        val lat = 28.2282
        val p = Geo.offsetPoint(lng, lat, 100.0, 0.0)
        val dLngM = abs(p[0] - lng) * 111320.0 * cos(Math.toRadians(lat))
        assertTrue("向东应约 100m，实际 $dLngM", abs(dLngM - 100.0) < 3.0)
        assertEquals(lat, p[1], 1e-6)
    }

    @Test
    fun randomPointWithinRadius_staysInside() {
        val lng = 112.9388
        val lat = 28.2282
        repeat(300) {
            val p = Geo.randomPointWithinRadius(lng, lat, 100.0)
            val dy = (p[1] - lat) * 111320.0
            val dx = (p[0] - lng) * 111320.0 * cos(Math.toRadians(lat))
            val d = hypot(dx, dy)
            assertTrue("随机点越界：$d m", d <= 100.0 + 0.5)
        }
    }

    @Test
    fun randomPointWithinRadius_honorsSmallerRadiusAndZero() {
        val lng = 112.9388
        val lat = 28.2282
        repeat(200) {
            val p = Geo.randomPointWithinRadius(lng, lat, 30.0)
            val dy = (p[1] - lat) * 111320.0
            val dx = (p[0] - lng) * 111320.0 * cos(Math.toRadians(lat))
            assertTrue(hypot(dx, dy) <= 30.0 + 0.5)
        }
        val fixed = Geo.randomPointWithinRadius(lng, lat, 0.0)
        assertEquals(lng, fixed[0], 1e-12)
        assertEquals(lat, fixed[1], 1e-12)
    }

    @Test
    fun toGcj02_passesThroughForGcj02() {
        val p = Geo.toGcj02(112.9, 28.2, "gcj02")
        assertEquals(112.9, p[0], 1e-12)
        assertEquals(28.2, p[1], 1e-12)
    }
}
