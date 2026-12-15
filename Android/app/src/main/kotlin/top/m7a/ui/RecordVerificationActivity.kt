package top.m7a.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import com.example.moongazer.MgLog
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * 风控不再甩给用户：本 Activity 自己接住 1034/10035/10041 的完整上下文，
 * 走 createVerification → 极验 → verifyVerification → 用同一条原请求重发。
 *
 * 关键上下文：x-rpc-challenge_path 是失败请求的 path，x-rpc-challenge_trace 是
 * 失败响应头的 x-trace-id；换一条请求、换一个 trace 都过不了。
 */
class RecordVerificationActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var web: WebView
    private var pending: RecordPending? = null
    @Volatile private var busy = false

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply {
            setPadding(28, 28, 28, 24)
            textSize = 15f
            text = "正在准备验证…"
        }
        box.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 " +
                "Chrome/120 Mobile Safari/537.36 miHoYoBBS/$RECORD_APP_VERSION"
        }
        web.webViewClient = object : WebViewClient() {
            override fun onReceivedError(view: WebView, code: Int, desc: String, url: String) {
                say("极验页面加载失败（$code $desc），检查网络后返回重试")
            }
        }
        web.addJavascriptInterface(Bridge(), "M7ABridge")
        box.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(box)

        pending = RecordRisk.pending
        if (pending == null) {
            fail("没有待验证的原请求。回到战绩页重新切一次游戏，让它再触发一次即可。")
            return
        }
        MgLog.i(this, "VERIFY", "开始验证 path=${pending!!.path} trace=${pending!!.traceId.take(16)}")
        say("正在向米哈游服务器申请验证挑战…")
        web.loadUrl("file:///android_asset/record_verify.html")
        thread(name = "m7a-verify") { create() }
    }

    private fun say(text: String) = runOnUiThread { status.text = text }

    private fun fail(text: String) {
        MgLog.e(this, "VERIFY", text)
        say(text)
        setResult(RESULT_CANCELED)
    }

    /** 申请挑战，headers 必须带上原请求 path 和原响应的 x-trace-id。 */
    private fun create() {
        val p = pending ?: return
        try {
            val headers = challengeHeaders(p)
            val resp = request(this, CREATE_VERIFICATION_URL, "GET", "", RecordDs.DS2,
                p.cookie, p.salt, RECORD_APP_VERSION, p.fp, p.recordSalt, headers)
            val code = resp.json.optInt("retcode", -1)
            MgLog.i(this, "VERIFY", "createVerification retcode=$code msg=${resp.json.optString("message")}")
            if (code != 0) { fail("申请验证挑战失败（retcode=$code）：${resp.json.optString("message")}"); return }
            val data = resp.json.optJSONObject("data")
            val gt = data?.optString("gt", "") ?: ""
            val challenge = data?.optString("challenge", "") ?: ""
            if (gt.isEmpty() || challenge.isEmpty()) { fail("createVerification 没返回 gt / challenge"); return }
            runOnUiThread {
                say("已拿到官方挑战，请完成滑块验证；完成后由程序自动重发原请求")
                web.evaluateJavascript(
                    "initCaptcha(${JSONObject.quote(gt)}, ${JSONObject.quote(challenge)})", null)
            }
        } catch (e: Exception) {
            fail("申请验证挑战异常：${e.message}")
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun onVerify(geetestChallenge: String, validate: String, seccode: String) {
            if (busy) return
            busy = true
            say("验证已提交，正在用同一条请求重发…")
            thread(name = "m7a-verify-submit") { submit(geetestChallenge, validate, seccode) }
        }
    }

    private fun submit(geetestChallenge: String, validate: String, seccode: String) {
        val p = pending ?: return
        try {
            val body = JSONObject()
                .put("geetest_challenge", geetestChallenge)
                .put("geetest_validate", validate)
                .put("geetest_seccode", seccode).toString()
            val headers = challengeHeaders(p)
            val v = request(this, VERIFY_VERIFICATION_URL, "POST", body, RecordDs.DS2,
                p.cookie, p.salt, RECORD_APP_VERSION, p.fp, p.recordSalt, headers)
            val vcode = v.json.optInt("retcode", -1)
            MgLog.i(this, "VERIFY", "verifyVerification retcode=$vcode msg=${v.json.optString("message")}")
            if (vcode != 0) { fail("提交验证失败（retcode=$vcode）：${v.json.optString("message")}"); return }
            val token = v.json.optJSONObject("data")?.optString("challenge", "") ?: ""
            if (token.isEmpty()) { fail("verifyVerification 没返回挑战令牌"); return }
            RecordRisk.challengeToken = token
            // 官方头名就是拼错的 chellange，重发时原 URL / body / DS 全部不变。
            val replay = request(this, p.url, p.method, p.body, p.ds,
                p.cookie, p.salt, p.version, p.fp, p.recordSalt,
                mapOf(CHALLENGE_HEADER to token))
            val code = replay.json.optInt("retcode", -1)
            MgLog.i(this, "VERIFY", "重发原请求 retcode=$code path=${p.path}")
            if (code != 0) {
                fail("验证已通过，但原请求仍返回 retcode=$code：${replay.json.optString("message")}。" +
                    "挑战令牌已保留，回到战绩页会自动再试一次。")
                return
            }
            RecordRisk.replay = RecordReplay(replay.json.toString(), p.uid, p.nickname)
            RecordRisk.pending = null
            RecordRisk.challengeToken = null   // 挑战令牌单次使用
            setResult(RESULT_OK)
            runOnUiThread { say("验证完成，正在返回战绩页"); finish() }
        } catch (e: Exception) {
            fail("验证 / 重发异常：${e.message}")
        }
    }

    private fun challengeHeaders(p: RecordPending): Map<String, String> = mapOf(
        "x-rpc-challenge_path" to p.path,
        "x-rpc-challenge_trace" to p.traceId,
    )
}
