package top.m7a

/** 本轮步骤时间线：把 run.json 里已经存在的 steps 变成可直接展示的行。 */
internal data class TimelineRow(
    val name: String,
    val statusKey: String,
    val detail: String?,
    val durationText: String?,
    val skipped: Boolean,
)

internal fun formatStepDuration(durationMs: Long?): String? {
    if (durationMs == null || durationMs < 0) return null
    val seconds = durationMs / 1000.0
    return when {
        seconds < 60 -> "%.1f 秒".format(seconds)
        else -> "%d 分 %02d 秒".format((seconds / 60).toInt(), (seconds % 60).toInt())
    }
}

internal fun timelineRows(steps: List<StepResult>): List<TimelineRow> = steps.map { step ->
    val skipped = step.status == StepStatus.DISABLED ||
        (step.status == StepStatus.PENDING && step.startDay != null)
    TimelineRow(
        name = step.name,
        statusKey = step.status.name,
        detail = when {
            step.startDay != null -> "按设置推迟到周 ${step.startDay} 之后"
            step.detail.isNullOrBlank() && step.status == StepStatus.DISABLED -> "本轮未启用，已跳过"
            else -> step.detail
        },
        durationText = formatStepDuration(step.durationMs),
        skipped = skipped,
    )
}
