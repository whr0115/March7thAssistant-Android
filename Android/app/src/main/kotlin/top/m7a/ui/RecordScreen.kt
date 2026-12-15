package top.m7a.ui

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.m7a.R
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import kotlin.random.Random

private const val ROLE_URL = "https://api-takumi.mihoyo.com/binding/api/getUserGameRolesByCookie"

/** 每家战绩端点的请求方式不一样，写错方法或路径会直接 404。 */
internal enum class RecordDs { DS1, DS2, NONE }

/** 战绩走米游社官方接口的结构化数据，画成「角色 + 武器」图卡，不再抄页面上的一串数字。 */
internal enum class RecordGame(
    val label: String, val biz: String, val detailUrl: String,
    val method: String, val ds: RecordDs,
) {
    // 原神角色列表是 POST /character（单数），body 里 character_ids 传空数组即拿全部角色。
    GENSHIN("原神", "hk4e_cn",
        "https://api-takumi-record.mihoyo.com/game_record/app/genshin/api/character", "POST", RecordDs.DS2),
    STARRAIL("崩坏：星穹铁道", "hkrpg_cn",
        "https://api-takumi-record.mihoyo.com/game_record/app/hkrpg/api/avatar/info", "GET", RecordDs.DS2),
    // 绝区零战绩角色走养成计算器的活动接口，参数是 uid / region，且不需要 DS；旧的 /zzz/avatars 已下线。
    ZZZ("绝区零", "nap_cn",
        "https://api-takumi.mihoyo.com/event/nap_cultivate_tool/user/avatar_basic_list", "GET", RecordDs.NONE),
    ;

    val roleUrl: String get() = ROLE_URL
}

/** 拼出详情请求的 URL 与 POST body；绝区零的参数名与另外两家不同。 */
internal fun recordRequest(game: RecordGame, uid: String, region: String): Pair<String, String> = when (game) {
    RecordGame.GENSHIN -> game.detailUrl to
        """{"character_ids":[],"role_id":"$uid","server":"$region"}"""
    RecordGame.STARRAIL -> "${game.detailUrl}?role_id=$uid&server=$region" to ""
    RecordGame.ZZZ -> "${game.detailUrl}?uid=$uid&region=$region" to ""
}

internal data class RecordAvatar(
    val name: String, val level: String, val rarity: Int, val icon: String,
    val weapon: String, val weaponIcon: String,
)

internal data class RecordView(
    val loading: Boolean = false,
    val message: String = "",
    val uid: String = "",
    val nickname: String = "",
    val avatars: List<RecordAvatar> = emptyList(),
    val needsVerification: Boolean = false,
)

/** 触发风控时把「原请求」完整留下来，验证成功后用同一上下文重发。 */
internal data class RecordPending(
    val url: String, val method: String, val body: String, val ds: RecordDs,
    val cookie: String, val salt: String, val version: String, val fp: String,
    val recordSalt: String, val traceId: String, val path: String, val game: RecordGame,
    val uid: String, val nickname: String,
)

internal data class RecordReplay(val json: String, val uid: String, val nickname: String)

internal object RecordRisk {
    @Volatile var pending: RecordPending? = null
    @Volatile var challengeToken: String? = null
    @Volatile var replay: RecordReplay? = null
    fun clear() { pending = null; challengeToken = null; replay = null }
}

internal const val CREATE_VERIFICATION_URL =
    "https://api-takumi-record.mihoyo.com/game_record/app/card/wapi/createVerification?is_high=true"
internal const val VERIFY_VERIFICATION_URL =
    "https://api-takumi-record.mihoyo.com/game_record/app/card/wapi/verifyVerification"
/** 官方挑战令牌的请求头就是拼错的 chellange，写对了反而无效。 */
internal const val CHALLENGE_HEADER = "x-rpc-chellange"
internal fun isRiskCode(code: Int) = code == 1034 || code == 10035 || code == 10041

internal data class RecordResponse(val json: JSONObject, val traceId: String, val path: String)

@Composable
internal fun RecordScreen() {
    val context = LocalContext.current
    var game by remember { mutableStateOf(RecordGame.GENSHIN) }
    var reload by remember { mutableStateOf(0) }
    var view by remember { mutableStateOf(RecordView()) }
    val verifyLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { reload++ }
    LaunchedEffect(game, reload) {
        view = RecordView(loading = true)
        view = withContext(Dispatchers.IO) { loadRecord(context.applicationContext, game) }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        ScreenTitle(tr(R.string.record_title))
        Spacer(Modifier.height(8.dp))
        Segmented(RecordGame.entries.map { it to it.label }, game, onSelect = { game = it })
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (view.uid.isEmpty()) tr(R.string.record_no_role) else "${view.nickname} · ${view.uid}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = {
                context.startActivity(Intent(context, com.example.moongazer.RecordSyncActivity::class.java))
            }) { Text(tr(R.string.record_open_sync)) }
        }
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (view.loading) {
                Notice(tr(R.string.record_loading), tone = Tone.NEUTRAL, icon = M7Icons.Info)
            }
            if (view.message.isNotEmpty()) {
                Notice(view.message, tone = if (view.avatars.isEmpty()) Tone.WARNING else Tone.NEUTRAL, icon = M7Icons.Warning)
            }
            if (view.needsVerification) {
                OutlinedButton(onClick = {
                    verifyLauncher.launch(Intent(context, RecordVerificationActivity::class.java))
                }) { Text("完成验证（程序自动重发）") }
            }
            for (avatar in view.avatars) RecordCard(avatar)
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun RecordCard(avatar: RecordAvatar) {
    PanelCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RemoteImage(avatar.icon, Modifier.size(64.dp).background(MaterialTheme.colorScheme.surfaceVariant))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(avatar.name, style = MaterialTheme.typography.titleMedium)
                Text("Lv.${avatar.level} · ${avatar.rarity} 星", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (avatar.weapon.isNotEmpty()) {
                    Text(avatar.weapon, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (avatar.weaponIcon.isNotEmpty()) {
                RemoteImage(avatar.weaponIcon, Modifier.size(48.dp).background(MaterialTheme.colorScheme.surfaceVariant))
            }
        }
    }
}

@Composable
private fun RemoteImage(url: String, modifier: Modifier) {
    var bitmap by remember(url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(url) {
        if (url.isEmpty()) return@LaunchedEffect
        bitmap = withContext(Dispatchers.IO) {
            runCatching {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 10000
                try { BitmapFactory.decodeStream(c.inputStream) } finally { c.disconnect() }
            }.getOrNull()
        }
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(bmp.asImageBitmap(), null, modifier, contentScale = ContentScale.Crop)
    } else {
        Box(modifier)
    }
}

private fun md5(text: String): String = MessageDigest.getInstance("MD5")
    .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

/** 战绩接口（api-takumi-record）用二代 DS：GET 的 b 为空，q 是按键字母序排好的 query。 */
internal const val RECORD_DS2_SALT = "xV8v4Qu54lUKrEYFZkJhB8cuOh9Asafs"
internal const val RECORD_DS2_SALT_BACKUP = "t0qEgfub6cvueAPgR5m9aQWWVciEer7v"

private fun ds(salt: String): String {
    val t = System.currentTimeMillis() / 1000
    val r = Random.nextInt(100000, 200000)
    return "$t,$r," + md5("salt=$salt&t=$t&r=$r")
}

internal fun sortedQuery(raw: String?): String = (raw ?: "").split('&')
    .filter { it.isNotEmpty() }
    .map { it.substringBefore('=') to it }
    .sortedBy { it.first }
    .joinToString("&") { it.second }

internal fun ds2(salt: String, query: String, body: String = ""): String {
    val t = System.currentTimeMillis() / 1000
    var r = Random.nextInt(100000, 200000)
    if (r == 100000) r = 642367
    return "$t,$r," + md5("salt=$salt&t=$t&r=$r&b=$body&q=$query")
}

private class RecordHttpException(val code: Int, val response: String) : IOException("HTTP $code：${response.take(160)}")

/** 配置里的 device_fp 可能是空的（自动取数跑在登录之前），直接从 Cookie 的 DEVICEFP 兜底。 */
internal fun deviceFpFromCookie(cookie: String): String = cookie.split(';')
    .map { it.trim() }
    .firstOrNull { it.lowercase().startsWith("devicefp=") }
    ?.substringAfter('=').orEmpty()

private const val ZZZ_ACT_PAGE = "https://act.mihoyo.com/zzz/gt/character-builder-h/index.html"

/** 一个请求函数覆盖：角色查询（DS1）、战绩 GET/POST（DS2）、绝区零活动接口（无 DS）。 */
internal fun request(
    context: Context, url: String, method: String, body: String, dsMode: RecordDs,
    cookie: String, salt: String, version: String, fp: String,
    recordSalt: String = RECORD_DS2_SALT,
    extraHeaders: Map<String, String> = emptyMap(),
): RecordResponse {
    val c = URL(url).openConnection() as HttpURLConnection
    c.requestMethod = method
    c.connectTimeout = 10000
    c.readTimeout = 15000
    val effectiveFp = fp.ifEmpty { deviceFpFromCookie(cookie) }
    c.setRequestProperty("Cookie", cookie)
    c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36 miHoYoBBS/$version")
    c.setRequestProperty("x-rpc-client_type", "5")
    c.setRequestProperty("x-rpc-app_version", version)
    c.setRequestProperty("x-rpc-device_fp", effectiveFp)
    c.setRequestProperty("x-rpc-device_id", md5(effectiveFp.ifEmpty { context.packageName }))
    c.setRequestProperty("x-rpc-language", "zh-cn")
    c.setRequestProperty("Accept", "application/json, text/plain, */*")
    c.setRequestProperty("X-Requested-With", "com.mihoyo.hyperion")
    val dsValue = when (dsMode) {
        RecordDs.DS1 -> ds(salt)
        RecordDs.DS2 -> ds2(recordSalt, sortedQuery(URI(url).rawQuery), body)
        RecordDs.NONE -> null
    }
    if (dsValue != null) c.setRequestProperty("DS", dsValue)
    for ((k, v) in extraHeaders) if (v.isNotEmpty()) c.setRequestProperty(k, v)
    // 绝区零养成计算器接口认活动页来源，写根域会被判登录失效。
    c.setRequestProperty("Referer", if (dsMode == RecordDs.NONE) ZZZ_ACT_PAGE else "https://webstatic.mihoyo.com/")
    c.setRequestProperty("Origin", if (dsMode == RecordDs.NONE) "https://act.mihoyo.com" else "https://webstatic.mihoyo.com")
    if (method == "POST") {
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
    }
    try {
        if (method == "POST") c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val response = (if (code in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) throw RecordHttpException(code, response)
        // 风控响应头里的 x-trace-id 是后续 createVerification 的同上下文凭据。
        val trace = c.getHeaderField("x-trace-id") ?: c.getHeaderField("x-rpc-trace-id") ?: ""
        val path = runCatching { URI(url).rawPath }.getOrDefault("")
        return runCatching { RecordResponse(JSONObject(response), trace, path ?: "") }
            .getOrElse { throw RecordHttpException(code, response.take(200)) }
    } finally { c.disconnect() }
}

/**
 * api-takumi-record 的 DS2 盐与 app_version 是绑定的一套（2.75.1），
 * 不能拿 dumpsys 读到的米游社客户端版本（如 2.119.2）混进来；
 * 角色查询走 api-takumi.mihoyo.com 的一代 DS，用扫描出的 salt + 客户端版本。
 */
internal const val RECORD_APP_VERSION = "2.75.1"

private fun loadRecord(context: Context, game: RecordGame): RecordView {
    val p = context.getSharedPreferences("hoyo-config", Context.MODE_PRIVATE)
    val cookie = p.getString("cookie", "") ?: ""
    val salt = p.getString("salt", "") ?: ""
    val installedVersion = p.getString("app_version", "") ?: ""
    val fp = p.getString("device_fp", "") ?: ""
    if (cookie.isBlank() || !cookie.contains("token")) {
        return RecordView(message = context.getString(R.string.record_need_login))
    }
    // 验证页已经用同一条原请求重发成功，直接消费结果，别再打一次同样被风控的请求。
    val replay = RecordRisk.replay
    if (replay != null) {
        RecordRisk.replay = null
        return try { render(context, JSONObject(replay.json), replay.uid, replay.nickname) }
        catch (e: Exception) { RecordView(message = "验证后的数据解析失败：${e.message}") }
    }
    return try {
        val roles = request(context, "${game.roleUrl}?game_biz=${game.biz}", "GET", "",
            RecordDs.DS1, cookie, salt, installedVersion, fp).json
        val roleCode = roles.optInt("retcode", -1)
        if (roleCode != 0) {
            return RecordView(message = "米游社返回 retcode=$roleCode：${roles.optString("message")}")
        }
        val list = roles.optJSONObject("data")?.optJSONArray("list")
        val role = list?.optJSONObject(0)
        val uid = role?.optString("game_uid", "") ?: ""
        val region = role?.optString("region", "") ?: ""
        val nickname = role?.optString("nickname", "") ?: ""
        if (uid.isEmpty()) return RecordView(message = context.getString(R.string.record_no_role))
        val (detailUrl, detailBody) = recordRequest(game, uid, region)
        val configuredSalt = p.getString("record_salt", "")?.takeIf { it.isNotBlank() }
        val salts = when {
            game.ds != RecordDs.DS2 -> listOf(RECORD_DS2_SALT)
            configuredSalt != null -> listOf(configuredSalt)
            else -> listOf(RECORD_DS2_SALT, RECORD_DS2_SALT_BACKUP)
        }
        // 上次验证拿到的挑战令牌是单次的，附加到这次原请求后清掉。
        val token = RecordRisk.challengeToken
        val headers = if (token.isNullOrEmpty()) emptyMap() else mapOf(CHALLENGE_HEADER to token)
        var detail: JSONObject? = null
        var failure: String? = null
        for (candidate in salts) {
            try {
                val resp = request(context, detailUrl, game.method, detailBody, game.ds,
                    cookie, salt, RECORD_APP_VERSION, fp, candidate, headers)
                val d = resp.json
                val code = d.optInt("retcode", -1)
                if (code == 0) { detail = d; break }
                if (isRiskCode(code)) {
                    RecordRisk.pending = RecordPending(detailUrl, game.method, detailBody, game.ds,
                        cookie, salt, RECORD_APP_VERSION, fp, candidate, resp.traceId, resp.path,
                        game, uid, nickname)
                    return RecordView(uid = uid, nickname = nickname, needsVerification = true,
                        message = "战绩接口触发官方风控（retcode=$code）：这是本 App 发出的请求被验，不是账号被封，也不用去米游社 App 里逛。点「完成验证」由程序自己接极验，并保留原请求 path=${resp.path} 与 x-trace-id 重发。")
                }
                failure = recordRetcodeMessage(code, d.optString("message"), game)
                if (code != -10001 && code != -10003) break
            } catch (error: RecordHttpException) {
                failure = "战绩接口 HTTP ${error.code}：${error.response.take(160)}"
            }
        }
        RecordRisk.challengeToken = null
        val result = detail ?: return RecordView(uid = uid, nickname = nickname,
            message = failure ?: "战绩接口暂时没返回数据")
        render(context, result, uid, nickname)
    } catch (error: Exception) {
        RecordView(message = "读取战绩失败：${error.message}")
    }
}

private fun render(context: Context, result: JSONObject, uid: String, nickname: String): RecordView {
    val avatars = parseAvatars(result)
    return RecordView(uid = uid, nickname = nickname, avatars = avatars,
        message = if (avatars.isEmpty()) context.getString(R.string.record_no_avatar)
                  else context.getString(R.string.record_summary_ready) + " ${avatars.size}")
}

/** 把官方 retcode 翻成能照着做的提示，不再把一串 URL 甩给用户。 */
internal fun recordRetcodeMessage(code: Int, message: String, game: RecordGame? = null): String = when {
    code == -10001 || code == -10003 ->
        "战绩接口 DS 签名被拒（retcode=$code）：米游社版本或签名盐可能已轮换，去「登录 / 取数」重新自动获取参数"
    code == 1034 || code == 10035 || code == 10041 ->
        "米游社触发了官方验证码 / 风控（retcode=$code）：这是本 App 发出的请求被验，不是账号问题。点「完成验证」由程序自己接极验并重发原请求，不需要去米游社 App 里操作"
    code == -1 && game == RecordGame.GENSHIN ->
        "原神战绩接口 retcode=-1：当前只有 Web v2 登录态（缺 stoken），原神官方接口不认。去「登录 / 取数」抓抽卡链接取全量记录，或换含 stoken 的完整登录态"
    code == 10001 || code == -100 || code == -111 -> when (game) {
        RecordGame.ZZZ -> "绝区零战绩活动接口判定登录失效（retcode=$code）：Web 登录态可能已过期，且该接口要求活动页设备指纹。去「登录 / 取数」重新登录整页 → 点「读取登录态并关闭」→ 再点「自动获取参数」把 DEVICEFP 填进 device_fp"
        else -> "登录态已失效（retcode=$code）：去「登录 / 取数」重新登录米游社"
    }
    else -> "战绩接口 retcode=$code：${message.ifBlank { "请求未完成" }}"
}

/** 绝区零的稀有度是 S/A/B 字符串，另外两家是数字星级。 */
internal fun rarityOf(o: JSONObject): Int = when (o.optString("rarity", "").uppercase()) {
    "S" -> 5
    "A" -> 4
    "B" -> 3
    else -> o.optInt("rarity", o.optInt("rank", 0))
}

/** 三家接口字段名不一样，统一抽成图卡数据；认不出的字段留空，不把原始数字堆给用户。 */
internal fun parseAvatars(root: JSONObject): List<RecordAvatar> {
    val data = root.optJSONObject("data") ?: return emptyList()
    val arrays = listOfNotNull(
        data.optJSONArray("avatars"), data.optJSONArray("avatar_list"),
        data.optJSONArray("list"), data.optJSONArray("roles"),
    )
    val out = mutableListOf<RecordAvatar>()
    for (array in arrays) {
        for (i in 0 until array.length()) {
            val entry = array.optJSONObject(i) ?: continue
            // 绝区零 avatar_basic_list 的每一项是 {avatar:{...}, unlocked:true, ...}
            if (entry.has("unlocked") && !entry.optBoolean("unlocked", false)) continue
            val o = entry.optJSONObject("avatar") ?: entry
            val weapon = o.optJSONObject("weapon") ?: o.optJSONObject("equipment")
            val name = o.optString("name", "")
                .ifEmpty { o.optString("avatar_name", "") }
                .ifEmpty { o.optString("name_mi18n", "") }
                .ifEmpty { o.optString("full_name_mi18n", "") }
            if (name.isEmpty()) continue
            val icon = o.optString("icon", "")
                .ifEmpty { o.optString("image", "") }
                .ifEmpty { o.optString("hollow_icon_path", "") }
                .ifEmpty { o.optString("group_icon_path", "") }
            out += RecordAvatar(
                name = name,
                level = o.optString("level", "?"),
                rarity = rarityOf(o),
                icon = icon,
                weapon = weapon?.optString("name", "") ?: "",
                weaponIcon = weapon?.optString("icon", "") ?: "",
            )
        }
        if (out.isNotEmpty()) break
    }
    return out
}
