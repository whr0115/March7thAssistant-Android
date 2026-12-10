package top.m7a.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.m7a.R
import top.m7a.RunRecord
import top.m7a.timelineRows

@Composable
private fun timelineStatusLabel(key: String): String = tr(
    when (key) {
        "PENDING" -> R.string.timeline_status_PENDING
        "RUNNING" -> R.string.timeline_status_RUNNING
        "DONE" -> R.string.timeline_status_DONE
        "FAILED" -> R.string.timeline_status_FAILED
        "STOPPED" -> R.string.timeline_status_STOPPED
        else -> R.string.timeline_status_DISABLED
    }
)

/** 每步耗时、跳过原因、失败详情都来自 run.json / RunRecord.steps，不新增常驻记录。 */
@Composable
internal fun RunTimelineScreen(lastRun: RunRecord?, navigator: Navigator) {
    val rows = timelineRows(lastRun?.steps.orEmpty())
    Column(Modifier.fillMaxSize()) {
        SubPageBar(tr(R.string.timeline_title), navigator.back)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (rows.isEmpty()) {
                Notice(tr(R.string.timeline_empty))
            } else {
                BodyText(tr(R.string.timeline_total, rows.size))
                PanelCard(padding = PaddingValues(0.dp)) {
                    rows.forEachIndexed { index, row ->
                        if (index > 0) RowDivider()
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    row.name,
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                StatusPill(
                                    timelineStatusLabel(row.statusKey),
                                    when (row.statusKey) {
                                        "DONE" -> Tone.SUCCESS
                                        "FAILED", "STOPPED" -> Tone.ERROR
                                        "RUNNING" -> Tone.ACTIVE
                                        else -> Tone.NEUTRAL
                                    },
                                )
                            }
                            val bits = buildList {
                                row.durationText?.let { add(tr(R.string.timeline_duration, it)) }
                                if (row.skipped) add(tr(R.string.timeline_skipped))
                                row.detail?.takeIf { it.isNotBlank() }?.let { add(it) }
                            }
                            if (bits.isNotEmpty()) {
                                Text(
                                    bits.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
