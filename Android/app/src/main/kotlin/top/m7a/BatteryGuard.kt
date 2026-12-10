package top.m7a

/**
 * 低电量守卫：只在打开页面时读一次电量，充电中不算。
 * 高能档 + 电量低于 20% 时给一句建议，绝不擅自替用户切档。
 */
internal const val LOW_BATTERY_PERCENT = 20

internal fun shouldWarnLowBattery(mode: PerformanceMode, percent: Int, charging: Boolean): Boolean =
    mode == PerformanceMode.HIGH_PERFORMANCE && percent in 1 until LOW_BATTERY_PERCENT && !charging
