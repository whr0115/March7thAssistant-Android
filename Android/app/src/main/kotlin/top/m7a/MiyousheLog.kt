package top.m7a

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 米游社签到 / 战绩的运行日志，统一汇到「日志」Tab 展示。 */
object MiyousheLog {
    private val buffer = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> get() = buffer

    fun log(text: String) {
        if (text.isBlank()) return
        buffer.value = (buffer.value + text).takeLast(300)
    }

    fun clear() { buffer.value = emptyList() }
}
