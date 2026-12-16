package cn.edu.csu.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CookieJarTest {

    @Test
    fun absorb_readsNameValueAndDomain() {
        val jar = CookieJar()
        jar.absorb("ca.csu.edu.cn", "CASTGC=TGT-123; Path=/; Domain=.csu.edu.cn; HttpOnly; Max-Age=3600")
        assertEquals("TGT-123", jar.castgc())
        assertEquals("TGT-123", jar.get("CASTGC"))
        assertTrue(jar.headerFor("ca.csu.edu.cn")!!.contains("CASTGC=TGT-123"))
        assertTrue(jar.headerFor("zhxg.csu.edu.cn")!!.contains("CASTGC=TGT-123"))
    }

    @Test
    fun absorb_withoutDomainFallsBackToHost() {
        val jar = CookieJar()
        jar.absorb("ca.csu.edu.cn", "MULTIFACTOR_BROWSER_FINGERPRINT=ABCDEF0123; Path=/; HttpOnly")
        assertEquals("ABCDEF0123", jar.fingerprint())
        assertNotNull(jar.headerFor("ca.csu.edu.cn"))
        assertNull("不该发给别的站点", jar.headerFor("example.com"))
    }

    @Test
    fun absorbCookieHeader_mergesExisting() {
        val jar = CookieJar()
        jar.absorbCookieHeader("zhxg.csu.edu.cn", "a=1; b=2")
        assertEquals("1", jar.get("a"))
        assertEquals("2", jar.get("b"))
    }

    @Test
    fun put_replacesSameNameDomainPath() {
        val jar = CookieJar()
        jar.put(Ck("CASTGC", "old", ".csu.edu.cn", "/"))
        jar.put(Ck("CASTGC", "new", ".csu.edu.cn", "/"))
        assertEquals("new", jar.castgc())
        assertEquals(1, jar.snapshot().size)
    }

    @Test
    fun clear_emptiesJar() {
        val jar = CookieJar()
        jar.absorb("ca.csu.edu.cn", "x=1; Path=/")
        jar.clear()
        assertTrue(jar.snapshot().isEmpty())
        assertNull(jar.headerFor("ca.csu.edu.cn"))
    }
}
