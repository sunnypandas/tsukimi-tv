package com.panpan.tsukimi.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.panpan.tsukimi.data.store.DanmakuConfig
import com.panpan.tsukimi.ui.components.StepperRow
import com.panpan.tsukimi.ui.components.ToggleRow
import kotlin.math.roundToInt

private fun Float.step(delta: Float, min: Float, max: Float) = ((this + delta) * 100).roundToInt().div(100f).coerceIn(min, max)

private val AREAS = listOf(0.25f, 0.5f, 0.75f, 1.0f)

/** 弹幕设置项：播放器内的弹幕面板与设置页共用，全部支持 ◀ ▶ 调节。 */
@Composable
fun DanmakuSettingsList(
    config: DanmakuConfig,
    onChange: (DanmakuConfig) -> Unit,
    modifier: Modifier = Modifier,
    showEnable: Boolean = true,
    showChConvert: Boolean = true,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showEnable) ToggleRow("显示弹幕", config.enabled, { onChange(config.copy(enabled = it)) })
        StepperRow(
            "字号", "${(config.fontScale * 100).roundToInt()}%",
            onDecrease = { onChange(config.copy(fontScale = config.fontScale.step(-0.1f, 0.5f, 3.0f))) },
            onIncrease = { onChange(config.copy(fontScale = config.fontScale.step(0.1f, 0.5f, 3.0f))) },
            hint = "远距离观看可以调大",
        )
        StepperRow(
            "不透明度", "${(config.opacity * 100).roundToInt()}%",
            onDecrease = { onChange(config.copy(opacity = config.opacity.step(-0.1f, 0.1f, 1f))) },
            onIncrease = { onChange(config.copy(opacity = config.opacity.step(0.1f, 0.1f, 1f))) },
        )
        StepperRow(
            "滚动速度", "%.1fx".format(config.speed),
            onDecrease = { onChange(config.copy(speed = config.speed.step(-0.1f, 0.5f, 2.5f))) },
            onIncrease = { onChange(config.copy(speed = config.speed.step(0.1f, 0.5f, 2.5f))) },
        )
        StepperRow(
            "显示区域", areaLabel(config.area),
            onDecrease = { onChange(config.copy(area = AREAS[(AREAS.indexOfFirst { it >= config.area } - 1).coerceAtLeast(0)])) },
            onIncrease = { onChange(config.copy(area = AREAS[(AREAS.indexOfFirst { it >= config.area } + 1).coerceAtMost(AREAS.lastIndex)])) },
        )
        StepperRow(
            "同屏数量", "${config.maxOnScreen} 条",
            onDecrease = { onChange(config.copy(maxOnScreen = (config.maxOnScreen - 20).coerceAtLeast(20))) },
            onIncrease = { onChange(config.copy(maxOnScreen = (config.maxOnScreen + 20).coerceAtMost(300))) },
            hint = "密度过高时自动丢弃放不下的弹幕",
        )
        StepperRow(
            "描边粗细", "%.1f".format(config.strokeWidth),
            onDecrease = { onChange(config.copy(strokeWidth = config.strokeWidth.step(-0.5f, 0f, 6f))) },
            onIncrease = { onChange(config.copy(strokeWidth = config.strokeWidth.step(0.5f, 0f, 6f))) },
        )
        StepperRow(
            "时间偏移", (if (config.offsetSeconds > 0) "+" else "") + "%.1f 秒".format(config.offsetSeconds),
            onDecrease = { onChange(config.copy(offsetSeconds = config.offsetSeconds.step(-0.5f, -30f, 30f))) },
            onIncrease = { onChange(config.copy(offsetSeconds = config.offsetSeconds.step(0.5f, -30f, 30f))) },
            hint = "弹幕比画面早就调大，晚就调小",
        )
        ToggleRow("顶部弹幕", config.showTop, { onChange(config.copy(showTop = it)) })
        ToggleRow("底部弹幕", config.showBottom, { onChange(config.copy(showBottom = it)) })
        ToggleRow("彩色弹幕", config.showColored, { onChange(config.copy(showColored = it)) }, hint = "关闭后全部显示为白色")
        if (showChConvert) StepperRow(
            "简繁转换", listOf("不转换", "转简体", "转繁体")[config.chConvert.coerceIn(0, 2)],
            onDecrease = { onChange(config.copy(chConvert = (config.chConvert + 2) % 3)) },
            onIncrease = { onChange(config.copy(chConvert = (config.chConvert + 1) % 3)) },
            hint = "切换后自动重新加载弹幕",
        )
    }
}

private fun areaLabel(a: Float) = when {
    a <= 0.25f -> "上 1/4"
    a <= 0.5f -> "上半屏"
    a <= 0.75f -> "上 3/4"
    else -> "全屏"
}
