package com.panpan.tsukimi.ui.player

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import com.panpan.tsukimi.data.danmaku.DanmakuItem
import com.panpan.tsukimi.data.store.DanmakuConfig

/**
 * 轻量弹幕引擎：按播放进度生成弹幕，滚动弹幕按轨道防重叠分配，顶部/底部弹幕固定显示。
 * 时间轴跟随播放器（暂停即静止，拖动进度后重新对齐）。
 */
class DanmakuEngine {
    private class Active(
        val item: DanmakuItem,
        val lane: Int,
        val start: Long,
        val width: Float,
        val mode: Int,
    )

    private var items: List<DanmakuItem> = emptyList()
    private var cursor = 0
    private var lastPos = Long.MIN_VALUE
    private val active = ArrayList<Active>()

    fun setItems(list: List<DanmakuItem>) {
        items = list
        reset()
    }

    fun reset() {
        active.clear()
        lastPos = Long.MIN_VALUE
        cursor = 0
    }

    private fun lowerBound(t: Long): Int {
        var lo = 0
        var hi = items.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (items[mid].timeMs < t) lo = mid + 1 else hi = mid
        }
        return lo
    }

    fun draw(
        canvas: android.graphics.Canvas,
        pos: Long,
        width: Float,
        height: Float,
        cfg: DanmakuConfig,
        fill: Paint,
        stroke: Paint,
    ) {
        if (items.isEmpty()) return
        val scrollDuration = (8000 / cfg.speed).toLong()
        val fixedDuration = 4000L
        // 拖动或回退：重新对齐（回看最近 1.5s 窗口，保证暂停调整或定位后画面上有当前弹幕）
        if (lastPos == Long.MIN_VALUE || pos < lastPos - 300 || pos > lastPos + 2000) {
            active.clear()
            cursor = lowerBound((pos - 1500).coerceAtLeast(0))
        }
        lastPos = pos

        val textSize = fill.textSize
        val lineHeight = textSize * 1.3f
        val lanes = ((height * cfg.area) / lineHeight).toInt().coerceAtLeast(1)
        val gap = textSize

        // 移除过期
        active.removeAll { a ->
            val d = if (a.mode == 1) scrollDuration else fixedDuration
            pos - a.start > d || pos < a.start
        }

        // 生成新弹幕
        while (cursor < items.size && items[cursor].timeMs <= pos) {
            val d = items[cursor++]
            if (pos - d.timeMs > 1500) continue
            if (active.size >= cfg.maxOnScreen) continue
            val mode = when (d.mode) { 4 -> 4; 5 -> 5; else -> 1 }
            if (mode == 4 && !cfg.showBottom) continue
            if (mode == 5 && !cfg.showTop) continue
            val w = fill.measureText(d.text)
            val lane = when (mode) {
                1 -> findScrollLane(pos, w, width, lanes, scrollDuration, gap)
                else -> findFixedLane(mode, lanes)
            } ?: continue
            active += Active(d, lane, d.timeMs.coerceAtMost(pos), w, mode)
        }

        // 绘制
        val baseAlpha = (cfg.opacity * 255).toInt().coerceIn(10, 255)
        for (a in active) {
            val elapsed = (pos - a.start).coerceAtLeast(0)
            val x = when (a.mode) {
                1 -> width - elapsed.toFloat() / scrollDuration * (width + a.width)
                else -> (width - a.width) / 2f
            }
            val y = when (a.mode) {
                4 -> height - (a.lane + 0.3f) * lineHeight
                else -> (a.lane + 1) * lineHeight - (lineHeight - textSize) / 2f
            }
            fill.color = if (cfg.showColored) a.item.color else android.graphics.Color.WHITE
            fill.alpha = baseAlpha
            stroke.alpha = baseAlpha
            if (stroke.strokeWidth > 0f) canvas.drawText(a.item.text, x, y, stroke)
            canvas.drawText(a.item.text, x, y, fill)
        }
    }

    private fun findScrollLane(pos: Long, w: Float, width: Float, lanes: Int, duration: Long, gap: Float): Int? {
        val vNew = (width + w) / duration
        for (lane in 0 until lanes) {
            val last = active.lastOrNull { it.mode == 1 && it.lane == lane } ?: return lane
            val vLast = (width + last.width) / duration
            val elapsed = (pos - last.start).toFloat()
            val tail = width - elapsed * vLast + last.width
            if (tail + gap > width) continue
            // 新弹幕更快时，确认它在前一条离开屏幕前追不上
            if (vNew > vLast) {
                val tExit = tail / vLast
                if (width - vNew * tExit < 0) continue
            }
            return lane
        }
        return null
    }

    private fun findFixedLane(mode: Int, lanes: Int): Int? {
        val used = active.filter { it.mode == mode }.map { it.lane }.toSet()
        return (0 until lanes).firstOrNull { it !in used }
    }
}

/**
 * 弹幕层。[clock] 返回当前播放进度（毫秒）；仅在 [playing] 为 true 时驱动帧循环，暂停时静态绘制避免空转发热。
 */
@Composable
fun DanmakuLayer(
    items: List<DanmakuItem>,
    config: DanmakuConfig,
    clock: () -> Long,
    modifier: Modifier = Modifier,
    playing: Boolean = true,
) {
    val engine = remember { DanmakuEngine() }
    val density = LocalDensity.current
    val textPx = with(density) { (26.sp * config.fontScale).toPx() }
    val fill = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD } }
    val stroke = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            style = Paint.Style.STROKE
            color = android.graphics.Color.BLACK
            strokeJoin = Paint.Join.ROUND
        }
    }
    fill.textSize = textPx
    stroke.textSize = textPx
    stroke.strokeWidth = with(density) { config.strokeWidth * 0.5f * this.density }

    LaunchedEffect(items) { engine.setItems(items) }
    LaunchedEffect(config.fontScale, config.area, config.speed) { engine.reset() }

    if (!config.enabled || items.isEmpty()) return
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(playing) {
        if (!playing) {
            frame++
            return@LaunchedEffect
        }
        while (true) withFrameMillis { frame = it }
    }
    val offsetMs = (config.offsetSeconds * 1000).toLong()
    Canvas(modifier.fillMaxSize()) {
        frame // 每帧重绘
        drawIntoCanvas { c ->
            engine.draw(c.nativeCanvas, clock() - offsetMs, size.width, size.height, config, fill, stroke)
        }
    }
}
