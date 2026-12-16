package cn.edu.csu.checkin

import org.json.JSONArray
import org.json.JSONObject

data class Ck(val name: String, val value: String, val domain: String, val path: String)

/**
 * 极简 cookie jar：只按域名匹配（路径忽略，CSU 两个域名的 cookie 不会互相污染），
 * 序列化成 JSON 以便持久化，与 Python 补丁里的 .checkin-device.json 结构兼容。
 */
class CookieJar {

    private val items = mutableListOf<Ck>()

    fun snapshot(): List<Ck> = items.toList()

    fun clear() = items.clear()

    fun put(c: Ck) {
        items.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
        items.add(c)
    }

    fun putAll(list: List<Ck>) = list.forEach { put(it) }

    fun get(name: String): String? = items.lastOrNull { it.name == name }?.value

    fun castgc(): String? = items.lastOrNull { it.name == "CASTGC" }?.value

    fun fingerprint(): String? = items.lastOrNull { it.name == "MULTIFACTOR_BROWSER_FINGERPRINT" }?.value

    private fun matches(domain: String, host: String): Boolean {
        val d = domain.lowercase().removePrefix(".")
        val h = host.lowercase()
        return h == d || h.endsWith(".$d")
    }

    /** 组装 Cookie 请求头；无匹配返回 null。 */
    fun headerFor(host: String): String? {
        val picked = items.filter { matches(it.domain, host) && it.value.isNotEmpty() }
        if (picked.isEmpty()) return null
        return picked.joinToString("; ") { "${it.name}=${it.value}" }
    }

    fun toJson(): String {
        val arr = JSONArray()
        for (c in items) {
            arr.put(
                JSONObject()
                    .put("name", c.name)
                    .put("value", c.value)
                    .put("domain", c.domain)
                    .put("path", c.path)
            )
        }
        return JSONObject().put("cookies", arr).toString()
    }

    fun loadFrom(json: String?) {
        items.clear()
        if (json.isNullOrBlank()) return
        try {
            val root = JSONObject(json)
            val arr = root.optJSONArray("cookies") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                put(
                    Ck(
                        o.optString("name"),
                        o.optString("value"),
                        o.optString("domain"),
                        o.optString("path", "/")
                    )
                )
            }
        } catch (e: Exception) {
            // 坏数据当作空 jar，重新登录即可
        }
    }

    /** 解析一条 Set-Cookie 头。 */
    fun absorb(host: String, setCookie: String?) {
        if (setCookie.isNullOrBlank()) return
        val parts = setCookie.split(";")
        val nv = parts[0]
        val eq = nv.indexOf('=')
        if (eq <= 0) return
        val name = nv.substring(0, eq).trim()
        val value = nv.substring(eq + 1).trim()
        var domain = host
        var path = "/"
        for (i in 1 until parts.size) {
            val p = parts[i].trim()
            val low = p.lowercase()
            when {
                low.startsWith("domain=") -> domain = p.substring(7).trim()
                low.startsWith("path=") -> path = p.substring(5).trim()
            }
        }
        if (value.isEmpty()) {
            // 删除指令
            items.removeAll { it.name == name && matches(it.domain, host) }
            return
        }
        put(Ck(name, value, domain, path))
    }

    /** 把 WebView 返回的 "a=b; c=d"（按 URL 过滤过的）合并进来。 */
    fun absorbCookieHeader(host: String, header: String?) {
        if (header.isNullOrBlank()) return
        for (seg in header.split(";")) {
            val s = seg.trim()
            val eq = s.indexOf('=') 
            if (eq <= 0) continue
            put(Ck(s.substring(0, eq).trim(), s.substring(eq + 1).trim(), host, "/"))
        }
    }
}
