package top.m7a.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import top.m7a.GachaLinkSync
import kotlin.concurrent.thread

private const val PREF_HOME = "m7a_home_cards"
private const val KEY_NOTICE_DISMISSED = "webcloud_notice_dismissed"

/** 对齐官方首页版式：用哪个游戏 / 首页任务两张并排卡 + 两条只蹦一次、可点叉关掉的信息条。 */
@Composable
internal fun WebCloudHomeCards(openSettings: () -> Unit, openTasks: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREF_HOME, android.content.Context.MODE_PRIVATE) }
    var showNotice by remember { mutableStateOf(!prefs.getBoolean(KEY_NOTICE_DISMISSED, false)) }
    var syncText by remember { mutableStateOf("") }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(modifier = Modifier.weight(1f).clickable(onClick = openSettings)) {
            Column(Modifier.padding(12.dp)) {
                Text("用哪个游戏", style = MaterialTheme.typography.labelLarge)
                Text("网页版", style = MaterialTheme.typography.titleMedium)
            }
        }
        Card(modifier = Modifier.weight(1f).clickable(onClick = openTasks)) {
            Column(Modifier.padding(12.dp)) {
                Text("首页任务", style = MaterialTheme.typography.labelLarge)
                Text("日常", style = MaterialTheme.typography.titleMedium)
                Text("点按更换", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (showNotice) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text("网页版会用掉云·星穹铁道的时长，人多时要排队。切走或锁屏后任务会暂停，离开超过 3 分钟会自动结束本轮并退出云游戏。", style = MaterialTheme.typography.bodySmall)
                    Text("手机版还在完善，运行中可能遇到异常。遇到问题时，点出错提示里的「上报问题」，或在「日志」页点「反馈」。", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                    if (syncText.isNotEmpty()) Text(syncText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                }
                IconButton(onClick = {
                    showNotice = false
                    prefs.edit().putBoolean(KEY_NOTICE_DISMISSED, true).apply()
                }) { Icon(M7Icons.Close, contentDescription = "不再显示") }
            }
        }
    }
}
