package top.m7a.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.m7a.R

/**
 * 点「更新」先测一遍所有线路（阿里云、GitHub 直连、各代理）的延迟。
 * 只把结果摆出来给用户看，由他自己点一条：不自动选最快、不记住 winner、不改下载顺序。
 */
@Composable
internal fun UpdateSourceProbeDialog(
    onSelect: (UpdateSource) -> Unit,
    onDismiss: () -> Unit,
) {
    var latencies by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var probing by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        val probe: suspend (UpdateSource) -> Long? = { candidate ->
            withContext(Dispatchers.IO) { measureMirror(candidate) }
        }
        latencies = probeMirrorLatencies(UpdateSource.entries.toList(), measure = probe)
        probing = false
    }
    val ordered = remember(latencies) { rankMirrors(UpdateSource.entries.toList(), latencies) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.update_probe_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BodyText(tr(R.string.update_probe_hint))
                if (probing) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(tr(R.string.update_probe_running), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    ordered.forEach { item ->
                        val ms = latencies[item.name]
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(role = Role.Button) { onSelect(item) }
                                .padding(horizontal = 4.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(tr(item.title), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                when {
                                    ms != null -> tr(R.string.update_probe_ms, ms)
                                    probing -> tr(R.string.update_probe_wait)
                                    else -> tr(R.string.update_probe_timeout)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (ms != null) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr(R.string.cancel)) } },
    )
}
