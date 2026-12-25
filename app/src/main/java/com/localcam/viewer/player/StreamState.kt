package com.localcam.viewer.player

sealed interface StreamState {
    data object Idle : StreamState
    data class Connecting(val attempt: Int) : StreamState
    data class Playing(val info: String) : StreamState
    data class Retrying(val attempt: Int, val delayMs: Long, val reason: String) : StreamState
    data class Failed(val reason: String) : StreamState
    data object Ended : StreamState
}

object RetryPolicy {
    const val MAX_ATTEMPTS = 5
    const val CONNECT_TIMEOUT_MS = 12_000L
    fun backoffMs(attempt: Int): Long = minOf(2000L shl (attempt - 1).coerceIn(0, 4), 15_000L)
}
