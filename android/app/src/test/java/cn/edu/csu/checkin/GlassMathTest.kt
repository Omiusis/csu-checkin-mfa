package cn.edu.csu.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * v1.15.0 水滴光学的纯数学自检（与 AGSL 同一套公式，见 GlassMath.lens）。
 */
class GlassMathTest {

    private val d = 3f
    private val w = 900
    private val h = 420

    private fun params(spec: GlassSpec = GlassSpec.CARD, k: Float = 1f, lx: Float = 0.5f, ly: Float = -0.85f, sy: Float = 0f) =
        LensParams().apply { set(spec, d, w, h, k, lx, ly, 0f, sy) }

    private fun lensAt(px: Float, py: Float, p: LensParams): FloatArray {
        val o = FloatArray(GlassMath.OUT_SIZE)
        GlassMath.lens(px, py, p, o)
        return o
    }

    @Test fun sdfSigns() {
        assertTrue(GlassMath.sdRoundRect(0f, 0f, 100f, 50f, 20f) < 0f)
        assertEquals(0f, GlassMath.sdRoundRect(100f, 0f, 100f, 50f, 20f), 0.01f)
        assertTrue(GlassMath.sdRoundRect(130f, 0f, 100f, 50f, 20f) > 0f)
    }

    @Test fun normalPointsOutward() {
        val n = FloatArray(2)
        GlassMath.normal(95f, 0f, 100f, 50f, 20f, n)
        assertTrue(n[0] > 0.9f)
        GlassMath.normal(0f, -48f, 100f, 50f, 20f, n)
        assertTrue(n[1] < -0.9f)
    }

    @Test fun centerIsCalmRimBends() {
        val p = params()
        val c = lensAt(0f, 0f, p)
        val cOff = hypot(c[GlassMath.O_GX], c[GlassMath.O_GY])
        val r = lensAt(p.hx - 4f * d, 0f, p)
        val rOff = hypot(r[GlassMath.O_GX], r[GlassMath.O_GY])
        assertTrue("中心位移应很小：$cOff", cOff < 2f * d)
        assertTrue("边缘位移应明显大于中心：rim=$rOff center=$cOff", rOff > cOff * 2f && rOff > 2f)
        assertTrue("边缘位移有上限", rOff <= 1.5f * p.bezel + 0.01f)
    }

    @Test fun dispersionVisibleOnlyAtRim() {
        val p = params(GlassSpec.BOTTOM_BAR)
        val r = lensAt(p.hx - 3f * d, 0f, p)
        val spread = hypot(r[GlassMath.O_BX] - r[GlassMath.O_RX], r[GlassMath.O_BY] - r[GlassMath.O_RY])
        assertTrue("边缘彩边应 ≥1px：$spread", spread >= 1f)
        assertTrue("彩边不超过 8px：$spread", spread <= 8f)
        val c = lensAt(0f, 0f, p)
        val cs = hypot(c[GlassMath.O_BX] - c[GlassMath.O_RX], c[GlassMath.O_BY] - c[GlassMath.O_RY])
        assertTrue("中心几乎无色散：$cs", cs < 0.6f)
    }

    @Test fun noNaNAcrossStrengthAndSlosh() {
        for (spec in listOf(GlassSpec.CARD, GlassSpec.TOP_BAR, GlassSpec.BOTTOM_BAR)) {
            for (k in floatArrayOf(0.3f, 1f, 2f)) for (s in floatArrayOf(-0.45f, 0f, 0.45f)) {
                val p = params(spec, k, sy = s)
                val o = FloatArray(GlassMath.OUT_SIZE)
                val sh = FloatArray(2)
                var y = -p.hy - 30f
                while (y <= p.hy + 30f) {
                    var x = -p.hx - 30f
                    while (x <= p.hx + 30f) {
                        GlassMath.lens(x, y, p, o)
                        GlassMath.shadow(x, y, p, sh)
                        for (v in o) assertTrue("NaN/Inf at $x,$y", v.isFinite())
                        assertTrue(o[GlassMath.ALPHA] in 0f..1f)
                        assertTrue(sh[0].isFinite() && sh[1].isFinite() && sh[1] >= 0f)
                        x += 7f
                    }
                    y += 7f
                }
            }
        }
    }

    @Test fun specularFollowsLight() {
        val p = params(GlassSpec.BOTTOM_BAR, lx = 0.5f, ly = -0.85f)
        // 高光峰值落在边缘斜面某处：沿竖直中线分别取上/下半边的最大值比较
        var near = 0f; var far = 0f
        var y = 0.5f
        while (y < p.hy) {
            near = maxOf(near, lensAt(0f, -y, p)[GlassMath.SPEC])
            far = maxOf(far, lensAt(0f, y, p)[GlassMath.SPEC])
            y += 0.5f
        }
        assertTrue("朝光一侧高光更强：near=$near far=$far", near > far)
    }

    @Test fun lightDirIsUnitAndMovesWithScroll() {
        val a = FloatArray(2); val b = FloatArray(2)
        GlassMath.lightDir(540f, 300f, 1080f, 2400f, 0f, 0f, a)
        GlassMath.lightDir(540f, 1800f, 1080f, 2400f, 0f, 0f, b)
        assertEquals(1f, hypot(a[0], a[1]), 0.02f)
        assertTrue("滚动位置不同，光照角度应不同", abs(a[0] - b[0]) + abs(a[1] - b[1]) > 0.05f)
    }

    @Test fun sloshSpringOvershootsThenSettles() {
        GlassMotion.resetForTest()
        GlassMotion.applyScroll(-120, d)
        var maxAbs = 0f
        var crossed = false
        var prev = 0f
        repeat(240) {
            GlassMotion.step(1f / 60f)
            val s = GlassMotion.sloshY
            maxAbs = maxOf(maxAbs, abs(s))
            if (prev != 0f && s * prev < 0f) crossed = true
            prev = s
        }
        assertTrue("应有形变：$maxAbs", maxAbs > 0.02f)
        assertTrue("形变不超过 0.45：$maxAbs", maxAbs <= 0.451f)
        assertTrue("应有回弹（过零）", crossed)
        assertTrue("4 秒后应静止：${GlassMotion.sloshY}", abs(GlassMotion.sloshY) < 0.01f)
        GlassMotion.resetForTest()
    }

    @Test fun shadowSitsAwayFromLight() {
        val p = params(lx = 0.5f, ly = -0.85f)
        val sh = FloatArray(2)
        GlassMath.shadow(0f, p.hy + 6f * d, p, sh)
        val below = sh[1]
        GlassMath.shadow(0f, -p.hy - 6f * d, p, sh)
        val above = sh[1]
        assertTrue("阴影在背光一侧：below=$below above=$above", below > above)
    }

    @Test fun edgeAlphaMonotonic() {
        assertEquals(1f, GlassMath.edgeAlpha(-2f), 1e-4f)
        assertEquals(0f, GlassMath.edgeAlpha(2f), 1e-4f)
        assertTrue(GlassMath.edgeAlpha(-0.3f) > GlassMath.edgeAlpha(0.3f))
    }

    @Test fun centerCropRoundTrip() {
        val o = FloatArray(3)
        GlassMath.centerCrop(720, 1600, 1080, 2400, o)
        assertEquals(1.5f, o[0], 1e-3f)
        assertTrue(abs(o[1]) < 0.5f && abs(o[2]) < 0.5f)
    }
}
