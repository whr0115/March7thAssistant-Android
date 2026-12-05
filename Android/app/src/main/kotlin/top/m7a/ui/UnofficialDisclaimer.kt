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
internal fun UnofficialDisclaimerDialog(onAccept: () -> Unit, onNever: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(tr(R.string.disclaimer_title)) },
        text = { Text(tr(R.string.disclaimer_body), style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton(onClick = onAccept) { Text(tr(R.string.disclaimer_accept)) }
        },
        dismissButton = {
            TextButton(onClick = onNever) { Text(tr(R.string.disclaimer_never)) }
        },
    )
}

/** 在线兑换码列表出现新码时提示；确认后把新码并入待兑换列表。 */
@Composable
internal fun NewCodesDialog(count: Int, onAccept: () -> Unit, onLater: () -> Unit) {
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text(tr(R.string.new_codes_title)) },
        text = { Text(tr(R.string.new_codes_body, count), style = MaterialTheme.typography.bodyMedium) },
        confirmButton = { TextButton(onClick = onAccept) { Text(tr(R.string.new_codes_accept)) } },
        dismissButton = { TextButton(onClick = onLater) { Text(tr(R.string.new_codes_later)) } },
    )
}
