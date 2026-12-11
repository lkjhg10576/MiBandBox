package com.lkjhg.bandbox.core.log

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LogDirection { TX, RX, SYS }

data class LogEntry(
    val atMillis: Long,
    val direction: LogDirection,
    val app: String,
    val text: String
)

/**
 * 实时收发日志总线。诊断页只读 [entries]，通信层通过 [add] 写入。
 */
interface LogBus {
    val entries: StateFlow<List<LogEntry>>
    fun add(direction: LogDirection, app: String, text: String)
}

/**
 * 纯内存实现，最多保留 [MAX_ENTRIES] 条（新的在前）。
 */
class InMemoryLogBus : LogBus {

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    override val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    override fun add(direction: LogDirection, app: String, text: String) {
        val entry = LogEntry(
            atMillis = System.currentTimeMillis(),
            direction = direction,
            app = app,
            text = text
        )
        _entries.value = (listOf(entry) + _entries.value).take(MAX_ENTRIES)
    }

    private companion object {
        const val MAX_ENTRIES = 200
    }
}
