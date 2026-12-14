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
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.random.Random

/** 战绩走米游社官方接口的结构化数据，画成「角色 + 武器」图卡，不再抄页面上的一串数字。 */
internal enum class RecordGame(val label: String, val biz: String, val roleUrl: String, val detailPath: String) {
    GENSHIN("原神", "hk4e_cn", "https://api-takumi.mihoyo.com/binding/api/getUserGameRolesByCookie", "game_record/app/genshin/api/characters"),
    STARRAIL("崩坏：星穹铁道", "hkrpg_cn", "https://api-takumi.mihoyo.com/binding/api/getUserGameRolesByCookie", "game_record/app/hkrpg/api/avatar/info"),
    ZZZ("绝区零", "nap_cn", "https://api-takumi.mihoyo.com/binding/api/getUserGameRolesByCookie", "event/game_record_zzz/api/zzz/avatars"),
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
)

private const val RECORD_BASE = "https://api-takumi-record.mihoyo.com/"

@Composable
internal fun RecordScreen() {
    val context = LocalContext.current
    var game by remember { mutableStateOf(RecordGame.GENSHIN) }
    var view by remember { mutableStateOf(RecordView()) }
    LaunchedEffect(game) {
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

private fun ds(salt: String): String {
    val t = System.currentTimeMillis() / 1000
    val r = Random.nextInt(100000, 200000).toString()
    return "$t,$r," + md5("salt=$salt&t=$t&r=$r")
}

private fun get(context: Context, url: String, cookie: String, salt: String, version: String, fp: String): JSONObject {
    val c = URL(url).openConnection() as HttpURLConnection
    c.requestMethod = "GET"
    c.connectTimeout = 10000
    c.readTimeout = 15000
    c.setRequestProperty("Cookie", cookie)
    c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
    c.setRequestProperty("x-rpc-client_type", "5")
    c.setRequestProperty("x-rpc-app_version", version)
    c.setRequestProperty("x-rpc-device_fp", fp)
    c.setRequestProperty("DS", ds(salt))
    c.setRequestProperty("Referer", "https://webstatic.mihoyo.com/")
    try {
        val body = c.inputStream.bufferedReader().use { it.readText() }
        return JSONObject(body)
    } finally { c.disconnect() }
}

private fun loadRecord(context: Context, game: RecordGame): RecordView {
    val p = context.getSharedPreferences("hoyo-config", Context.MODE_PRIVATE)
    val cookie = p.getString("cookie", "") ?: ""
    val salt = p.getString("salt", "") ?: ""
    val version = p.getString("app_version", "") ?: ""
    val fp = p.getString("device_fp", "") ?: ""
    if (cookie.isBlank() || !cookie.contains("token")) {
        return RecordView(message = context.getString(R.string.record_need_login))
    }
    return try {
        val roles = get(context, "${game.roleUrl}?game_biz=${game.biz}", cookie, salt, version, fp)
        if (roles.optInt("retcode", -1) != 0) {
            return RecordView(message = "米游社返回 retcode=${roles.optInt("retcode", -1)}：${roles.optString("message")}")
        }
        val list = roles.optJSONObject("data")?.optJSONArray("list")
        val role = list?.optJSONObject(0)
        val uid = role?.optString("game_uid", "") ?: ""
        val region = role?.optString("region", "") ?: ""
        val nickname = role?.optString("nickname", "") ?: ""
        if (uid.isEmpty()) return RecordView(message = context.getString(R.string.record_no_role))
        val query = if (region.isEmpty()) "role_id=$uid" else "role_id=$uid&server=$region"
        val detail = get(context, RECORD_BASE + game.detailPath + "?" + query, cookie, salt, version, fp)
        if (detail.optInt("retcode", -1) != 0) {
            return RecordView(uid = uid, nickname = nickname,
                message = "战绩接口 retcode=${detail.optInt("retcode", -1)}：${detail.optString("message")}")
        }
        val avatars = parseAvatars(detail)
        RecordView(uid = uid, nickname = nickname, avatars = avatars,
            message = if (avatars.isEmpty()) context.getString(R.string.record_no_avatar)
                      else context.getString(R.string.record_summary_ready) + " ${avatars.size}")
    } catch (error: Exception) {
        RecordView(message = "读取战绩失败：${error.message}")
    }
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
            val o = array.optJSONObject(i) ?: continue
            val weapon = o.optJSONObject("weapon") ?: o.optJSONObject("equipment")
            val name = o.optString("name", "").ifEmpty { o.optString("avatar_name", "") }
            if (name.isEmpty()) continue
            out += RecordAvatar(
                name = name,
                level = o.optString("level", "?"),
                rarity = o.optInt("rarity", o.optInt("rank", 0)),
                icon = o.optString("icon", "").ifEmpty { o.optString("image", "") },
                weapon = weapon?.optString("name", "") ?: "",
                weaponIcon = weapon?.optString("icon", "") ?: "",
            )
        }
        if (out.isNotEmpty()) break
    }
    return out
}
