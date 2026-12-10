package top.m7a

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * 无线调试是 Android 11（API 30）才引入的系统能力，且需要 Wi-Fi 硬件做 mDNS 发现。
 * 两个条件缺一个就把「本机无线调试」档位从引导页隐藏，避免用户白折腾。
 */
internal const val WIRELESS_DEBUGGING_MIN_SDK = 30

internal fun wirelessDebuggingSupported(sdk: Int, hasWifi: Boolean): Boolean =
    sdk >= WIRELESS_DEBUGGING_MIN_SDK && hasWifi

internal fun Context.wirelessDebuggingSupported(): Boolean = wirelessDebuggingSupported(
    Build.VERSION.SDK_INT,
    packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI),
)
