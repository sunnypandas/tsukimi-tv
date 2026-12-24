package com.panpan.tsukimi.ui.player

/** 按已缓冲时长的增量计时，续播位置本身不计入进度。 */
internal class StartupBufferTimeout(private val timeoutMs: Long = 20_000L) {
    private var lastProgressMs = 0L
    private var highWaterMs = -1L

    fun reset() {
        highWaterMs = -1L
    }

    fun stalled(nowMs: Long, bufferedMs: Long): Boolean {
        if (highWaterMs < 0 || bufferedMs > highWaterMs) {
            highWaterMs = bufferedMs.coerceAtLeast(0L)
            lastProgressMs = nowMs
        }
        return nowMs - lastProgressMs >= timeoutMs
    }
}
