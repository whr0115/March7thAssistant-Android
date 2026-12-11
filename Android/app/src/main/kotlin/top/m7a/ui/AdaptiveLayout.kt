package top.m7a.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp

/**
 * 平板 / 折叠屏展开时的版式。
 * 手机（smallestWidth < 600dp）一律保持原样全宽；大屏竖屏把内容限到 720dp 居中；
 * 大屏横屏改用左侧导航栏，内容放宽到 840dp，避免「一整条窄栏靠左、右边大片空白」。
 */
internal data class AppLayout(
    val useRail: Boolean,
    /** null = 不限宽（手机）。 */
    val maxWidthDp: Int?,
)

/** 纯函数，便于 JVM 单测；配置变化由 rememberAppLayout 读 LocalConfiguration。 */
internal fun appLayout(smallestWidthDp: Int, isLandscape: Boolean): AppLayout = when {
    smallestWidthDp < 600 -> AppLayout(useRail = false, maxWidthDp = null)
    isLandscape -> AppLayout(useRail = true, maxWidthDp = 840)
    else -> AppLayout(useRail = false, maxWidthDp = 720)
}

@Composable
internal fun rememberAppLayout(): AppLayout {
    val config = LocalConfiguration.current
    return appLayout(
        config.smallestScreenWidthDp,
        config.orientation == Configuration.ORIENTATION_LANDSCAPE,
    )
}

/** 给页面内容、底部栏统一套一层居中限宽。 */
internal fun Modifier.adaptiveWidth(maxWidthDp: Int?): Modifier =
    if (maxWidthDp == null) this else this.widthIn(max = maxWidthDp.dp)
