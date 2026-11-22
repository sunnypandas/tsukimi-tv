package com.panpan.tsukimi.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.panpan.tsukimi.ui.theme.Dimens
import com.panpan.tsukimi.ui.theme.Palette

/** 统一的可聚焦卡片：聚焦时放大、月光色描边与光晕，远处也能一眼看到焦点。 */
@Composable
fun TvCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    onLongClick: (() -> Unit)? = null,
    focusedScale: Float = 1.08f,
    container: Color = Palette.Surface,
    content: @Composable BoxScope.() -> Unit,
) {
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = container,
            contentColor = Palette.Text,
            focusedContainerColor = Palette.SurfaceHigh,
            focusedContentColor = Palette.Text,
            pressedContainerColor = Palette.SurfaceHigh,
            pressedContentColor = Palette.Text,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = focusedScale),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = Border(BorderStroke(Dimens.FocusBorder, Palette.Moon), shape = shape),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Palette.Moon.copy(alpha = 0.35f), 10.dp)),
        content = content,
    )
}

data class PosterItem(
    val key: String,
    val title: String,
    val image: String?,
    val subtitle: String = "",
    val badge: String? = null,
    val progress: Float? = null,
)

@Composable
fun PosterCard(
    item: PosterItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = Dimens.PosterW,
    height: Dp = Dimens.PosterH,
) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier.width(width)) {
        TvCard(
            onClick = onClick,
            modifier = Modifier.size(width, height).onFocusChanged { focused = it.hasFocus },
        ) {
            AsyncImage(
                model = item.image,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            item.badge?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF1A1A1A),
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                        .background(Palette.Moon, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
            item.progress?.let { p ->
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp).background(Color(0x66000000))) {
                    Box(Modifier.fillMaxWidth(p.coerceIn(0.02f, 1f)).height(5.dp).background(Palette.Moon))
                }
            }
        }
        Text(
            item.title,
            style = MaterialTheme.typography.titleSmall,
            color = if (focused) Palette.Text else Palette.TextDim,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp),
        )
        if (item.subtitle.isNotEmpty()) {
            Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 带标题的一行海报；行内焦点记忆（上下切行后回到原来的那张）。 */
@Composable
fun PosterRow(
    title: String,
    items: List<PosterItem>,
    onClick: (PosterItem) -> Unit,
    modifier: Modifier = Modifier,
    focusKeyPrefix: String = title,
) {
    Column(modifier.fillMaxWidth()) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            color = Palette.Text,
            modifier = Modifier.padding(start = Dimens.SafeH, bottom = 12.dp),
        )
        // 第一次从上下方进入这一行时落在第一张，而不是几何上最近的那张
        val first = remember { FocusRequester() }
        LazyRow(
            modifier = Modifier.focusRestorer(first).trapHorizontalExit(),
            contentPadding = PaddingValues(horizontal = Dimens.SafeH, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(Dimens.Gap),
        ) {
            itemsIndexed(items, key = { _, it -> it.key }) { i, item ->
                PosterCard(
                    item,
                    onClick = { onClick(item) },
                    modifier = Modifier.focusMemory("$focusKeyPrefix/${item.key}")
                        .then(if (i == 0) Modifier.focusRequester(first) else Modifier),
                )
            }
        }
    }
}

/** 胶囊按钮。primary 为月光色实心。 */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    leading: String? = null,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = ButtonDefaults.shape(RoundedCornerShape(50)),
        colors = ButtonDefaults.colors(
            containerColor = if (primary) Palette.Moon else Palette.SurfaceHigh,
            contentColor = if (primary) Color(0xFF1A1A1A) else Palette.Text,
            focusedContainerColor = if (primary) Color(0xFFFFE6A3) else Palette.Text,
            focusedContentColor = Color(0xFF1A1A1A),
        ),
        scale = ButtonDefaults.scale(focusedScale = 1.06f),
        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
    ) {
        if (leading != null) Text(leading + "  ", style = MaterialTheme.typography.titleMedium)
        Text(text, style = MaterialTheme.typography.titleMedium, maxLines = 1)
    }
}

/** 可选中的小胶囊（时间表星期、收藏分类等），聚焦即选中。 */
@Composable
fun ChoiceChip(
    text: String,
    selected: Boolean,
    onFocusSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvCard(
        onClick = onFocusSelect,
        modifier = modifier.onFocusChanged { if (it.isFocused) onFocusSelect() },
        shape = RoundedCornerShape(50),
        container = if (selected) Palette.MoonDim else Color.Transparent,
        focusedScale = 1.05f,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            color = if (selected) Palette.Moon else Palette.TextDim,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
        )
    }
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text, style = MaterialTheme.typography.headlineSmall, color = Palette.Text)
        trailing()
    }
}

/** 页面底部的渐隐遮罩，用于背景大图上叠文字。 */
fun Modifier.scrim(): Modifier = background(
    Brush.verticalGradient(listOf(Color(0x660E1118), Color(0xCC0E1118), Palette.Bg)),
)

fun Modifier.leftScrim(): Modifier = background(
    Brush.horizontalGradient(listOf(Palette.Bg, Color(0xE60E1118), Color(0x660E1118), Color.Transparent)),
)
