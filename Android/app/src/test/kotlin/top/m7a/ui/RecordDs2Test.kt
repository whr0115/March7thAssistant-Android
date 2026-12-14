package top.m7a.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class RecordDs2Test {
    private fun md5(text: String) = MessageDigest.getInstance("MD5")
        .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun queryIsSortedByKeyAndPreservedVerbatim() {
        assertEquals("role_id=343016974&server=cn_gf01", sortedQuery("server=cn_gf01&role_id=343016974"))
        assertEquals("", sortedQuery(null))
        assertEquals("a=1&b=2", sortedQuery("b=2&a=1"))
    }

    @Test
    fun ds2UsesTimeRandomBodyAndSortedQuery() {
        val salt = RECORD_DS2_SALT
        val query = "role_id=343016974&server=cn_gf01"
        val value = ds2(salt, query)
        val (t, r, check) = value.split(",")
        assertTrue(t.toLong() > 0)
        assertTrue(r.toInt() in 100000..642367)
        assertEquals(md5("salt=$salt&t=$t&r=$r&b=&q=$query"), check)
    }

    @Test
    fun ds1IsOnlyUsedForRoleQueryNotRecordApi() {
        val screen = java.io.File("src/main/kotlin/top/m7a/ui/RecordScreen.kt").readText()
        assertTrue("战绩接口没走 DS2", screen.contains("if (isRecord) ds2("))
        assertTrue("角色接口没留 DS1", screen.contains("else ds(salt)"))
        assertTrue("主盐没内置", screen.contains("xV8v4Qu54lUKrEYFZkJhB8cuOh9Asafs"))
        assertTrue("备用盐没内置", screen.contains("t0qEgfub6cvueAPgR5m9aQWWVciEer7v"))
    }

    @Test
    fun retcodesBecomeActionableHints() {
        assertTrue(recordRetcodeMessage(-10001, "invalid request").contains("DS 签名被拒"))
        assertTrue(recordRetcodeMessage(1034, "").contains("验证码"))
        assertTrue(recordRetcodeMessage(10001, "Please login").contains("登录态已失效"))
        assertTrue(recordRetcodeMessage(1008, "用户信息不匹配").contains("1008"))
    }
}
