package cn.edu.csu.checkin

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 一块玻璃在某一帧的全部光学参数（像素单位）。renderer 每帧复用同一个实例，不分配。
 */
class LensParams {
    var hx = 0f; var hy = 0f; var radius = 0f
    var bezel = 0f; var thick = 0f
    var ior = 1.33f; var disp = 0f; var mag = 0f
    var sat = 1f; var spec = 0f; var caustic = 0f; var shadow = 0f
    var lightX = -0.5f; var lightY = -0.85f
    var sloshX = 0f; var sloshY = 0f
    var fogEdge = 0.3f

    /** 由材质 + 尺寸 + 强度 + 当前动态状态填好全部字段。 */
    fun set(spec: GlassSpec, density: Float, w: Int, h: Int, strength: Float, lx: Float, ly: Float, sx: Float, sy: Float) {
        hx = w / 2f; hy = h / 2f
        radius = if (spec.radiusDp > 0f) spec.radiusDp * density else 0.5f
        val k = strength.coerceIn(0.3f, 2f)
        bezel = spec.bezelDp * density
        thick = spec.thicknessDp * density * k
        ior = 1f + (spec.ior - 1f) * k
        val slosh = sqrt(sx * sx + sy * sy)
        disp = spec.dispersion * k * (1f + 2f * slosh)
        mag = spec.magnify * k
        sat = spec.saturation
        this.spec = spec.specular
        caustic = spec.caustic * k
        shadow = spec.shadowDp * density
        lightX = lx; lightY = ly
        sloshX = sx; sloshY = sy
        fogEdge = spec.fogEdge
    }
}

/**
 * 玻璃光学的纯数学部分（v1.15.0 水滴模型）。
 *
 * [lens] 与 [GlassShader.AGSL] 的 main() 逐行对应：着色器跑在 GPU 上没法单测，
 * 就用这份 Kotlin 版本在 JVM 里验证方向、数值范围，并渲染 CPU 参考图（见 GlassMathTest / UiSmokeTest）。
 * 改了一边，另一边必须同步。
 */
object GlassMath {

    // lens() 输出下标
    const val O_RX = 0; const val O_RY = 1; const val O_GX = 2; const val O_GY = 3
    const val O_BX = 4; const val O_BY = 5; const val T = 6; const val NZ = 7
    const val CAUSTIC = 8; const val SPEC = 9; const val FRESNEL = 10; const val ALPHA = 11
    const val OUT_SIZE = 12

    fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** 圆角矩形有向距离：p 以中心为原点，(hx, hy) 半宽半高；内负、边 0、外正。 */
    fun sdRoundRect(px: Float, py: Float, hx: Float, hy: Float, r: Float): Float {
        val rr = min(r, min(hx, hy))
        val qx = abs(px) - hx + rr
        val qy = abs(py) - hy + rr
        val ox = max(qx, 0f)
        val oy = max(qy, 0f)
        return min(max(qx, qy), 0f) + sqrt(ox * ox + oy * oy) - rr
    }

    /** 边缘外法线（中心差分，单位向量）。写进 out[0], out[1]。 */
    fun normal(px: Float, py: Float, hx: Float, hy: Float, r: Float, out: FloatArray) {
        var nx = sdRoundRect(px + 1f, py, hx, hy, r) - sdRoundRect(px - 1f, py, hx, hy, r)
        var ny = sdRoundRect(px, py + 1f, hx, hy, r) - sdRoundRect(px, py - 1f, hx, hy, r)
        val len = sqrt(nx * nx + ny * ny)
        if (len < 1e-5f) { nx = 0f; ny = 0f } else { nx /= len; ny /= len }
        out[0] = nx
        out[1] = ny
    }

    /** 外缘抗锯齿透明度：内部 1、外部 0，过渡 1.5px。 */
    fun edgeAlpha(d: Float): Float = 1f - smoothstep(-0.75f, 0.75f, d)

    /** 四分之一圆剖面：t=0 在边上（高度 0），t=1 进入平台（高度 1）。 */
    fun height(t: Float): Float {
        val u = 1f - t
        return sqrt(max(1f - u * u, 0f))
    }

    /**
     * 视线 (0,0,-1) 穿过法线为 N 的表面（空气→水，eta = 1/ior），落到 depth 深处的位移。
     * 结果沿 -法线（向内）——所以边缘显示的是更里面的画面，像透镜一样把内容"拉"到边上。
     */
    fun refractOffset(nx: Float, ny: Float, nz: Float, eta: Float, depth: Float, out: FloatArray, i: Int) {
        val c = -nz
        val k = 1f - eta * eta * (1f - c * c)
        val f = eta * c + sqrt(max(k, 0f))
        val rx = -f * nx
        val ry = -f * ny
        val rz = -eta - f * nz
        val s = depth / max(-rz, 0.2f)
        out[i] = rx * s
        out[i + 1] = ry * s
    }

    private fun clampLen(out: FloatArray, i: Int, lim: Float) {
        val l = sqrt(out[i] * out[i] + out[i + 1] * out[i + 1])
        if (l > lim) { out[i] *= lim / l; out[i + 1] *= lim / l }
    }

    private val tmpN = FloatArray(2)

    /** 与 AGSL main() 同一套公式，只算玻璃内部（外侧投影见 [shadow]）。非线程安全（测试/单线程用）。 */
    fun lens(px: Float, py: Float, P: LensParams, out: FloatArray) {
        val d = sdRoundRect(px, py, P.hx, P.hy, P.radius)
        normal(px, py, P.hx, P.hy, P.radius, tmpN)
        val nx = tmpN[0]
        val ny = tmpN[1]
        out[ALPHA] = edgeAlpha(d)

        val bez = P.bezel * (1f + nx * P.sloshX + ny * P.sloshY)
        val t = (-d / max(bez, 1f)).coerceIn(0f, 1f)
        val u = 1f - t
        val h = sqrt(max(1f - u * u, 0f))
        val slope = min((P.thick / max(bez, 1f)) * u / max(h, 0.05f), 8f)
        val inv = 1f / sqrt(nx * nx * slope * slope + ny * ny * slope * slope + 1f)
        val Nx = nx * slope * inv
        val Ny = ny * slope * inv
        val Nz = inv
        val depth = P.thick * (0.6f + h)

        val mx = -px * P.mag
        val my = -py * P.mag
        val lim = P.bezel * 1.5f
        refractOffset(Nx, Ny, Nz, 1f / (P.ior - P.disp), depth, out, O_RX)
        refractOffset(Nx, Ny, Nz, 1f / P.ior, depth, out, O_GX)
        refractOffset(Nx, Ny, Nz, 1f / (P.ior + P.disp), depth, out, O_BX)
        for (i in intArrayOf(O_RX, O_GX, O_BX)) {
            out[i] += mx; out[i + 1] += my
            clampLen(out, i, lim)
        }
        out[T] = t
        out[NZ] = Nz

        val band = smoothstep(0.04f, 0.22f, t) * (1f - smoothstep(0.30f, 0.70f, t))
        val away = max(-(nx * P.lightX + ny * P.lightY), 0f)
        out[CAUSTIC] = P.caustic * band * (0.25f + 0.75f * away * away)

        val lz = 0.9f
        var ll = sqrt(P.lightX * P.lightX + P.lightY * P.lightY + lz * lz)
        var hx = P.lightX / ll; var hy = P.lightY / ll; var hz = lz / ll + 1f
        var hl = sqrt(hx * hx + hy * hy + hz * hz)
        val s1 = max((Nx * hx + Ny * hy + Nz * hz) / hl, 0f).pow(96f)
        ll = sqrt(P.lightX * P.lightX + P.lightY * P.lightY + lz * lz)
        hx = -P.lightX / ll; hy = -P.lightY / ll; hz = lz / ll + 1f
        hl = sqrt(hx * hx + hy * hy + hz * hz)
        val s2 = 0.15f * max((Nx * hx + Ny * hy + Nz * hz) / hl, 0f).pow(48f)
        out[SPEC] = P.spec * (s1 + s2)
        val facing = 0.3f + 0.7f * max(nx * P.lightX + ny * P.lightY, 0f)
        out[FRESNEL] = (1f - Nz).pow(5f) * facing * 0.8f
    }

    /** 外侧投影 + 聚光亮斑（预乘）：返回 [亮斑强度, 总 alpha]。 */
    fun shadow(px: Float, py: Float, P: LensParams, out: FloatArray) {
        out[0] = 0f; out[1] = 0f
        if (P.shadow <= 0f) return
        val d = sdRoundRect(px, py, P.hx, P.hy, P.radius)
        if (edgeAlpha(d) >= 1f) return
        normal(px, py, P.hx, P.hy, P.radius, tmpN)
        val sox = -P.lightX * P.shadow * 0.45f
        val soy = -P.lightY * P.shadow * 0.45f
        val ds = sdRoundRect(px - sox, py - soy, P.hx, P.hy, P.radius)
        val sa = 0.20f * (1f - smoothstep(-P.shadow * 0.25f, P.shadow, ds))
        val face = max(-(tmpN[0] * P.lightX + tmpN[1] * P.lightY), 0f)
        val dp = sdRoundRect(px - sox * 1.25f, py - soy * 1.25f, P.hx, P.hy, P.radius)
        var spot = P.caustic * 0.55f * face * face * (1f - smoothstep(0f, P.shadow * 0.55f, abs(dp + P.shadow * 0.12f)))
        spot *= smoothstep(0f, 2f, d)
        out[0] = spot
        out[1] = spot + sa * (1f - spot)
    }

    /**
     * 光源方向（屏幕坐标，y 向下）：光源固定在屏幕右上方外侧，玻璃在屏幕上的位置不同，
     * 光照角度就不同——滚动时高光沿边缘滑动。陀螺仪倾斜再叠加一个偏移。写进 out[0..1]（单位向量）。
     */
    fun lightDir(cx: Float, cy: Float, screenW: Float, screenH: Float, tiltX: Float, tiltY: Float, out: FloatArray) {
        val lx = screenW * 0.85f - cx
        val ly = -screenH * 0.25f - cy
        val l = max(sqrt(lx * lx + ly * ly), 1f)
        var x = lx / l + tiltX * 0.8f
        var y = ly / l + tiltY * 0.8f
        val m = max(sqrt(x * x + y * y), 1e-4f)
        x /= m; y /= m
        out[0] = x
        out[1] = y
    }

    /**
     * centerCrop：位图 (bw×bh) 铺满视图 (vw×vh) 的缩放与偏移。out = [scale, dx, dy]，
     * 视图坐标 = 位图坐标 × scale + (dx, dy)。
     */
    fun centerCrop(bw: Int, bh: Int, vw: Int, vh: Int, out: FloatArray) {
        if (bw <= 0 || bh <= 0 || vw <= 0 || vh <= 0) {
            out[0] = 1f; out[1] = 0f; out[2] = 0f; return
        }
        val s = max(vw.toFloat() / bw, vh.toFloat() / bh)
        out[0] = s
        out[1] = (vw - bw * s) / 2f
        out[2] = (vh - bh * s) / 2f
    }
}
