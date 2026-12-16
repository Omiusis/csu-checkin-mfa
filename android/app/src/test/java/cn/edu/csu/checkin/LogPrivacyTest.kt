package cn.edu.csu.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogPrivacyTest {
    @Test fun masksIdentityAndLocation() {
        val text = "登录成功：示例用户（A0123）\n使用缓存的判定中心 (112.345678, 28.123456)\n范围校验 canDk=true 距离=35 范围=99 楼栋=示例楼"
        val safe = LogPrivacy.redact(text)
        listOf("示例用户", "A0123", "112.345678", "28.123456", "35", "示例楼").forEach {
            assertFalse(safe.contains(it))
        }
        assertTrue(safe.contains("canDk=true"))
        assertEquals(safe, LogPrivacy.redact(safe))
    }

    @Test fun masksCredentialsAndBareNumbers() {
        listOf("Authorization: Bearer example", "Cookie: foo=1; bar=example", "https://invalid.test/?ticket=example",
            "{\"access_token\":\"example\"}", "password=one example", "ST-example",
            "Set-Cookie: CASTGC=example", "fingerprint=example", "https://ca.csu.edu.cn/x?code=example",
            "lng=112.345678").forEach {
            assertFalse(LogPrivacy.redact(it).contains("example"))
        }
        assertEquals("[已隐藏] [已隐藏]", LogPrivacy.redact("123456789 -28.123456"))
    }

    @Test fun keepsDiagnosticContextAcrossLines() {
        val status = "[2026-12-13 11:10:00] 体检：已排 15 分钟后的重试"
        assertEquals("[已隐藏]\n$status", LogPrivacy.redact("token=test\n$status"))
    }

    @Test fun omitsMessagesFromEntireCauseChain() {
        val safe = LogPrivacy.crashReport(IllegalStateException("private-text", Exception("private-cause")))
        assertFalse(safe.contains("private-"))
        assertTrue(safe.contains("IllegalStateException"))
        assertTrue(safe.contains("java.lang.Exception"))
    }
}
