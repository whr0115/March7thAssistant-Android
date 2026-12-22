package top.m7a

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/** 拿云游戏页截到的 authkey，调官方 getGachaLog 分页拉星铁全量明细，
 *  组 UIGF v4 hkrpg 分区，写进望月 pending.json，由祈愿簿 pendingChunk 自动接住渲染。 */
object GachaLinkSync {
    private const val ENDPOINT = "https://public-operation-hkrpg.mihoyo.com/common/gacha_record/api/getGachaLog"
    private val TYPES = intArrayOf(11, 12, 1, 2) // 角色活动 / 光锥活动 / 常驻 / 新手
    private const val PAGE_SIZE = 20

    data class Result(val ok: Boolean, val count: Int, val message: String)

    fun sync(context: Context): Result {
        val app = context.applicationContext
        val link = GachaLinkCapture.pending(app) ?: return Result(false, 0, "还没截到抽卡链接：先在云游戏里点开跃迁→查看详情→历史记录")
        val base = try {
            val u = URL(link)
            val q = (u.query ?: "").split("&").filter { it.startsWith("authkey=") || it.startsWith("authkey_ver=") || it.startsWith("sign_type=") || it.startsWith("game_biz=") || it.startsWith("lang=") }
            q.joinToString("&")
        } catch (e: Exception) {
            return Result(false, 0, "抽卡链接解析失败：${e.message}")
        }
        if (!base.contains("authkey=")) return Result(false, 0, "链接里没有 authkey")
        val list = JSONArray()
        for (t in TYPES) {
            var page = 1
            var endId = "0"
            while (true) {
                val url = "$ENDPOINT?$base&gacha_type=$t&page=$page&size=$PAGE_SIZE&end_id=$endId"
                val body = try {
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.requestMethod = "GET"; c.connectTimeout = 10000; c.readTimeout = 15000
                    c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
                    val text = BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { it.readText() }
                    c.disconnect(); JSONObject(text)
                } catch (e: Exception) {
                    return Result(false, list.length(), "接口请求失败：${e.message}")
                }
                if (body.optInt("retcode", -1) != 0) {
                    val msg = body.optString("message", "")
                    if (msg.contains("authkey", true) || msg.contains("timeout", true)) return Result(false, list.length(), "authkey 已过期：回云游戏重新打开一次历史记录")
                    return Result(false, list.length(), "官方返回 retcode=${body.optInt("retcode", -1)} $msg")
                }
                val rows = body.optJSONObject("data")?.optJSONArray("list") ?: JSONArray()
                for (i in 0 until rows.length()) {
                    val r = rows.getJSONObject(i)
                    list.put(JSONObject().apply {
                        put("gacha_type", t)
                        for (k in r.keys()) put(k, r.get(k))
                    })
                }
                if (rows.length() < PAGE_SIZE) break
                endId = rows.getJSONObject(rows.length() - 1).optString("id", "0")
                page++
                if (page > 100) break
                Thread.sleep(120) // 官方有频率限制，别连点
            }
        }
        val uigf = JSONObject().apply {
            put("info", JSONObject().apply {
                put("version", "v4.0"); put("lang", "zh-cn"); put("export_timestamp", System.currentTimeMillis() / 1000)
            })
            put("hkrpg", JSONArray().apply {
                put(JSONObject().apply { put("uid", ""); put("list", list); put("timezone", 8) })
            })
        }
        java.io.File(app.filesDir, "mg-wish-pending.json").writeText(uigf.toString())
        GachaLinkCapture.clear(app)
        MiyousheLog.write("gacha.sync.done count=" + list.length())
        return Result(true, list.length(), "已拉到 ${list.length()} 条，祈愿簿会自动接住")
    }
}
