package top.m7a.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.window.DialogProperties
import top.m7a.R

/** 非官方二改版本的免责提示：进入主界面之前必须确认，返回键和点击外部都跳不过。 */
@Composable
internal fun UnofficialDisclaimerDialog(onAccept: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(tr(R.string.disclaimer_title)) },
        text = { Text(tr(R.string.disclaimer_body), style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton(onClick = onAccept) { Text(tr(R.string.disclaimer_accept)) }
        },
    )
}
