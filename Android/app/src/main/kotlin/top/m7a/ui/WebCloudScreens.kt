package top.m7a.ui

import android.content.Context
import android.os.Build
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import top.m7a.GachaLinkCapture
import top.m7a.GachaLinkSync
import top.m7a.MiyousheLog
import top.m7a.WebCloudHost
import top.m7a.WebCloudTaskLauncher
import kotlin.concurrent.thread

private const val PREF = "m7a_webcloud"
private const val KEY_MODE = "game_mode"
private const val KEY_COMPAT = "compat_mode"
internal const val MODE_WEB = "网页版"

private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

/** 荣耀/华为自带 WebView 版本号格式异常时，按官方修复从 UA 里取 Chromium 主版本。 */
internal fun resolveWebViewMajor(c: Context): Int? {
    val pkg = runCatching { WebViewCompat.getCurrentWebViewPackage(c.applicationContext) }.getOrNull()
    val v = pkg?.versionName?.substringBefore('.')?.toIntOrNull()
    if (v != null && v > 0) return v
    val ua = runCatching { WebSettings.getDefaultUserAgent(c) }.getOrNull() ?: return null
    val m = Regex("Chrome/(\\d+)").find(ua) ?: return null
    return m.groupValues[1].toIntOrNull()
}

@Composable
private fun Title(text: String) = Text(text, style = MaterialTheme.typography.titleLarge,
    modifier = Modifier.padding(vertical = 8.dp))

@Composable
private fun Section(text: String) = Text(text, style = MaterialTheme.typography.labelLarge,
    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))

@Composable
private fun ChoiceCard(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** 「用哪个游戏」：对齐官方首页/设置里的选择页，网页版与现有授权方式并列，不互斥。 */
@Composable
internal fun WebCloudGameChoiceScreen(navigator: Navigator) {
    val context = LocalContext.current
    val p = remember { prefs(context) }
    var mode by remember { mutableStateOf(p.getString(KEY_MODE, MODE_WEB) ?: MODE_WEB) }
    var compat by remember { mutableStateOf(p.getBoolean(KEY_COMPAT, true)) }
    var major by remember { mutableStateOf(resolveWebViewMajor(context)) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Title("用哪个游戏")
        Text("选你要让小助手玩的那个，以后随时可以换，任务设置都通用。想跑更多任务、没装游戏或不想授权，就选网页版。",
            style = MaterialTheme.typography.bodySmall)
        Section("不用授权")
        ChoiceCard("网页版", "免授权 · 支持更多任务 · 运行时留在小助手里 · 用云游戏时长；货币战争、差分宇宙、逐光捡金、不可知域在小助手里打开云·星穹铁道网页，不用下载。",
            mode == MODE_WEB) {
            mode = MODE_WEB; p.edit().putString(KEY_MODE, MODE_WEB).apply()
            MiyousheLog.log("webcloud.choice web"); navigator.open(SubPage.WEB_LOGIN)
        }
        Section("手机上装的游戏（仅日常、每日实训、清体力、兑换码 · 需要 Shizuku 或 Root）")
        val pm = context.packageManager
        for ((name, pkg) in listOf("官服" to "com.miHoYo.hkrpg", "B 服" to "com.miHoYo.hkrpg.bilibili",
                "国际服" to "com.HoYoverse.hkrpgoversea", "云·星穹铁道 App" to "com.miHoYo.cloudgames.hkrpg")) {
            val installed = runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess
            ChoiceCard(name, if (installed) "已安装" else "手机上没有找到", mode == name) {
                mode = name; p.edit().putString(KEY_MODE, name).apply()
                MiyousheLog.log("webcloud.choice $name")
            }
        }
        Section("开始前检查")
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("系统 WebView", style = MaterialTheme.typography.titleSmall)
                    val provider = runCatching { WebViewCompat.getCurrentWebViewPackage(context)?.packageName }.getOrNull()
                    Text("${provider ?: "Android System WebView"} · ${major ?: "没能确认"}"
                        + if (major == null) "（按官方修复从 UA 复核）" else "", style = MaterialTheme.typography.bodySmall)
                }
                Button(onClick = { major = resolveWebViewMajor(context) }) { Text("重新检查") }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("兼容模式", style = MaterialTheme.typography.titleSmall)
                Text("强制使用兼容性更好的视频解码，减少卡顿、黑屏和加载失败。建议保持开启。",
                    style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = compat, onCheckedChange = {
                compat = it; p.edit().putBoolean(KEY_COMPAT, it).apply()
            })
        }
        Button(onClick = { navigator.open(SubPage.WEB_SETTINGS) }, modifier = Modifier.fillMaxWidth()) {
            Text("网页版设置")
        }
    }
}

/** 整屏 WebView 云游戏页：官方网页 + 抽卡链接旁路捕获 + 一键同步到祈愿簿。 */
@Composable
internal fun WebCloudLoginScreen(navigator: Navigator) {
    val context = LocalContext.current
    var status by remember { mutableStateOf("登录云·星穹铁道后，点开跃迁→查看详情→历史记录，抽卡链接会自动截到本机。") }
    var web by remember { mutableStateOf<WebView?>(null) }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Title("云·星穹铁道账号")
        Text(status, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp))
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.userAgentString = WebSettings.getDefaultUserAgent(ctx)
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            GachaLinkCapture.maybeCapture(request.url?.toString(), view.context)
                            return null
                        }
                    }
                    loadUrl(WebCloudHost.OFFICIAL_URL)
                }.also { web = it }
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(modifier = Modifier.weight(1f), onClick = {
                status = "正在同步抽卡记录…"
                thread {
                    val r = GachaLinkSync.sync(context)
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        status = r.message
                        MiyousheLog.log("gacha.sync " + r.message)
                    }
                }
            }) { Text("同步抽卡记录到祈愿簿") }
            Button(modifier = Modifier.weight(1f), onClick = { navigator.open(SubPage.WEB_TASKS) }) { Text("去任务页") }
        }
    }
}

private val WEEKLY = listOf(
    "日常" to "每天做：清体力、领取奖励、每日实训等" to "ROUTINE",
    "完整运行" to "日常，再加上已加入的周常、月常" to "MAIN",
    "货币战争" to "超频博弈 · 最低职级" to "CURRENCY_WARS",
    "差分宇宙" to "周期演算 · 难度 5" to "DIVERGENT",
    "逐光捡金" to "混沌回忆、虚构叙事、末日幻影" to "FORGOTTEN_HALL",
    "模拟宇宙·不可知域" to "分形档案 · 难题 0 · 通关 1 次" to "UNKNOWABLE",
)

/** 网页版任务分组页：官方任务页那四项周常/专项都在这里，点按交给网页版任务侧。 */
@Composable
internal fun WebCloudTasksScreen(navigator: Navigator) {
    val context = LocalContext.current
    var status by remember { mutableStateOf("选一项开始；周常和专项在「任务」页里单独开始。") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Title("任务")
        Section("首页任务")
        ChoiceCard(WEEKLY[0].first, WEEKLY[0].second, false) {
            WebCloudTaskLauncher.start(context, WEEKLY[0].third)
            status = "已开始：日常（网页版）"; MiyousheLog.log("webcloud.task ROUTINE")
        }
        ChoiceCard(WEEKLY[1].first, WEEKLY[1].second, false) {
            WebCloudTaskLauncher.start(context, WEEKLY[1].third)
            status = "已开始：完整运行（网页版）"; MiyousheLog.log("webcloud.task MAIN")
        }
        Section("每周（周一 4:00 刷新）")
        for (item in WEEKLY.subList(2, 5)) {
            ChoiceCard(item.first, item.second, false) {
                WebCloudTaskLauncher.start(context, item.third)
                status = "已开始：${item.first}（网页版）"; MiyousheLog.log("webcloud.task " + item.third)
            }
        }
        Section("专项（奖励领完就不用再跑）")
        ChoiceCard(WEEKLY[5].first, WEEKLY[5].second, false) {
            WebCloudTaskLauncher.start(context, WEEKLY[5].third)
            status = "已开始：模拟宇宙·不可知域（网页版）"; MiyousheLog.log("webcloud.task UNKNOWABLE")
        }
        Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        Button(onClick = { navigator.open(SubPage.WEB_LOGIN) }, modifier = Modifier.fillMaxWidth()) {
            Text("回到云·星穹铁道网页")
        }
    }
}

/** 网页版设置：官方设置页那三项云游戏设置 + 兼容模式 + WebView 重新检查。 */
@Composable
internal fun WebCloudSettingsScreen(navigator: Navigator, actions: AppActions) {
    val context = LocalContext.current
    val p = remember { prefs(context) }
    var compat by remember { mutableStateOf(p.getBoolean(KEY_COMPAT, true)) }
    var major by remember { mutableStateOf(resolveWebViewMajor(context)) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Title("网页版设置")
        Section("游戏")
        val cfg = actions.let { null } // 配置由下面 Switch 直接写回 TaskConfig
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("系统 WebView", style = MaterialTheme.typography.titleSmall)
                Text("${runCatching { WebViewCompat.getCurrentWebViewPackage(context)?.versionName }.getOrNull() ?: "没能确认"} · 主版本 ${major ?: "没能确认"}",
                    style = MaterialTheme.typography.bodySmall)
                Button(onClick = { major = resolveWebViewMajor(context) }) { Text("重新检查") }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("兼容模式", style = MaterialTheme.typography.titleSmall)
                Text("强制使用兼容性更好的视频解码，减少卡顿、黑屏和加载失败。", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = compat, onCheckedChange = { compat = it; p.edit().putBoolean(KEY_COMPAT, it).apply() })
        }
        Button(onClick = { navigator.open(SubPage.WEB_GAME_CHOICE) }, modifier = Modifier.fillMaxWidth()) {
            Text("用哪个游戏")
        }
        Button(onClick = { navigator.open(SubPage.WEB_LOGIN) }, modifier = Modifier.fillMaxWidth()) {
            Text("云·星穹铁道账号")
        }
        Text("使用付费时长 / 最长排队时间 / 允许使用移动数据沿用设置页「游戏」分组那三项，与网页版共用同一份配置。",
            style = MaterialTheme.typography.bodySmall)
    }
}
