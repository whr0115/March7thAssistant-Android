package top.m7a

import android.content.Context
import android.util.Log

/** 云游戏网页里点开跃迁历史时，云端客户端会请求带 authkey 的官方抽卡记录接口。
 *  只旁路记下链接（不拦截、不改请求），随后由 GachaLinkSync 分页拉全量并写入望月 Inbox。 */
object GachaLinkCapture {
    private const val PREF = "m7a_gacha_link"
    private const val KEY = "url"

    fun maybeCapture(url: String?, context: Context) {
        if (url == null) return
        val isGacha = (url.contains("getGachaLog") || url.contains("gacha_record")) && url.contains("authkey=")
        if (!isGacha) return
        val app = context.applicationContext
        app.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, url).apply()
        // 日志只记命中事实，不打印链接本体（authkey 是只读临时凭据）
        Log.i("M7A-GACHA", "authkey 链接已捕获，等待同步")
        MiyousheLog.write("gacha.link.captured")
    }

    fun pending(context: Context): String? =
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null)

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }
}
