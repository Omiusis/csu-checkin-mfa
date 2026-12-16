package cn.edu.csu.checkin

import java.net.URL
import java.util.Locale

/**
 * 校园服务网络白名单。所有业务请求（含每一跳重定向）都必须经过这里，
 * 禁止明文 HTTP、IP、userinfo、非 443 端口和校园域名之外的跳转。
 */
object NetworkPolicy {

    const val ROOT_DOMAIN = "csu.edu.cn"

    @Throws(SecurityException::class)
    fun validate(raw: String): URL {
        val url = try {
            URL(raw)
        } catch (e: Exception) {
            throw SecurityException("非法 URL：$raw", e)
        }
        if (!url.protocol.equals("https", ignoreCase = true)) {
            throw SecurityException("仅允许 HTTPS：$raw")
        }
        if (!url.userInfo.isNullOrEmpty()) {
            throw SecurityException("URL 不允许携带用户信息：$raw")
        }
        if (url.port != -1 && url.port != 443) {
            throw SecurityException("仅允许 443 端口：$raw")
        }
        val host = url.host.lowercase(Locale.US).trimEnd('.')
        if (host.isEmpty() || host == ROOT_DOMAIN) {
            if (host.isEmpty()) throw SecurityException("缺少主机名：$raw")
        }
        if (host != ROOT_DOMAIN && !host.endsWith(".$ROOT_DOMAIN")) {
            throw SecurityException("域名不在校园白名单：$host")
        }
        return url
    }

    fun isAllowed(raw: String): Boolean = runCatching { validate(raw) }.isSuccess

    fun sameOrigin(a: URL, b: URL): Boolean =
        a.protocol.equals(b.protocol, ignoreCase = true) &&
            a.host.equals(b.host, ignoreCase = true) &&
            effectivePort(a) == effectivePort(b)

    private fun effectivePort(u: URL): Int = if (u.port == -1) 443 else u.port
}
