package cn.edu.csu.checkin

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import cn.edu.csu.checkin.databinding.ActivityLoginBinding

/**
 * 用 WebView 走一次真正的浏览器登录：
 * - 打开 CAS 登录页，由用户在官方页面手动输入账号密码并完成二次认证；
 * - 二次认证（短信/微信/WebAuthn）由人在网页里完成，App 不介入；
 * - 一旦 CAS 把带 ticket 的地址交给 service（caslogin_h5.jsp?ticket=...），立刻截获 ticket 并回传；
 * - 同时把 WebView 里的 cookie（含 MULTIFACTOR_BROWSER_FINGERPRINT）写回 Store，
 *   之后原生代码用同一 UA + 同一指纹重放，就能跳过二次认证。
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var b: ActivityLoginBinding
    private lateinit var web: WebView
    private val store by lazy { Store(this) }

    /**
     * 从 WebView 的真实请求头里抄下来的 CAS cookie（name=value）。
     *
     * 为什么不用 CookieManager.getCookie：CASTGC 是 HttpOnly 的，某些 WebView 版本对
     * getCookie 只回非 HttpOnly 的 cookie，于是"网页里明明已登录，App 却拿不到 CASTGC"。
     * 而 WebView 发请求时一定会把 HttpOnly cookie 放进 Cookie 头，这里抄一份就稳了。
     */
    // shouldInterceptRequest 在 WebView 的后台线程里写，syncCookies 在主线程读，必须同步
    private val casCookies = java.util.Collections.synchronizedMap(LinkedHashMap<String, String>())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        b = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(b.root)

        val store = Store(this)
        val ua = store.ensureUa()

        b.toolbar.setNavigationOnClickListener { finish() }

        web = b.webView
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.allowFileAccess = false
        s.allowContentAccess = false
        @Suppress("DEPRECATION")
        s.allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        s.allowUniversalAccessFromFileURLs = false
        s.setSupportMultipleWindows(false)
        s.javaScriptCanOpenWindowsAutomatically = false
        if (android.os.Build.VERSION.SDK_INT >= 26) s.safeBrowsingEnabled = true
        // UA 一旦固定就不再变：服务端指纹依赖它
        s.userAgentString = ua

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(web, false)

        // 把上次的设备 cookie 种回去，旧指纹继续生效（信任未过期时可直接静默通过）
        for (host in listOf("https://ca.csu.edu.cn", "https://ca.csu.edu.cn/authserver", "https://zhxg.csu.edu.cn")) {
            val jar = store.jar()
            val h = Uri.parse(host).host ?: continue
            val value = jar.headerFor(h)
            if (!value.isNullOrBlank()) {
                for (seg in value.split(";")) {
                    val t = seg.trim()
                    if (t.contains("=")) cm.setCookie(host, t + "; path=/")
                }
            }
        }
        cm.flush()

        web.webViewClient = object : WebViewClient() {

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val url = request.url.toString()
                if (tryTicket(url)) return true
                return !NetworkPolicy.isAllowed(url)
            }

            @Deprecated("兼容旧 WebView")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                tryTicket(url) || !NetworkPolicy.isAllowed(url)

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                captureCookies(request.url?.toString(), request.requestHeaders)
                return null
            }

            @Deprecated("兼容旧 WebView")
            override fun shouldInterceptRequest(view: WebView, url: String): WebResourceResponse? {
                captureCookies(url, null)
                return null
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                b.progress.visibility = android.view.View.GONE
                syncCookies()
            }
        }

        web.loadUrl(Cas.loginUrl())
    }

    /** 主框架/子资源请求里带过来的 Cookie 头，全部并入 casCookies（含 HttpOnly）。 */
    private fun captureCookies(url: String?, headers: Map<String, String>?) {
        if (url == null) return
        val host = runCatching { NetworkPolicy.validate(url).host }.getOrNull() ?: return
        if (host.isBlank()) return
        val header = headers?.entries?.firstOrNull { it.key.equals("Cookie", true) }?.value
        mergeCookieHeader(header)
    }

    private fun mergeCookieHeader(header: String?) {
        if (header.isNullOrBlank()) return
        for (seg in header.split(";")) {
            val t = seg.trim()
            val eq = t.indexOf('=')
            if (eq <= 0) continue
            val name = t.substring(0, eq).trim()
            if (name.equals("Cookie", true)) continue
            synchronized(casCookies) { casCookies[name] = t.substring(eq + 1).trim() }
        }
    }

    private fun tryTicket(url: String): Boolean {
        if (!NetworkPolicy.isAllowed(url)) return false
        val parsed = Uri.parse(url)
        if (!parsed.path.orEmpty().contains("caslogin_h5.jsp")) return false
        val ticket = parsed.getQueryParameter("ticket") ?: return false
        if (ticket.isBlank()) return false

        syncCookies()
        val jar = Store(this).jar()
        val out = Intent()
            .putExtra("ticket", ticket)
            .putExtra("castgc", !jar.castgc().isNullOrBlank())
            .putExtra("cookieNames", jar.snapshot().joinToString(",") { it.name })
        setResult(RESULT_OK, out)
        clearWebData()
        finish()
        return true
    }

    /** 票据取出后清掉 WebView 自己的 cookie/缓存，避免凭据在两次存储中重复驻留。 */
    private fun clearWebData() {
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
            WebStorage.getInstance().deleteAllData()
            web.clearCache(true)
            web.clearHistory()
        }
    }

    /** 把 WebView 里所有相关 cookie 合并进 Store.deviceJson。 */
    private fun syncCookies() {
        val cm = CookieManager.getInstance()
        val store = Store(this)
        val jar = store.jar()
        for (url in listOf(
            "https://ca.csu.edu.cn/",
            "https://ca.csu.edu.cn/authserver",
            "https://zhxg.csu.edu.cn/",
            "https://zhxg.csu.edu.cn/fdcwonsun/"
        )) {
            val header = cm.getCookie(url) ?: continue
            val host = Uri.parse(url).host ?: continue
            jar.absorbCookieHeader(host, header)
        }
        val snapshot = synchronized(casCookies) { casCookies.entries.map { it.key to it.value } }
        for ((name, value) in snapshot) {
            jar.put(Ck(name, value, "ca.csu.edu.cn", "/"))
        }
        store.saveJar(jar)
        if (web.settings.userAgentString.isNotBlank()) store.ua = web.settings.userAgentString
    }

    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else {
            setResult(RESULT_CANCELED)
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
