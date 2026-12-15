package top.m7a.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.m7a.Json
import top.m7a.MiyousheRunner
import top.m7a.R

internal enum class MiyousheTab { CHECKIN, WISH, RECORD }

/** 望月签到/战绩回传的结果，纯函数便于单测。 */
internal data class MiyousheEntry(val board: String, val ok: Boolean, val reason: String, val lines: List<String>)

internal fun parseMiyousheResult(text: String?): Pair<String?, List<MiyousheEntry>> {
    if (text == null) return null to emptyList()
    val root = runCatching { Json.decode(text) }.getOrNull() as? Map<*, *> ?: return "结果格式不对" to emptyList()
    val error = root["error"] as? String
    val boards = root["boards"] as? List<*> ?: emptyList<Any?>()
    val entries = boards.mapNotNull { item ->
        val map = item as? Map<*, *> ?: return@mapNotNull null
        MiyousheEntry(
            board = map["board"] as? String ?: "",
            ok = map["ok"] as? Boolean ?: false,
            reason = map["reason"] as? String ?: "",
            lines = (map["lines"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList(),
        )
    }
    return error to entries
}


@Composable
internal fun MiyousheScreen(navigator: Navigator, busy: Boolean, checkinOnly: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val runner = remember { MiyousheRunner(context) }
    val logs by runner.lines.collectAsStateWithLifecycle()
    val rawResult by runner.result.collectAsStateWithLifecycle()
    val running by runner.running.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(MiyousheTab.CHECKIN) }
    // 签到专用入口锁死在 CHECKIN，不显示祈愿簿 / 战绩分段。
    val shownTab = if (checkinOnly) MiyousheTab.CHECKIN else tab
    val (error, entries) = parseMiyousheResult(rawResult)

    Column(Modifier.fillMaxSize()) {
        SubPageBar(tr(R.string.miyoushe_title), navigator.back)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!checkinOnly) {
                Segmented(
                    options = listOf(
                        MiyousheTab.CHECKIN to tr(R.string.miyoushe_tab_checkin),
                        MiyousheTab.WISH to tr(R.string.miyoushe_tab_wish),
                        MiyousheTab.RECORD to tr(R.string.miyoushe_tab_record),
                    ),
                    selected = tab,
                    onSelect = { tab = it },
                )
            }
            when (shownTab) {
                MiyousheTab.CHECKIN -> {
                    Text(tr(R.string.miyoushe_checkin_summary), style = MaterialTheme.typography.bodyMedium)
                    TipRow(M7Icons.Shield, tr(R.string.miyoushe_checkin_tip))
                    BigActionButton(
                        text = if (running) tr(R.string.miyoushe_running) else tr(R.string.miyoushe_checkin_start),
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { runner.execute("checkin") }
                            }
                        },
                        enabled = !running && !busy,
                        loading = running,
                        style = ActionStyle.START,
                    )
                    if (running) {
                        BigActionButton(
                            text = tr(R.string.stop), onClick = runner::cancel, style = ActionStyle.PLAIN,
                        )
                    }
                }
                MiyousheTab.WISH -> {
                    Text(tr(R.string.miyoushe_wish_summary), style = MaterialTheme.typography.bodyMedium)
                    PanelCard {
                        SettingRow(
                            tr(R.string.miyoushe_wish_open), icon = M7Icons.Download,
                            summary = tr(R.string.miyoushe_wish_open_summary),
                            onClick = {
                                context.startActivity(
                                    Intent(context, com.example.moongazer.MoongazerActivity::class.java)
                                        .putExtra("m7a_open_mode", "wish")
                                )
                            },
                        )
                        RowDivider()
                        SettingRow(
                            tr(R.string.miyoushe_wish_sync), icon = M7Icons.Bolt,
                            summary = tr(R.string.miyoushe_wish_sync_summary),
                            onClick = { context.startActivity(Intent(context, com.example.moongazer.RecordSyncActivity::class.java)) },
                        )
                    }
                    TipRow(M7Icons.Info, tr(R.string.miyoushe_wish_tip))
                }
                MiyousheTab.RECORD -> {
                    Text(tr(R.string.miyoushe_record_summary), style = MaterialTheme.typography.bodyMedium)
                    BigActionButton(
                        text = if (running) tr(R.string.miyoushe_running) else tr(R.string.miyoushe_record_start),
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { runner.execute("record") }
                            }
                        },
                        enabled = !running && !busy,
                        loading = running,
                    )
                    if (running) {
                        BigActionButton(text = tr(R.string.stop), onClick = runner::cancel, style = ActionStyle.PLAIN)
                    }
                }
            }

            if (busy) Notice(tr(R.string.miyoushe_busy_notice), tone = Tone.WARNING, icon = M7Icons.Warning)
            if (error != null) Notice(error, tone = Tone.ERROR, icon = M7Icons.Warning)
            if (entries.isNotEmpty()) {
                SectionLabel(tr(R.string.miyoushe_result_title))
                for (entry in entries) {
                    PanelCard {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(entry.board, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            StatusPill(
                                if (entry.ok) tr(R.string.miyoushe_ok) else tr(R.string.miyoushe_skip),
                                if (entry.ok) Tone.SUCCESS else Tone.NEUTRAL,
                            )
                        }
                        if (entry.reason.isNotEmpty()) BodyText(entry.reason)
                        for (line in entry.lines.take(40)) {
                            Text(line, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (logs.isNotEmpty()) {
                SectionLabel(tr(R.string.miyoushe_log_title))
                PanelCard {
                    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                        for (line in logs) {
                            Text(line, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
