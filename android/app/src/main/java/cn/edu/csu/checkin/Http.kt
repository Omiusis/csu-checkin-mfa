package cn.edu.csu.checkin

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

class Resp(
    val code: Int,
    val body: String,
    val location: String?,
    val url: String,
    val setCookies: List<String>,
    /** requestFollowing 记录的重定向链，形如 "302 -> https://..."，用于诊断。 */
    val hops: List<String> = emptyList()
) {
    fun header(name: String): String? = setCookies.firstOrNull { it.startsWith("$name:", ignoreCase = true) }

    /** 重定向链的可读描述（空串表示没有跳转）。 */
    fun chain(): String = hops.joinToString(" | ")
}

/**
 * 面向两个固定域名的极简 HTTP 客户端：手动处理 cookie / 重定向，便于精确抓 ticket。
 */
object Http {

    const val UA = "Mozilla/5.0 (Linux; Android 13; 2211133C) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/125.0.0.0 Mobile Safari/537.36"

    private const val CONNECT_TIMEOUT = 20_000
    private const val READ_TIMEOUT = 30_000

    fun request(
        method: String,
        url: String,
        jar: CookieJar?,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        userAgent: String = UA
    ): Resp {
        return doRequest(method, url, jar, headers, body, userAgent)
    }

    /**
     * 跟随重定向（等价 requests 默认的 allow_redirects=True）：
     * 票据换 uid/lzc 那一步服务端可能先 302 再给 HTML，不跟随就会误判成"页面结构已变更"。
     */
    fun requestFollowing(
        method: String,
        url: String,
        jar: CookieJar?,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        userAgent: String = UA,
        maxHops: Int = 5
    ): Resp {
        var current = url
        var resp = request(method, current, jar, headers, body, userAgent)
        val hops = mutableListOf<String>()
        var hop = 0
        while (resp.code in REDIRECTS && hop < maxHops) {
            val next = resp.location
            if (next.isNullOrBlank()) break
            hops.add("${resp.code} -> $next")
            val from = NetworkPolicy.validate(current)
            val to = NetworkPolicy.validate(next)
            val sameOrigin = NetworkPolicy.sameOrigin(from, to)
            val sensitive = setOf("cookie", "authorization", "origin", "referer", "proxy-authorization")
            val nextHeaders = if (sameOrigin) headers else headers.filterKeys { it.lowercase() !in sensitive }
            val redirectMethod = when (resp.code) {
                307, 308 -> if (sameOrigin) method else "GET"
                else -> "GET"
            }
            val redirectBody = if (redirectMethod == method && sameOrigin) body else null
            current = to.toExternalForm()
            resp = request(redirectMethod, current, jar, nextHeaders, redirectBody, userAgent)
            hop++
        }
        return Resp(resp.code, resp.body, resp.location, resp.url, resp.setCookies, hops)
    }

    private val REDIRECTS = setOf(301, 302, 303, 307, 308)

    private fun doRequest(
        method: String,
        url: String,
        jar: CookieJar?,
        headers: Map<String, String>,
        body: ByteArray?,
        userAgent: String
    ): Resp {
        val u = NetworkPolicy.validate(url)
        val host = u.host
        val conn = u.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = CONNECT_TIMEOUT
            conn.readTimeout = READ_TIMEOUT
            conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("Accept", "*/*")
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            jar?.headerFor(host)?.let { conn.setRequestProperty("Cookie", it) }
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            if (body != null) {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }

            val code = conn.responseCode
            val raw = conn.headerFields
                .filterKeys { it != null && it.equals("Set-Cookie", ignoreCase = true) }
                .values.flatten()

            if (jar != null) raw.forEach { jar.absorb(host, it) }

            val loc = conn.getHeaderField("Location")?.let { absolutize(u, it) }
            val bytes = readAll(
                if (code >= 400) conn.errorStream else conn.inputStream,
                conn.getHeaderField("Content-Encoding")
            )
            return Resp(code, decodeText(bytes), loc, url, raw)
        } finally {
            conn.disconnect()
        }
    }

    /** 先严格 UTF-8，失败回退 GBK（与仓库 api._decode 的策略一致）。 */
    fun decodeText(bytes: ByteArray): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return try {
            decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            try {
                String(bytes, java.nio.charset.Charset.forName("GBK"))
            } catch (e2: Exception) {
                String(bytes, Charsets.UTF_8)
            }
        }
    }

    private fun absolutize(base: URL, location: String): String {
        return try {
            if (location.startsWith("http://") || location.startsWith("https://")) location
            else URL(base, location).toString()
        } catch (e: Exception) {
            location
        }
    }

    private fun readAll(input: InputStream?, encoding: String?): ByteArray {
        if (input == null) return ByteArray(0)
        val stream = if (encoding != null && encoding.contains("gzip", ignoreCase = true)) GZIPInputStream(input) else input
        stream.use {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = it.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    /** 表单编码（application/x-www-form-urlencoded），等价 Python urlencode。 */
    fun form(fields: Map<String, String>): ByteArray {
        return fields.entries.joinToString("&") { "${pct(it.key)}=${pct(it.value)}" }.toByteArray(Charsets.UTF_8)
    }

    /** 等价 Python quote(s, safe='')。 */
    fun pct(s: String): String {
        val sb = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~') {
                sb.append(ch)
            } else {
                sb.append('%')
                sb.append(Character.toUpperCase(Character.forDigit(c shr 4, 16)))
                sb.append(Character.toUpperCase(Character.forDigit(c and 0x0F, 16)))
            }
        }
        return sb.toString()
    }
}
