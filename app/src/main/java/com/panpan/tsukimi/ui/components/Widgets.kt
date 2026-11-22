package com.panpan.tsukimi.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.panpan.tsukimi.ui.nav.LocalGraph
import com.panpan.tsukimi.ui.theme.Palette
import kotlinx.coroutines.delay

/**
 * 设置行：◀ ▶ 直接调整数值（避免遥控器难以操作的滑块）。确认键等同于 ▶。
 */
@Composable
fun StepperRow(
    label: String,
    value: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "",
) {
    TvCard(
        onClick = onIncrease,
        modifier = modifier.fillMaxWidth().onKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
            when (e.key) {
                Key.DirectionLeft -> { onDecrease(); true }
                Key.DirectionRight -> { onIncrease(); true }
                else -> false
            }
        },
        focusedScale = 1.02f,
    ) {
        SettingContent(label, hint) {
            Text("◀", color = Palette.TextDim, style = MaterialTheme.typography.titleMedium)
            Text(
                value,
                style = MaterialTheme.typography.titleMedium,
                color = Palette.Moon,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(120.dp),
            )
            Text("▶", color = Palette.TextDim, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
fun ToggleRow(label: String, checked: Boolean, onToggle: (Boolean) -> Unit, modifier: Modifier = Modifier, hint: String = "") {
    TvCard(
        onClick = { onToggle(!checked) },
        modifier = modifier.fillMaxWidth().onKeyEvent { e ->
            if (e.type == KeyEventType.KeyDown && (e.key == Key.DirectionLeft || e.key == Key.DirectionRight)) {
                onToggle(!checked); true
            } else false
        },
        focusedScale = 1.02f,
    ) {
        SettingContent(label, hint) {
            Text(
                if (checked) "开" else "关",
                style = MaterialTheme.typography.titleMedium,
                color = if (checked) Palette.Moon else Palette.TextDim,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(80.dp)
                    .background(if (checked) Palette.MoonDim else Color(0x22FFFFFF), RoundedCornerShape(50))
                    .padding(vertical = 4.dp),
            )
        }
    }
}

@Composable
fun ActionRow(label: String, value: String = "", onClick: () -> Unit, modifier: Modifier = Modifier, hint: String = "") {
    TvCard(onClick = onClick, modifier = modifier.fillMaxWidth(), focusedScale = 1.02f) {
        SettingContent(label, hint) {
            Text(value, style = MaterialTheme.typography.titleMedium, color = Palette.TextDim)
            Text("  ›", style = MaterialTheme.typography.titleLarge, color = Palette.TextDim)
        }
    }
}

@Composable
private fun SettingContent(label: String, hint: String, trailing: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            if (hint.isNotEmpty()) Text(hint, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
        }
        Row(verticalAlignment = Alignment.CenterVertically) { trailing() }
    }
}

/** 二维码。 */
@Composable
fun QrCode(text: String, size: Dp, modifier: Modifier = Modifier) {
    val bitmap = remember(text) {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 1))
        val bmp = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
        for (x in 0 until matrix.width) for (y in 0 until matrix.height) {
            bmp.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
        bmp.asImageBitmap()
    }
    Image(
        bitmap = bitmap,
        contentDescription = text,
        filterQuality = FilterQuality.None,
        modifier = modifier.size(size).background(Color.White, RoundedCornerShape(8.dp)).padding(6.dp),
    )
}

/** 扫码打开手机控制台的提示块。 */
@Composable
fun ConsoleQr(caption: String, modifier: Modifier = Modifier, size: Dp = 140.dp) {
    val graph = LocalGraph.current
    var address by remember { mutableStateOf(graph.console.address.value) }
    LaunchedEffect(Unit) { graph.console.address.collect { address = it } }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        val a = address
        if (a != null) QrCode(a, size) else Box(Modifier.size(size).background(Palette.Surface, RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f, fill = false)) {
            Text(caption, style = MaterialTheme.typography.titleMedium)
            Text(
                a?.substringBefore("?") ?: "未连接局域网",
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.TextDim,
            )
        }
    }
}

@Composable
fun CenterMessage(text: String, modifier: Modifier = Modifier, sub: String = "") {
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, style = MaterialTheme.typography.titleLarge, color = Palette.TextDim, textAlign = TextAlign.Center)
        if (sub.isNotEmpty()) {
            Spacer(Modifier.size(8.dp))
            Text(sub, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, textAlign = TextAlign.Center)
        }
    }
}

/** 全局轻提示（来自 AppGraph.toast）。 */
@Composable
fun MessageHost(modifier: Modifier = Modifier) {
    val graph = LocalGraph.current
    var message by remember { mutableStateOf<String?>(null) }
    var serial by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        graph.messages.collect {
            message = it
            serial++
        }
    }
    LaunchedEffect(serial) {
        if (message != null) {
            delay(3500)
            message = null
        }
    }
    Box(modifier.fillMaxSize().padding(bottom = 36.dp), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(message != null, enter = fadeIn(), exit = fadeOut()) {
            Text(
                message.orEmpty(),
                style = MaterialTheme.typography.titleMedium,
                color = Palette.Text,
                modifier = Modifier.background(Color(0xE6181D29), RoundedCornerShape(50))
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            )
        }
    }
}

fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, color: Color = Palette.Moon) {
    Box(modifier.fillMaxWidth().background(Color(0x44FFFFFF), RoundedCornerShape(50))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(color, RoundedCornerShape(50)))
    }
}
