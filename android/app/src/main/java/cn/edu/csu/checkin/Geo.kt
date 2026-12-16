package cn.edu.csu.checkin

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 坐标工具：GCJ-02 转换、随机抖动点、三点探测估算判定中心（对齐仓库 coordinates.py）。
 *
 * 判定中心的意义：服务端用"到楼栋中心点距离 ≤ fwMi"判范围，而用户只知道一个大概坐标，
 * 用它当圆心可能在边缘；三点探测用接口返回的 pcMi 反解出真正的圆心，之后在 100 m 内
 * 随机取点既能稳定通过，又不至于每次打卡坐标完全相同。
 */
object Geo {

    private const val PI = Math.PI
    private const val A = 6378245.0
    private const val EE = 0.006693421622965943
    const val RANDOM_POINT_RADIUS_M = 100.0
    private const val EARTH_RADIUS_M = 6_371_000.0
    private const val PROBE_OFFSET_M = 120.0
    private const val MAX_RESIDUAL_M = 10.0

    private fun outOfChina(lng: Double, lat: Double): Boolean =
        !(lng in 72.004..137.8347 && lat in 0.8293..55.8271)

    private fun transformLat(lng: Double, lat: Double): Double {
        var ret = 2.0 * lng - 100.0 + 3.0 * lat + 0.2 * lat * lat + 0.1 * lng * lat + 0.2 * sqrt(abs(lng))
        ret += (20.0 * sin(6.0 * lng * PI) + 20.0 * sin(2.0 * lng * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(lat * PI) + 40.0 * sin(lat / 3.0 * PI)) * 2.0 / 3.0
        ret += (160.0 * sin(lat / 12.0 * PI) + 320.0 * sin(lat * PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun transformLng(lng: Double, lat: Double): Double {
        var ret = 300.0 + lng + 2.0 * lat + 0.1 * lng * lng + 0.1 * lng * lat + 0.1 * sqrt(abs(lng))
        ret += (20.0 * sin(6.0 * lng * PI) + 20.0 * sin(2.0 * lng * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(lng * PI) + 40.0 * sin(lng / 3.0 * PI)) * 2.0 / 3.0
        ret += (150.0 * sin(lng / 12.0 * PI) + 300.0 * sin(lng / 30.0 * PI)) * 2.0 / 3.0
        return ret
    }

    fun wgs84ToGcj02(lng: Double, lat: Double): DoubleArray {
        if (outOfChina(lng, lat)) return doubleArrayOf(lng, lat)
        var dLat = transformLat(lng - 105.0, lat - 35.0)
        var dLng = transformLng(lng - 105.0, lat - 35.0)
        val radLat = lat / 180.0 * PI
        var magic = sin(radLat)
        magic = 1 - EE * magic * magic
        val sqrtMagic = sqrt(magic)
        dLat = (dLat * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI)
        dLng = (dLng * 180.0) / (A / sqrtMagic * cos(radLat) * PI)
        return doubleArrayOf(lng + dLng, lat + dLat)
    }

    fun bd09ToGcj02(lng: Double, lat: Double): DoubleArray {
        val xPi = PI * 3000.0 / 180.0
        val x = lng - 0.0065
        val y = lat - 0.006
        val z = sqrt(x * x + y * y) - 0.00002 * sin(y * xPi)
        val theta = atan2(y, x) - 0.000003 * cos(x * xPi)
        return doubleArrayOf(z * cos(theta), z * sin(theta))
    }

    /** coord: gcj02 / wgs84 / bd09 → GCJ-02。 */
    fun toGcj02(lng: Double, lat: Double, coord: String): DoubleArray = when (coord.lowercase()) {
        "wgs84" -> wgs84ToGcj02(lng, lat)
        "bd09" -> bd09ToGcj02(lng, lat)
        else -> doubleArrayOf(lng, lat)
    }

    fun offsetPoint(lng: Double, lat: Double, eastM: Double, northM: Double): DoubleArray {
        val metersPerDegreeLng = EARTH_RADIUS_M * cos(Math.toRadians(lat))
        require(abs(metersPerDegreeLng) >= 1e-12) { "纬度过于接近极点" }
        return doubleArrayOf(
            lng + Math.toDegrees(eastM / metersPerDegreeLng),
            lat + Math.toDegrees(northM / EARTH_RADIUS_M)
        )
    }

    private fun localPoint(lng: Double, lat: Double, originLng: Double, originLat: Double): DoubleArray {
        val latRad = Math.toRadians(originLat)
        return doubleArrayOf(
            Math.toRadians(lng - originLng) * EARTH_RADIUS_M * cos(latRad),
            Math.toRadians(lat - originLat) * EARTH_RADIUS_M
        )
    }

    private fun fitCenter(points: List<DoubleArray>, distances: List<Double>): DoubleArray? {
        val x1 = points[0][0]
        val y1 = points[0][1]
        val d1 = distances[0]
        val rows = ArrayList<DoubleArray>()
        for (i in 1 until points.size) {
            val xi = points[i][0]
            val yi = points[i][1]
            val di = distances[i]
            rows.add(
                doubleArrayOf(
                    2 * (xi - x1),
                    2 * (yi - y1),
                    d1 * d1 - di * di + xi * xi + yi * yi - x1 * x1 - y1 * y1
                )
            )
        }
        if (rows.size < 2) return null
        val a1 = rows[0][0]; val b1 = rows[0][1]; val c1 = rows[0][2]
        val a2 = rows[1][0]; val b2 = rows[1][1]; val c2 = rows[1][2]
        val det = a1 * b2 - a2 * b1
        if (abs(det) < 1e-9) return null
        return doubleArrayOf((c1 * b2 - c2 * b1) / det, (a1 * c2 - a2 * c1) / det)
    }

    /**
     * 三点探测估算判定中心，返回 GCJ-02 坐标。
     * @param probe (lng, lat) -> check_range 响应里的 pcMi；异常时抛 LoginException 由调用方处理。
     */
    fun estimateCenter(
        lng: Double,
        lat: Double,
        probe: (Double, Double) -> Double?
    ): DoubleArray {
        val offsets = listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(PROBE_OFFSET_M, 0.0), doubleArrayOf(0.0, PROBE_OFFSET_M))
        val points = ArrayList<DoubleArray>()
        val distances = ArrayList<Double>()
        for (o in offsets) {
            val p = offsetPoint(lng, lat, o[0], o[1])
            val d = probe(p[0], p[1]) ?: throw Cas.LoginException("中心探测未返回有效 pcMi（可能不在打卡时段内）")
            points.add(localPoint(p[0], p[1], lng, lat))
            distances.add(d)
        }
        val center = fitCenter(points, distances) ?: throw Cas.LoginException("中心探测点几何退化，无法估算")
        val residuals = points.indices.map { i ->
            hypot(points[i][0] - center[0], points[i][1] - center[1]) - distances[i]
        }
        val worst = residuals.maxOf { abs(it) }
        if (worst > MAX_RESIDUAL_M) throw Cas.LoginException("中心探测残差过大（最大 ${"%.1f".format(worst)} 米）")
        return offsetPoint(lng, lat, center[0], center[1])
    }

    /** 圆心周围半径内均匀随机点（GCJ-02）。 */
    fun randomPointWithinRadius(lng: Double, lat: Double, radiusM: Double = RANDOM_POINT_RADIUS_M): DoubleArray {
        require(radiusM >= 0) { "随机点半径不能为负" }
        val distance = sqrt(Random.nextDouble()) * radiusM
        val bearing = Random.nextDouble() * 2.0 * PI
        val metersPerDegreeLat = 111320.0
        val metersPerDegreeLng = metersPerDegreeLat * cos(Math.toRadians(lat))
        require(abs(metersPerDegreeLng) >= 1e-12) { "纬度过于接近极点" }
        return doubleArrayOf(
            lng + distance * cos(bearing) / metersPerDegreeLng,
            lat + distance * sin(bearing) / metersPerDegreeLat
        )
    }
}
