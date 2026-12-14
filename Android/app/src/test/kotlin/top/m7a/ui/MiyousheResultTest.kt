package top.m7a.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiyousheResultTest {
    @Test
    fun noResultYet() {
        val (error, entries) = parseMiyousheResult(null)
        assertNull(error)
        assertTrue(entries.isEmpty())
    }

    @Test
    fun parsesThreeBoardCheckinReport() {
        val json = """{"mode":"checkin","boards":[
            {"board":"原神","ok":true,"reason":"签到成功","lines":[]},
            {"board":"崩坏：星穹铁道","ok":true,"reason":"今日已签到","lines":[]},
            {"board":"绝区零","ok":false,"reason":"图标栏里没找到签到","lines":[]}]}"""
        val (error, entries) = parseMiyousheResult(json)
        assertNull(error)
        assertEquals(3, entries.size)
        assertEquals("原神", entries[0].board)
        assertTrue(entries[0].ok)
        assertEquals("今日已签到", entries[1].reason)
        assertEquals("图标栏里没找到签到", entries[2].reason)
    }

    @Test
    fun parsesRecordLines() {
        val json = """{"mode":"record","boards":[{"board":"绝区零","ok":true,
            "reason":"战绩页文字已读取","lines":["活跃天数","7","我的代理人"]}]}"""
        val (_, entries) = parseMiyousheResult(json)
        assertEquals(listOf("活跃天数", "7", "我的代理人"), entries.single().lines)
    }

    @Test
    fun surfacesRunnerError() {
        val (error, entries) = parseMiyousheResult("""{"error":"米游社自动化启动失败：未授权"}""")
        assertEquals("米游社自动化启动失败：未授权", error)
        assertTrue(entries.isEmpty())
    }

    @Test
    fun brokenJsonDoesNotCrashUi() {
        val (error, entries) = parseMiyousheResult("not json")
        assertEquals("结果格式不对", error)
        assertTrue(entries.isEmpty())
    }
}
