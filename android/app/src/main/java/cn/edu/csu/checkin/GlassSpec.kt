package cn.edu.csu.checkin

/**
 * 三档玻璃：
 *  - [T3] Android 13+：RenderNode 实时录制背后内容 → 轻 GPU 模糊 → AGSL"水滴"透镜
 *         （厚度剖面 + 斯涅尔折射 + 分光色散 + 菲涅尔 + 移动高光 + 焦散 + 投影亮斑）；
 *  - [T2] Android 12 或 T3 着色器失败：RenderNode + GPU 模糊 + 饱和度，叠加随光源移动的高光；
 *  - [T1] Android 8–11 或软件画布：预先模糊好的背景小图按位置贴入（零分配），叠加雾面与移动高光。
 */
enum class GlassTier(val label: String) {
    T3("T3 实时折射"),
    T2("T2 实时模糊"),
    T1("T1 静态磨砂"),
}

/**
 * 一块"水滴玻璃"的材质参数。尺寸类字段都是 dp，绘制时按 density 换算。
 *
 * 光学模型（v1.15.0）：玻璃是一块有厚度的水，边缘像四分之一圆一样鼓起（宽 [bezelDp]、高 [thicknessDp]），
 * 中间平。视线垂直穿过表面，按折射率 [ior] 弯折，再落到背后的画面上取样；红/绿/蓝三色各用
 * `ior ∓ dispersion` 折一次，边缘就出现彩边。
 */
data class GlassSpec(
    val radiusDp: Float,
    /** GPU 预模糊（水是清的，所以比 v1.14 小很多）。T1/T2 也用它。 */
    val blurDp: Float,
    /** 边缘鼓起的宽度：折射、色散、焦散都发生在这一圈。 */
    val bezelDp: Float,
    /** 水滴厚度：越厚，边缘弯得越狠。 */
    val thicknessDp: Float,
    val ior: Float,
    /** 三色折射率差（真水约 0.008，这里放大以便肉眼可见）。 */
    val dispersion: Float,
    /** 整体放大（中心也有一点"透镜"感）。 */
    val magnify: Float,
    /** 雾面颜色（浅/深）：中心按 alpha 混入，边缘只混 [fogEdge] 倍——中间保字、边缘清透。 */
    val fogLight: Int,
    val fogDark: Int,
    val fogEdge: Float,
    val saturation: Float,
    val specular: Float,
    val caustic: Float,
    /** 外侧投影（含聚光亮斑）的范围；0 = 不画（顶栏贴着屏幕边，没有外侧）。 */
    val shadowDp: Float,
    /** 顶栏/底栏：除了背景，还要透出滚动经过的卡片。 */
    val seesContent: Boolean,
) {
    companion object {
        val TOP_BAR = GlassSpec(
            radiusDp = 0f, blurDp = 12f, bezelDp = 0f, thicknessDp = 0f, ior = 1f,
            dispersion = 0f, magnify = 0f,
            fogLight = 0x47FFFFFF, fogDark = 0x57140C0E, fogEdge = 1f,
            saturation = 1.12f, specular = 0f, caustic = 0f, shadowDp = 0f,
            seesContent = true,
        )

        /** 普通卡片只保留窄幅折射，边缘雾面与正文区接近。 */
        val CARD = GlassSpec(
            radiusDp = 24f, blurDp = 10f, bezelDp = 9f, thicknessDp = 5f, ior = 1.24f,
            dispersion = 0.008f, magnify = 0.006f,
            fogLight = 0x59FFFFFF, fogDark = 0x85000000.toInt(), fogEdge = 0.86f,
            saturation = 1.14f, specular = 0.12f, caustic = 0.045f, shadowDp = 7f,
            seesContent = false,
        )

        /** 底栏：最像一滴水——厚、弯得狠、彩边最明显。 */
        val BOTTOM_BAR = GlassSpec(
            radiusDp = 28f, blurDp = 7f, bezelDp = 22f, thicknessDp = 20f, ior = 1.42f,
            dispersion = 0.04f, magnify = 0.04f,
            fogLight = 0x4DFFFFFF, fogDark = 0x66140C0E, fogEdge = 0.25f,
            saturation = 1.6f, specular = 0.9f, caustic = 0.85f, shadowDp = 16f,
            seesContent = true,
        )
    }
}

/**
 * AGSL 水滴透镜。与 [GlassMath.lens] 逐行对应，改一边必须同步另一边。
 *
 * 输入 `content` 已是轻度模糊后的背后画面；视图原点在 `uOffset`。
 * 输出为预乘 alpha：视图内是玻璃，视图外（若 uShadow > 0）是投影 + 聚光亮斑。
 */
object GlassShader {
    const val AGSL = """
uniform shader content;
uniform float2 uOffset;
uniform float2 uSize;
uniform float uRadius;
uniform float uBezel;
uniform float uThick;
uniform float uIor;
uniform float uDisp;
uniform float uMag;
uniform float uSat;
uniform float uSpec;
uniform float uCaustic;
uniform float uShadow;
uniform float2 uLight;
uniform float2 uSlosh;
uniform float4 uFog;
uniform float uFogEdge;

float sdRound(float2 p, float2 b, float r) {
    float rr = min(r, min(b.x, b.y));
    float2 q = abs(p) - b + rr;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - rr;
}

float2 refrOffset(float3 N, float eta, float depth) {
    float c = -N.z;
    float k = 1.0 - eta * eta * (1.0 - c * c);
    float f = eta * c + sqrt(max(k, 0.0));
    float3 R = float3(0.0, 0.0, -eta) - f * N;
    return R.xy / max(-R.z, 0.2) * depth;
}

half4 main(float2 coord) {
    float2 b = uSize * 0.5;
    float2 p = coord - uOffset - b;
    float d = sdRound(p, b, uRadius);
    float gx = sdRound(p + float2(1.0, 0.0), b, uRadius) - sdRound(p - float2(1.0, 0.0), b, uRadius);
    float gy = sdRound(p + float2(0.0, 1.0), b, uRadius) - sdRound(p - float2(0.0, 1.0), b, uRadius);
    float2 n = float2(gx, gy);
    float nl = length(n);
    n = nl > 0.00001 ? n / nl : float2(0.0, 0.0);
    float2 Ld = uLight;

    // ---------- 视图外：投影 + 聚光亮斑 ----------
    float a = 1.0 - smoothstep(-0.75, 0.75, d);
    half4 outside = half4(0.0);
    if (uShadow > 0.0 && a < 1.0) {
        float2 so = -Ld * uShadow * 0.45;
        float ds = sdRound(p - so, b, uRadius);
        float sa = 0.20 * (1.0 - smoothstep(-uShadow * 0.25, uShadow, ds));
        float face = max(dot(n, -Ld), 0.0);
        float dp = sdRound(p - so * 1.25, b, uRadius);
        float spot = uCaustic * 0.55 * face * face * (1.0 - smoothstep(0.0, uShadow * 0.55, abs(dp + uShadow * 0.12)));
        spot *= smoothstep(0.0, 2.0, d);
        float oa = spot + sa * (1.0 - spot);
        outside = half4(half3(spot * 0.98, spot * 0.96, spot * 0.90), oa);
    }
    if (a <= 0.0) { return outside; }

    // ---------- 厚度剖面（惯性让一侧更厚） ----------
    float bez = uBezel * (1.0 + dot(n, uSlosh));
    float t = clamp(-d / max(bez, 1.0), 0.0, 1.0);
    float u = 1.0 - t;
    float h = sqrt(max(1.0 - u * u, 0.0));
    float slope = min((uThick / max(bez, 1.0)) * u / max(h, 0.05), 8.0);
    float3 N = normalize(float3(n * slope, 1.0));
    float depth = uThick * (0.6 + h);

    // ---------- 三色折射 ----------
    float2 mag = -p * uMag;
    float lim = uBezel * 1.5;
    float2 oR = refrOffset(N, 1.0 / (uIor - uDisp), depth) + mag;
    float2 oG = refrOffset(N, 1.0 / uIor, depth) + mag;
    float2 oB = refrOffset(N, 1.0 / (uIor + uDisp), depth) + mag;
    oR = length(oR) > lim ? normalize(oR) * lim : oR;
    oG = length(oG) > lim ? normalize(oG) * lim : oG;
    oB = length(oB) > lim ? normalize(oB) * lim : oB;
    half3 c = half3(content.eval(coord + oR).r, content.eval(coord + oG).g, content.eval(coord + oB).b);

    half l = dot(c, half3(0.2126, 0.7152, 0.0722));
    c = mix(half3(l), c, half(uSat));

    // ---------- 雾面：中心重、边缘清 ----------
    float fogA = uFog.a * mix(uFogEdge, 1.0, smoothstep(0.0, 1.0, t));
    c = mix(c, half3(uFog.rgb), half(fogA));

    // ---------- 焦散：背光一侧边缘内的亮弧 ----------
    float band = smoothstep(0.04, 0.22, t) * (1.0 - smoothstep(0.30, 0.70, t));
    float away = max(dot(n, -Ld), 0.0);
    float ca = uCaustic * band * (0.25 + 0.75 * away * away);
    c = c * half(1.0 + 0.30 * ca) + half3(0.06, 0.05, 0.03) * half(ca);

    // ---------- 菲涅尔 + 高光（光源随位置/陀螺仪移动） ----------
    float3 L = normalize(float3(Ld, 0.9));
    float3 H = normalize(L + float3(0.0, 0.0, 1.0));
    float s1 = pow(max(dot(N, H), 0.0), 96.0);
    float3 L2 = normalize(float3(-Ld, 0.9));
    float3 H2 = normalize(L2 + float3(0.0, 0.0, 1.0));
    float s2 = 0.15 * pow(max(dot(N, H2), 0.0), 48.0);
    float fr = pow(1.0 - N.z, 5.0);
    float facing = 0.3 + 0.7 * max(dot(n, Ld), 0.0);
    c = mix(c, min(c + half3(0.35), half3(1.0)), half(fr * facing * 0.8));
    c += (half3(1.0) - c) * half(min(uSpec * (s1 + s2), 1.0));

    c = clamp(c, 0.0, 1.0);
    half4 glass = half4(c * half(a), half(a));
    return glass + outside * half(1.0 - a);
}
"""
}
