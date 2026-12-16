package cn.edu.csu.checkin

import org.json.JSONObject

/** 登录结果：业务 token 与 API 用的 DES 密钥。 */
data class Session(
    val token: String,
    val casual: String,
    val name: String,
    val studentId: String,
    /** JWT 里 user_info.userToken；H5 不用它做 DES 密钥，仅作兜底候选。 */
    val userToken: String = ""
) {
    fun expired(nowSec: Long = System.currentTimeMillis() / 1000): Boolean {
        val exp = Crypto.jwtExp(token)
        return exp > 0 && exp <= nowSec + 120
    }
}

object Cas {

    const val BASE_URL = "https://zhxg.csu.edu.cn/znzhxgpt"
    const val CAS_LOGIN = "https://ca.csu.edu.cn/authserver/login"
    const val H5_SERVICE = "https://zhxg.csu.edu.cn/fdcwonsun/caslogin_h5.jsp"
    const val TENANT_ID = "1"

    open class LoginException(message: String) : Exception(message)

    /** 临时性失败（Doze 里没网、CAS 5xx、超时）——不代表 CASTGC 失效，不该惊动用户。 */
    class TransientError(message: String) : LoginException(message)

    /** 静默换票的三种结果：拿到票据 / 根本没有 cookie / 这次没换到（含临时故障）。 */
    sealed class SilentOutcome {
        class Ticket(val value: String) : SilentOutcome()
        object NoCookie : SilentOutcome()
        class Transient(val reason: String) : SilentOutcome()
    }

    /** 需要人工完成二次认证（短信验证码）——必须交给 WebView。 */
    class MfaRequired(message: String) : Exception(message)

    /** 触发图形验证码——密码连续错误或风控，需要人工登录一次。 */
    class CaptchaRequired(message: String) : Exception(message)

    fun loginUrl(): String = "$CAS_LOGIN?service=${Http.pct(H5_SERVICE)}"

    private val RE_SALT = Regex("""id="pwdEncryptSalt"\s+value="([^"]*)"""")
    private val RE_SALT2 = Regex("""name="pwdEncryptSalt"[^>]*value="([^"]*)"""")
    private val RE_EXEC = Regex("""name="execution"\s+value="([^"]*)"""")
    private val RE_TICKET = Regex("""[?&]ticket=([^&]+)""")
    private val RE_TIP = Regex("""id="formErrorTip"[^>]*>([^<]*)<""")
    private val RE_UID = Regex("""var\s+uid\s*=\s*'([^']+)'""")
    private val RE_LZC = Regex("""var\s+lzc\s*=\s*'([^']+)'""")

    private val MFA_HINTS = listOf("mfa", "second", "dynamiccode", "twofactor", "sureauth", "checkcode", "multifactor")

    /**
     * 静默换票：已有 CASTGC 时直接 GET 登录页，服务端会 302 回 service 并带上 ticket。
     * 没有会话或已过期返回 null（调用方再走密码登录）。
     */
    /** 静默换票，并把“为什么没换成”分清楚——这是 v1.4.2 修误报的关键。 */
    fun silentTicketOutcome(jar: CookieJar, ua: String): SilentOutcome {
        if (jar.headerFor("ca.csu.edu.cn").isNullOrBlank()) return SilentOutcome.NoCookie
        return try {
            val r = Http.request("GET", loginUrl(), jar, emptyMap(), null, ua)
            val loc = r.location ?: ""
            val t = if (r.code in listOf(301, 302, 303, 307, 308)) RE_TICKET.find(loc)?.groupValues?.get(1) else null
            when {
                t != null -> SilentOutcome.Ticket(t)
                r.code >= 500 -> SilentOutcome.Transient("CAS HTTP ${r.code}")
                r.code in listOf(301, 302, 303, 307, 308) -> SilentOutcome.Transient("302 但没带 ticket")
                r.code == 200 -> SilentOutcome.Transient("CAS 返回登录页（会话可能真的失效）")
                else -> SilentOutcome.Transient("CAS HTTP ${r.code}")
            }
        } catch (e: Exception) {
            SilentOutcome.Transient(e.message ?: e.javaClass.simpleName)
        }
    }

    fun silentTicket(jar: CookieJar, ua: String): String? {
        // 只要有 CAS 侧的会话 cookie 就值得试一次：服务端认不认，看它给不给 302+ticket。
        if (jar.headerFor("ca.csu.edu.cn").isNullOrBlank()) return null
        return when (val o = silentTicketOutcome(jar, ua)) {
            is SilentOutcome.Ticket -> o.value
            else -> null
        }
    }

    /** 账号密码登录，成功返回 ticket；会区分 密码错误 / 需要二次认证 / 图形验证码。 */
    fun passwordTicket(username: String, password: String, jar: CookieJar, ua: String, rememberMe: Boolean = true): String {
        val page = Http.request("GET", loginUrl(), jar, emptyMap(), null, ua)
        val html = page.body
        val salt = (RE_SALT.find(html) ?: RE_SALT2.find(html))?.groupValues?.get(1)
            ?: throw LoginException("登录页解析失败：未找到 pwdEncryptSalt（页面结构可能已变更）")
        val execution = RE_EXEC.find(html)?.groupValues?.get(1)
            ?: throw LoginException("登录页解析失败：未找到 execution")

        val body = Http.form(
            mapOf(
                "username" to username,
                "password" to Crypto.encryptCasPassword(password, salt),
                "captcha" to "",
                "_eventId" to "submit",
                "lt" to "",
                "cllt" to "userNameLogin",
                "dllt" to "generalLogin",
                "execution" to execution
            ) + if (rememberMe) mapOf("rememberMe" to "true") else emptyMap()
        )

        val r = Http.request(
            "POST", loginUrl(), jar,
            mapOf(
                "Content-Type" to "application/x-www-form-urlencoded",
                "Origin" to "https://ca.csu.edu.cn",
                "Referer" to loginUrl()
            ),
            body, ua
        )

        return classify(r)
    }

    private fun classify(r: Resp): String {
        val loc = r.location ?: ""
        if (r.code in listOf(301, 302, 303, 307, 308)) {
            RE_TICKET.find(loc)?.let { return java.net.URLDecoder.decode(it.groupValues[1], "UTF-8") }
            val low = loc.lowercase()
            if (MFA_HINTS.any { low.contains(it) }) throw MfaRequired("需要二次认证（服务端跳转到多因子页面）")
            throw MfaRequired("需要二次认证（未拿到 ticket，跳转 ${loc.ifBlank { "(空)" }}）")
        }

        val html = r.body
        val tip = RE_TIP.find(html)?.groupValues?.get(1)?.trim().orEmpty()

        if (html.contains("pwdEncryptSalt")) {
            // 仍是登录页：账号密码错误，或被顶进图形验证码
            if (tip.contains("验证码") || html.contains("captchaSwitch\" value=\"1\"") && html.contains("图形")) {
                throw CaptchaRequired("登录被要求图形验证码：${tip.ifBlank { "连续失败或风控" }}")
            }
            throw LoginException("账号或密码错误：${tip.ifBlank { "HTTP ${r.code}" }}")
        }

        // 200 但不是登录页 —— 二次认证页（短信 / 微信 / 其他因子）
        throw MfaRequired("需要二次认证（页面已跳转到多因子认证，需人工完成一次）")
    }

    /** 用 ticket 换 uid / lzc（跟随重定向，服务端可能先 302 再渲染带 uid/lzc 的页面）。 */
    fun exchange(ticket: String, jar: CookieJar, ua: String): Pair<String, String> {
        val url = "$H5_SERVICE?ticket=${Http.pct(ticket)}"
        val r = Http.requestFollowing("GET", url, jar, emptyMap(), null, ua, maxHops = 5)
        val uid = RE_UID.find(r.body)?.groupValues?.get(1)
        val lzc = RE_LZC.find(r.body)?.groupValues?.get(1)
        if (!uid.isNullOrBlank() && !lzc.isNullOrBlank()) return uid to lzc

        val chain = r.chain()
        val hint = when {
            r.code == 403 -> "票据无效或已被使用（HTTP 403）"
            r.code in listOf(301, 302, 303, 307, 308) -> "票据被重定向后仍未拿到会话（最后一跳 ${r.location ?: "(空)"}）"
            r.body.contains("pwdEncryptSalt") -> "CAS 已跳回登录页，说明这张票据已失效（多半被用掉了）"
            else -> "页面里没有 uid/lzc（HTTP ${r.code}，页面结构可能已变更）"
        }
        val where = if (chain.isBlank()) "" else "；重定向链：$chain"
        throw LoginException("票据换取 uid/lzc 失败：$hint$where")
    }

    /** CAS 票据 → 业务 token。 */
    fun loginOther(uid: String, lzc: String, jar: CookieJar, ua: String): Session {
        val casual = Crypto.randomString(16)
        val payload = JSONObject()
            .put("tyrzpt", TENANT_ID)
            .put("channeld", "1")
            .put("yhzh", Http.pct(Http.pct(uid)))
            .put("lzc", Http.pct(Http.pct(lzc)))
            .put("caasual", casual)

        val r = Http.request(
            "POST", "$BASE_URL/basesys/rbac-yh/login-other", jar,
            mapOf(
                "Content-Type" to "application/json",
                "AppCode" to "znzhxgpt",
                "Origin" to "https://zhxg.csu.edu.cn",
                "Referer" to "https://zhxg.csu.edu.cn/znzhxgpt_h5/",
                "deviceType" to "4"
            ),
            payload.toString().toByteArray(Charsets.UTF_8), ua
        )

        val json = try {
            JSONObject(r.body)
        } catch (e: Exception) {
            throw LoginException("登录接口返回非 JSON（HTTP ${r.code}）")
        }
        val data = json.optJSONObject("data")
            ?: throw LoginException("登录接口无 data：${json.optString("msg", json.optString("message", "HTTP ${r.code}"))}")
        val token = data.optString("token", "")
        if (token.isBlank()) {
            throw LoginException("登录接口未返回 token：${json.optString("msg", "code=${json.optInt("code")}")}")
        }
        val name = data.optString("yhxm", "")
        val sid = data.optString("yhzh", "")
        // H5 实测（pages-login-myindex.8b737969.js）：DES 密钥用的是**客户端自己生成的 caasual**
        // （uni.setStorageSync("casual", queryParams.caasual)），所以首选 casual；
        // JWT 里的 userToken 在部分部署里与服务端保存的密钥不同，仅作兜底候选（见 Api.post 的双键重试）。
        val userToken = Crypto.jwtUserToken(token) ?: ""
        return Session(token, casual, name, sid, userToken)
    }

    /** 完整流程：password(+已有 cookie) → ticket → uid/lzc → token。 */
    fun login(username: String, password: String, jar: CookieJar, ua: String): Session {
        val ticket = silentTicket(jar, ua)
            ?: passwordTicket(username, password, jar, ua)
        val (uid, lzc) = exchange(ticket, jar, ua)
        return loginOther(uid, lzc, jar, ua)
    }

    /**
     * 有多条路可走时按成功率排序尝试：
     * ① 静默续票（WebView 刚写完 CASTGC，这一步最稳，也不会消耗截获的那张票据）；
     * ② 用 WebView 截获的 ticket；
     * ③ 账号密码（只有设备已受信任时才不会被二次认证挡住）。
     * 全部失败时抛出带三条路线原因的最后异常（若出现二次认证，抛 MfaRequired）。
     */
    fun resumeOrLogin(
        username: String,
        password: String,
        ticket: String?,
        jar: CookieJar,
        ua: String,
        log: (String) -> Unit = {}
    ): Session {
        val reasons = mutableListOf<String>()
        var mfa: MfaRequired? = null

        if (!jar.headerFor("ca.csu.edu.cn").isNullOrBlank()) {
            try {
                val t = silentTicket(jar, ua)
                if (t != null) {
                    val (uid, lzc) = exchange(t, jar, ua)
                    return loginOther(uid, lzc, jar, ua)
                }
                reasons.add("静默续票未返回 ticket")
            } catch (e: Exception) {
                reasons.add("静默续票：${e.message}")
                log("静默续票失败：${e.message}")
            }
        } else {
            reasons.add("没有 CAS 会话 cookie（WebView 未留下）")
        }

        if (!ticket.isNullOrBlank()) {
            try {
                val (uid, lzc) = exchange(ticket, jar, ua)
                return loginOther(uid, lzc, jar, ua)
            } catch (e: Exception) {
                reasons.add("截获票据：${e.message}")
                log("截获票据换取失败：${e.message}")
            }
        }

        if (username.isNotBlank() && password.isNotBlank()) {
            try {
                return login(username, password, jar, ua)
            } catch (e: MfaRequired) {
                mfa = e
                reasons.add("账密登录被二次认证拦截")
            } catch (e: Exception) {
                reasons.add("账密登录：${e.message}")
            }
        } else {
            reasons.add("未保存账号密码")
        }

        val detail = reasons.joinToString("；")
        throw mfa?.let { MfaRequired("${it.message}（$detail）") }
            ?: LoginException("换取业务会话失败：$detail")
    }
}
