package top.m7a.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

private const val WISH_URL = "file:///android_asset/moongazer/index.html"
private const val FXQ_URL = "https://feixiaoqiu.com"
private const val WISH_PENDING = "mg-wish-pending.json"

private const val HOOK_JS = """
(function(){if(window.__M7A_HOOKED__)return;window.__M7A_HOOKED__=true;
var lastBlob=null;var oc=URL.createObjectURL;URL.createObjectURL=function(o){
try{if(o instanceof Blob)lastBlob=o}catch(e){}return oc.apply(this,arguments)};
var ck=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){
try{var d=this.getAttribute('download')||'',h=this.getAttribute('href')||'';
if(d&&((d.toLowerCase().indexOf('.json')>=0)||h.indexOf('blob:')===0)){var b=lastBlob;
if(b){var fr=new FileReader();fr.onload=function(){var s=String(fr.result||'');
if(s.charAt(0)!=='{'&&s.charAt(0)!=='[')return;var C=60000;
var n=Math.ceil(s.length/C)||1;for(var i=0;i<n;i++){window.MgBridge.pushChunk(i,n,s.slice(i*C,(i+1)*C))}
window.MgBridge.pushDone(d||'uigf.json')};fr.readAsText(b,'utf-8');return}}}
catch(e){}return ck.apply(this,arguments)}})()
"""

/**
 * 「抽卡查询」Tab：望月纪元谱的本地 HTML 直接铺满内容区，只留底部导航栏。
 * 和独立 APK 用的是同一份 assets/moongazer 网页，桥接口按 MgBridge 原样复刻。
 */
@Composable
internal fun WishScreen() {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context -> createWishWebView(context) },
    )
}

@SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
private fun createWishWebView(context: Context): WebView = WebView(context).apply {
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        allowFileAccess = true
        allowContentAccess = true
        useWideViewPort = true
        loadWithOverviewMode = false
        setSupportZoom(false)
        cacheMode = WebSettings.LOAD_DEFAULT
    }
    webChromeClient = WebChromeClient()
    val bridge = WishBridge(context, this)
    addJavascriptInterface(bridge, "MgBridge")
    setDownloadListener { url, _, _, _, _ ->
        com.example.moongazer.MgLog.w(context, "EXPORT", "DownloadListener 触发 url=$url internalMode=${bridge.isInternal()}")
        android.widget.Toast.makeText(
            context,
            if (bridge.isInternal()) "导出走的是直链下载，请用下载通知接住" else "请用页面里的「导出 UIGF」按钮，它会直接写出文件",
            android.widget.Toast.LENGTH_LONG,
        ).show()
    }
    webViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView?, url: String?) {
            if (url?.contains("feixiaoqiu.com") == true && bridge.isInternal()) {
                view?.evaluateJavascript(HOOK_JS, null)
            }
        }
    }
    loadUrl(WISH_URL)
}

/** 网页侧只认这几个方法名，缺一个对应的入口就会静默失效。 */
private class WishBridge(private val context: Context, private val web: WebView) {
    private val main = Handler(Looper.getMainLooper())
    private var internalMode = false
    private var parts: Array<String?>? = null
    private var pending = ""

    private fun pendingFile() = File(context.filesDir, WISH_PENDING)

    @JavascriptInterface
    fun openInternal(url: String?) {
        if (url == null || !url.contains("feixiaoqiu.com")) return
        internalMode = true
        main.post { web.loadUrl(FXQ_URL) }
    }

    fun isInternal(): Boolean = internalMode

    @JavascriptInterface
    fun openRecordSync() {
        main.post {
            context.startActivity(Intent(context, com.example.moongazer.RecordSyncActivity::class.java))
        }
    }

    @JavascriptInterface
    fun pushChunk(index: Int, total: Int, chunk: String?) {
        if (!internalMode || total <= 0 || total > 2000 || index < 0 || index >= total) return
        synchronized(this) {
            if (parts == null || parts!!.size != total) parts = arrayOfNulls(total)
            if (parts!![index] == null) parts!![index] = chunk ?: ""
        }
    }

    @JavascriptInterface
    fun pushDone(name: String?) {
        if (!internalMode) return
        val joined = synchronized(this) {
            val p = parts ?: return@synchronized ""
            val sb = StringBuilder()
            for (s in p) if (s != null) sb.append(s)
            parts = null
            sb.toString()
        }
        if (!joined.startsWith("{") && !joined.startsWith("[")) return
        pending = joined
        runCatching { pendingFile().writeText(joined) }
        // 接住渲染的同时也留一份真文件，别让「导出」变成自产自销
        com.example.moongazer.MgExport.save(context, joined, "接住-" + (name ?: "uigf.json"))
        main.post {
            internalMode = false
            web.loadUrl(WISH_URL)
        }
    }

    /** 网页「导出 UIGF」：走原生写出真文件，不再用 blob 假下载 */
    @JavascriptInterface
    fun exportFile(text: String?, name: String?) {
        com.example.moongazer.MgLog.i(context, "EXPORT", "网页调用 exportFile name=$name 字节=${text?.length ?: 0}")
        main.post { com.example.moongazer.MgExport.save(context, text, name) }
    }

    @JavascriptInterface
    fun pendingSize(): Int = pending.length

    @JavascriptInterface
    fun pendingChunk(off: Int, len: Int): String {
        if (pending.isEmpty()) {
            pending = runCatching { pendingFile().readText() }.getOrDefault("")
        }
        if (off < 0 || off >= pending.length) return ""
        return pending.substring(off, minOf(pending.length, off + maxOf(1, len)))
    }

    @JavascriptInterface
    fun clearPending() {
        pending = ""
        runCatching { pendingFile().delete() }
    }

    @JavascriptInterface
    fun onDataReady() {
        context.getSharedPreferences("mg", Context.MODE_PRIVATE)
            .edit().putBoolean("has_data", true).apply()
    }

    /** 顶栏一言：file:// 页面跨域拿不到 JSON，由原生侧请求后回传；没网网页用本地兜底句。 */
    @JavascriptInterface
    fun hitokoto() {
        Thread {
            val url = "https://v1.hitokoto.cn/?encode=json&charset=utf-8&max_length=30&c=a&c=b&c=c&c=d&c=e&c=f&c=g&c=h&c=i&c=k&c=l"
            var done = false
            try {
                for (attempt in 0 until 4) {
                    if (done) break
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.requestMethod = "GET"
                    c.connectTimeout = 8000
                    c.readTimeout = 10000
                    c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
                    try {
                        val text = BufferedReader(InputStreamReader(c.inputStream, StandardCharsets.UTF_8)).use { it.readText() }
                        val o = JSONObject(text)
                        val hit = o.optString("hitokoto", "").trim()
                        if (hit.isNotEmpty() && hit.any { it.code in 0x4e00..0x9fff }) {
                            val js = "window.__hitokoto($o)"
                            main.post { web.evaluateJavascript(js, null) }
                            done = true
                        }
                    } finally { c.disconnect() }
                    Thread.sleep(250)
                }
            } catch (_: Exception) {
            }
        }, "m7a-hitokoto").start()
    }

    @JavascriptInterface
    fun toast(text: String?) {
        main.post { android.widget.Toast.makeText(context, text ?: "", android.widget.Toast.LENGTH_SHORT).show() }
    }
}
