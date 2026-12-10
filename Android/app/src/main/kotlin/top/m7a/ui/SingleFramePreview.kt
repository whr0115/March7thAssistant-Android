package top.m7a.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import top.m7a.GamePreviewSource
import top.m7a.R

/**
 * 省电档不建常驻取帧连接，只给一个按钮：点一下取一帧、显示完就断。
 * 想瞄一眼游戏在不在时用，比切回均衡档再切回来轻得多。
 */
@Composable
internal fun SingleFramePreviewButton(source: GamePreviewSource?, displayId: Int?) {
    if (source == null || displayId == null) return
    var show by remember { mutableStateOf(false) }
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    OutlinedButton(onClick = {
        frame = null
        failed = false
        show = true
    }) {
        Text(tr(R.string.preview_single_frame_button))
    }
    if (!show) return
    Dialog(
        onDismissRequest = { show = false },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            LaunchedEffect(Unit) {
                val bitmap = runCatching { source.oneFrame(displayId).asImageBitmap() }.getOrNull()
                if (bitmap != null) frame = bitmap else failed = true
            }
            val current = frame
            when {
                current != null -> Image(
                    current, tr(R.string.preview_single_frame_title),
                    Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
                )
                failed -> Text(
                    tr(R.string.preview_single_frame_failed),
                    color = Color.White,
                    modifier = Modifier.padding(24.dp),
                )
                else -> CircularProgressIndicator(color = Color.White)
            }
            IconButton(
                onClick = { show = false },
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
            ) {
                Icon(M7Icons.Close, tr(R.string.preview_single_frame_close), tint = Color.White)
            }
        }
    }
}
