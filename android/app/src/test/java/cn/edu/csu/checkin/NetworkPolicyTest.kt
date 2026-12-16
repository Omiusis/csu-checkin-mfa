package cn.edu.csu.checkin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL

class NetworkPolicyTest {

    @Test fun allowsCampusHttpsHosts() {
        assertTrue(NetworkPolicy.isAllowed("https://ca.csu.edu.cn/authserver/login"))
        assertTrue(NetworkPolicy.isAllowed("https://zhxg.csu.edu.cn/znzhxgpt/"))
        assertTrue(NetworkPolicy.isAllowed("https://csu.edu.cn/"))
        assertTrue(NetworkPolicy.isAllowed("https://CA.CSU.EDU.CN:443/path"))
    }

    @Test fun rejectsNonCampusAndUnsafeUrls() {
        listOf(
            "http://ca.csu.edu.cn/authserver/login",
            "https://evilcsu.edu.cn/",
            "https://ca.csu.edu.cn.evil.example/",
            "https://ca.csu.edu.cn@evil.example/",
            "https://1.2.3.4/",
            "https://ca.csu.edu.cn:8443/",
            "javascript:alert(1)",
            "not a url",
        ).forEach { url ->
            assertFalse("应拒绝 $url", NetworkPolicy.isAllowed(url))
        }
    }

    @Test fun sameOriginRequiresSchemeHostAndPort() {
        assertTrue(NetworkPolicy.sameOrigin(URL("https://ca.csu.edu.cn/a"), URL("https://ca.csu.edu.cn:443/b")))
        assertFalse(NetworkPolicy.sameOrigin(URL("https://ca.csu.edu.cn/a"), URL("https://zhxg.csu.edu.cn/b")))
    }

    @Test fun httpRequestRejectsBeforeConnecting() {
        var rejected = false
        try {
            Http.request("GET", "https://evil.example/", null)
        } catch (e: SecurityException) {
            rejected = true
        }
        assertTrue(rejected)
    }
}
