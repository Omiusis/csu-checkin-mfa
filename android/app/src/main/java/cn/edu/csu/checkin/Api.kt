package cn.edu.csu.checkin

import org.json.JSONObject
import java.io.IOException

data class DkbcInfo(
    val dkbc: String,
    val dksjfw: String,
    val kdk: Boolean,
    val sfydk: Boolean,
    val message: String
)

data class RangeInfo(
    val canDk: Boolean?,
    val pcMi: Double?,
    val fwMi: Double?,
    val yxMc: String
)

/** 服务端明确返回了错误（带业务 code / requestId），与网络异常区分开。 */
class ApiException(
    val apiCode: Int,
    val apiMessage: String,
    val requestId: String,
    val httpCode: Int
) : IOException(
    buildString {
        append("服务端错误")
        if (apiCode != 0) append(" code=").append(apiCode)
        if (httpCode != 0 && httpCode != apiCode) append(" HTTP=").append(httpCode)
        if (requestId.isNotBlank()) append(" requestId=").append(requestId)
        if (apiMessage.isNotBlank()) append("：").append(apiMessage)
    }
)

/** 智慧学工打卡接口（请求体经 DES 加密，与仓库 api.py 一致）。 */
class Api(private val session: Session, private val ua: String = Http.UA) {

    private val jar = CookieJar() // 业务接口不需要 CAS cookie，传空 jar
    private val keys: List<String> = listOf(session.casual, session.userToken)
        .filter { it.isNotBlank() }
        .distinct()
    private var keyIdx = 0
    private var keyLocked = false

    /** 本次运行实际使用的 DES 密钥来源，供日志/排查。 */
    val keySource: String
        get() = when {
            keys.isEmpty() -> "无"
            keyLocked -> if (keyIdx == 0) "casual" else "userToken"
            else -> "casual(未确认)"
        }

    private fun postOnce(path: String, payload: JSONObject, key: String): JSONObject {
        val url = Cas.BASE_URL + "/qxj/qxj-padkglxx/" + path
        val body = Crypto.desEncrypt(payload.toString(), key).toByteArray(Charsets.UTF_8)
        val r = Http.request(
            "POST", url, jar,
            mapOf(
                "Authorization" to session.token,
                "token" to session.token,
                "AppCode" to "znzhxgpt",
                "Content-Type" to "application/json;charset=UTF-8",
                "Origin" to "https://zhxg.csu.edu.cn",
                "Referer" to "https://zhxg.csu.edu.cn/znzhxgpt_h5/",
                "deviceType" to "4"
            ),
            body, ua
        )
        return try {
            JSONObject(r.body).also { if (it.optInt("__http", 0) == 0) it.put("__http", r.code) }
        } catch (e: Exception) {
            JSONObject()
                .put("code", r.code)
                .put("__http", r.code)
                .put("__nonJson", true)
                .put("message", "接口返回非 JSON（HTTP ${r.code}，${r.body.length} 字节）")
        }
    }

    /**
     * 先按 H5 的口径用 casual 加密；若服务端报 400/401/403/500（典型是解不开密文），
     * 再换 JWT 里的 userToken 试一次，成功后就锁定该密钥，避免每轮反复试错。
     */
    private fun post(path: String, payload: JSONObject): JSONObject {
        val firstKey = keys.getOrElse(keyIdx) { "" }
        var o = postOnce(path, payload, firstKey)
        if (keyFailure(o) && !keyLocked && keys.size >= 2) {
            val other = (keyIdx + 1) % keys.size
            val second = postOnce(path, payload, keys[other])
            if (!keyFailure(second)) {
                keyIdx = other
                keyLocked = true
                o = second
            }
        } else if (!keyFailure(o)) {
            keyLocked = true
        }
        val code = codeOf(o)
        if (code != null && code != 200) {
            throw ApiException(
                apiCode = code,
                apiMessage = o.optString("message", o.optString("msg", "")),
                requestId = o.optString("requestId", o.optString("requestid", "")),
                httpCode = o.optInt("__http", 0)
            )
        }
        if (code == null) {
            val http = o.optInt("__http", 0)
            throw ApiException(
                apiCode = 0,
                apiMessage = o.optString("message", "响应里没有 code 字段"),
                requestId = o.optString("requestId", ""),
                httpCode = http
            )
        }
        return o
    }

    private fun codeOf(o: JSONObject): Int? {
        if (!o.has("code")) return null
        return when (val v = o.opt("code")) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull()
            else -> null
        }
    }

    private fun keyFailure(o: JSONObject): Boolean {
        val c = codeOf(o) ?: -1
        return c == 400 || c == 401 || c == 403 || c == 500
    }

    private fun truthy(v: Any?): Boolean = when (v) {
        null -> false
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> v.equals("true", true) || v == "1"
        else -> true
    }

    fun queryDkbc(dklb: String): DkbcInfo {
        val params = JSONObject().put("paramsData", JSONObject().put("dklb", dklb))
        val resp = post("queryKqDkbc", params)
        val data = resp.optJSONObject("data") ?: JSONObject()
        return DkbcInfo(
            dkbc = data.optString("dkbc", ""),
            dksjfw = data.optString("dksjfw", ""),
            kdk = truthy(data.opt("kdk")),
            sfydk = truthy(data.opt("sfydk")),
            message = resp.optString("message", "")
        )
    }

    fun checkRange(lng: Double, lat: Double, dklb: String): Pair<Boolean, RangeInfo> {
        val params = JSONObject().put(
            "paramsData",
            JSONObject().put("jd", lng).put("wd", lat).put("dklb", dklb)
        )
        val resp = post("jcqqwzsjsfndk", params)
        val data = resp.optJSONObject("data")
        val info = RangeInfo(
            canDk = data?.opt("canDk")?.let { truthy(it) },
            pcMi = data?.optDouble("pcMi", Double.NaN)?.takeIf { !it.isNaN() },
            fwMi = data?.optDouble("fwMi", Double.NaN)?.takeIf { !it.isNaN() },
            yxMc = data?.optString("yxMc", "") ?: ""
        )
        return true to info
    }

    fun submit(lng: Double, lat: Double, dkbc: String, dkdz: String): Pair<Boolean, String> {
        val params = JSONObject()
            .put("jd", lng)
            .put("wd", lat)
            .put("dkbc", dkbc)
            .put("dkdz", dkdz)
        val resp = post("xspadk", params)
        return true to resp.optString("message", "")
    }
}
