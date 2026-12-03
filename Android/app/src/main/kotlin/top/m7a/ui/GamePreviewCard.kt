package top.m7a.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.march7th.deviceservice.protocol.Protocol
import top.m7a.GamePreviewSource
import top.m7a.R
import java.io.IOException
import kotlin.math.min

@Composable
internal fun GamePreviewCard(source: GamePreviewSource, displayId: Int, gameOnVirtualScreen: Boolean) {
    var expanded by remember(source) { mutableStateOf(false) }
    var fullscreen by rememberSaveable(source) { mutableStateOf(false) }
    val title = tr(R.string.home_game_preview)
    val status = tr(if (expanded) R.string.state_expanded else R.string.state_collapsed)
    if (fullscreen) {
        FullscreenPreview(source, displayId, gameOnVirtualScreen, onDismiss = { fullscreen = false })
    }
    PanelCard(padding = PaddingValues(0.dp)) {
        SettingRow(
            title,
            modifier = Modifier.semantics { stateDescription = status },
            icon = M7Icons.Game,
            onClick = { expanded = !expanded },
            trailing = {
                Icon(
                    M7Icons.ExpandMore, null, Modifier.rotate(if (expanded) 180f else 0f),
                    tint = MaterialTheme.colorScheme.outline,
                )
            },
        )
        // 全屏时卡片不再组合预览，保证同一时间只占用一条预览连接。
        if (expanded && !fullscreen) {
            Box {
                GamePreviewImage(source, displayId, gameOnVirtualScreen, highQuality = false)
                OverlayIconButton(
                    M7Icons.Fullscreen,
                    tr(R.string.home_game_preview_fullscreen),
                    Modifier.align(Alignment.TopEnd).padding(8.dp),
                    onClick = { fullscreen = true },
                )
            }
        }
    }
}

@Composable
private fun FullscreenPreview(
    source: GamePreviewSource,
    displayId: Int,
    gameOnVirtualScreen: Boolean,
    onDismiss: () -> Unit,
) {
    val activity = LocalContext.current.findActivity()
    var restoreOrientation by rememberSaveable { mutableStateOf(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) }
    var orientationCaptured by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(activity) {
        if (activity != null && !orientationCaptured) {
            restoreOrientation = activity.requestedOrientation
            orientationCaptured = true
        }
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose {
            activity?.requestedOrientation = restoreOrientation
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val scope = rememberCoroutineScope()
        var layout by remember { mutableStateOf(IntSize.Zero) }
        Box(
            Modifier.fillMaxSize().background(Color.Black)
                .onSizeChanged { layout = it }
                .pointerInput(source, displayId, layout) {
                    val box = layout
                    if (box.width == 0 || box.height == 0) return@pointerInput
                    val scale = min(box.width / 1280f, box.height / 720f)
                    val left = (box.width - 1280f * scale) / 2
                    val top = (box.height - 720f * scale) / 2
                    detectTapGestures { position ->
                        val x = (position.x - left) / scale
                        val y = (position.y - top) / scale
                        if (x in 0f..1280f && y in 0f..720f) {
                            scope.launch { runCatching { source.tap(displayId, x, y) } }
                        }
                    }
                },
        ) {
            GamePreviewImage(
                source, displayId, gameOnVirtualScreen, highQuality = true, darkBackground = true,
                modifier = Modifier.fillMaxSize(),
            )
            OverlayIconButton(
                M7Icons.Close,
                tr(R.string.home_game_preview_fullscreen_hint),
                Modifier.align(Alignment.TopEnd).padding(16.dp),
                onClick = onDismiss,
            )
            Text(
                tr(R.string.home_game_preview_fullscreen_hint),
                Modifier.align(Alignment.BottomCenter).padding(20.dp),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.65f),
            )
        }
    }
}

@Composable
private fun OverlayIconButton(icon: ImageVector, description: String, modifier: Modifier, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = modifier.background(Color.Black.copy(alpha = 0.45f), CircleShape),
    ) {
        Icon(icon, description, tint = Color.White)
    }
}

@Composable
private fun GamePreviewImage(
    source: GamePreviewSource,
    displayId: Int,
    gameOnVirtualScreen: Boolean,
    highQuality: Boolean,
    modifier: Modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
    darkBackground: Boolean = false,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val width = if (highQuality) Protocol.PREVIEW_MAX_WIDTH else Protocol.PREVIEW_WIDTH
    val height = if (highQuality) Protocol.PREVIEW_MAX_HEIGHT else Protocol.PREVIEW_HEIGHT
    var image by remember(source, displayId, gameOnVirtualScreen, highQuality) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(source, displayId, gameOnVirtualScreen, highQuality) { mutableStateOf(false) }
    if (gameOnVirtualScreen) {
        LaunchedEffect(source, displayId, lifecycle, highQuality) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                failed = false
                try {
                    source.collectFrames(displayId, width, height) { frame ->
                        withContext(Dispatchers.Main) { image = frame.asImageBitmap() }
                    }
                } catch (_: IOException) {
                    failed = true
                } finally {
                    image = null
                }
            }
        }
    }
    Box(
        modifier.background(if (darkBackground) Color.Black else MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        val frame = image
        if (frame != null) {
            Image(
                frame, tr(R.string.home_game_preview), Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        } else {
            Text(
                tr(if (failed) R.string.home_game_preview_unavailable else R.string.home_game_preview_waiting),
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = if (darkBackground) Color.White.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
