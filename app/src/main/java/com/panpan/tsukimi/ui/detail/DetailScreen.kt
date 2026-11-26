package com.panpan.tsukimi.ui.detail

import com.panpan.tsukimi.ui.components.trapHorizontalExit
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.panpan.tsukimi.data.bangumi.BgmEpisode
import com.panpan.tsukimi.source.FinderState
import com.panpan.tsukimi.ui.components.CenterMessage
import com.panpan.tsukimi.ui.components.FocusRegistry
import com.panpan.tsukimi.ui.components.LocalFocusRegistry
import com.panpan.tsukimi.ui.components.PillButton
import com.panpan.tsukimi.ui.components.PosterItem
import com.panpan.tsukimi.ui.components.PosterRow
import com.panpan.tsukimi.ui.components.ProgressLine
import com.panpan.tsukimi.ui.components.RestoreFocus
import com.panpan.tsukimi.ui.components.TvCard
import com.panpan.tsukimi.ui.components.focusMemory
import com.panpan.tsukimi.ui.components.leftScrim
import com.panpan.tsukimi.ui.nav.LocalGraph
import com.panpan.tsukimi.ui.nav.LocalNavigator
import com.panpan.tsukimi.ui.nav.Route
import com.panpan.tsukimi.ui.nav.rememberScreenModel
import com.panpan.tsukimi.ui.theme.Dimens
import com.panpan.tsukimi.ui.theme.Palette
import kotlinx.coroutines.flow.MutableStateFlow

@Composable
fun DetailScreen(subjectId: Int) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val model = rememberScreenModel { DetailModel(graph, subjectId) }
    val subject by model.subject.collectAsStateWithLifecycle()
    val episodes by model.episodes.collectAsStateWithLifecycle()
    val error by model.error.collectAsStateWithLifecycle()
    val collection by model.collection.collectAsStateWithLifecycle()
    val watched by model.watched.collectAsStateWithLifecycle()
    val finderFlow by model.finder.collectAsStateWithLifecycle()
    val finder by (finderFlow ?: EMPTY_FINDER).collectAsStateWithLifecycle()
    val related by model.related.collectAsStateWithLifecycle()
    val history by graph.local.history.state.collectAsStateWithLifecycle()
    val record = history.firstOrNull { it.subjectId == subjectId }
    val registry = remember { FocusRegistry() }
    val playFocus = remember { FocusRequester() }
    val captchaFocus = remember { FocusRequester() }
    com.panpan.tsukimi.ui.components.RefocusAfterCaptcha(captchaFocus, playFocus)

    val s = subject
    if (s == null) {
        Box(Modifier.fillMaxSize().background(Palette.Bg)) {
            if (error != null) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error.orEmpty(), color = Palette.TextDim, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(16.dp))
                    PillButton("重试", onClick = { model.load() }, primary = true)
                }
            } else CenterMessage("正在加载…")
        }
        return
    }

    val suggested = remember(episodes, watched, record) { model.suggestedEpisodeIndex() }
    val suggestedEp = episodes.getOrNull(suggested)

    CompositionLocalProvider(LocalFocusRegistry provides registry) {
        Box(Modifier.fillMaxSize().background(Palette.Bg)) {
            AsyncImage(
                model = s.images?.backdrop,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.35f,
                modifier = Modifier.fillMaxSize(),
            )
            Box(Modifier.fillMaxSize().leftScrim())
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(top = Dimens.SafeV + 8.dp, bottom = Dimens.SafeV),
            ) {
                Row(Modifier.padding(horizontal = Dimens.SafeH), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    AsyncImage(
                        model = s.images?.poster,
                        contentDescription = s.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(170.dp, 255.dp).clip(RoundedCornerShape(12.dp)),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(s.displayName, style = MaterialTheme.typography.displaySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (s.nameCn.isNotBlank() && s.name != s.nameCn) {
                            Text(s.name, style = MaterialTheme.typography.titleMedium, color = Palette.TextDim, maxLines = 1)
                        }
                        Text(metaLine(s.rating?.score, s.date, episodes.size.takeIf { it > 0 } ?: s.eps, s.collection?.doing),
                            style = MaterialTheme.typography.titleMedium, color = Palette.Moon)
                        if (s.tags.isNotEmpty()) {
                            Text(s.tags.take(8).joinToString("  ·  ") { it.name }, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, maxLines = 1)
                        }
                        Text(
                            s.summary.replace(Regex("\\s+"), " ").trim(),
                            style = MaterialTheme.typography.bodyLarge, color = Palette.Text.copy(alpha = 0.85f),
                            maxLines = 3, overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            val playLabel = when {
                                episodes.isEmpty() -> "播放"
                                record != null && record.episodeIndex == suggested && record.positionMs > 0 -> "继续 第 ${suggestedEp?.number} 集"
                                suggested > 0 -> "播放 第 ${suggestedEp?.number} 集"
                                else -> "开始播放"
                            }
                            PillButton(
                                playLabel, primary = true, leading = "▶",
                                enabled = episodes.isNotEmpty(),
                                onClick = { nav.push(Route.Player(subjectId, suggested)) },
                                modifier = Modifier.focusMemory("detail/play").focusRequester(playFocus),
                            )
                            PillButton(
                                collection?.let { "♥ ${it.label}" } ?: "♡ 收藏",
                                onClick = { model.cycleCollection() },
                                modifier = Modifier.focusMemory("detail/collect"),
                            )
                        }
                        SourceStatus(finder)
                        if (finder.needsCaptcha.isNotEmpty()) {
                            PillButton(
                                "🔒 ${finder.needsCaptcha.joinToString("、")} 需要验证码 · 去验证",
                                onClick = { graph.rules.find(finder.needsCaptcha.first())?.let { graph.captcha.begin(it) } },
                                modifier = Modifier.focusMemory("detail/captcha").focusRequester(captchaFocus),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
                Text(
                    "剧集（${episodes.size}）",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(start = Dimens.SafeH, bottom = 10.dp),
                )
                val rowState = rememberLazyListState(initialFirstVisibleItemIndex = (suggested - 2).coerceAtLeast(0))
                // 第一次进入剧集行时落在"接着看"的那一集
                val suggestedRequester = remember { FocusRequester() }
                LazyRow(
                    state = rowState,
                    modifier = Modifier.focusRestorer(suggestedRequester).trapHorizontalExit(),
                    contentPadding = PaddingValues(horizontal = Dimens.SafeH, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    itemsIndexed(episodes, key = { _, e -> e.id }) { i, ep ->
                        EpisodeCard(
                            ep = ep,
                            watched = ep.id in watched,
                            current = i == suggested,
                            progress = if (record?.episodeIndex == i) record.progress else null,
                            onClick = { nav.push(Route.Player(subjectId, i)) },
                            modifier = Modifier.focusMemory("detail/ep/$i")
                                .then(if (i == suggested) Modifier.focusRequester(suggestedRequester) else Modifier),
                        )
                    }
                }
                if (related.isNotEmpty()) {
                    Spacer(Modifier.height(20.dp))
                    PosterRow(
                        title = "关联作品",
                        items = related.map { r ->
                            PosterItem(key = "rel-${r.id}", title = r.displayName, image = r.images?.poster?.takeIf { it.isNotBlank() }, subtitle = r.relation)
                        },
                        onClick = { item -> item.key.removePrefix("rel-").toIntOrNull()?.let { nav.push(Route.Detail(it)) } },
                        focusKeyPrefix = "detail/related",
                    )
                    // 海报下面的标题在聚焦放大后也能完整显示
                    Spacer(Modifier.height(48.dp))
                }
            }
        }
    }
    RestoreFocus(registry, defaultKey = "detail/play", ready = episodes.isNotEmpty() || error != null)
}

private fun metaLine(score: Double?, date: String?, eps: Int?, doing: Int?): String = listOfNotNull(
    score?.takeIf { it > 0 }?.let { "★ %.1f".format(it) },
    date?.take(7),
    eps?.takeIf { it > 0 }?.let { "$it 集" },
    doing?.takeIf { it > 0 }?.let { if (it >= 10000) "%.1f万人在看".format(it / 10000f) else "$it 人在看" },
).joinToString("   ")

@Composable
private fun SourceStatus(state: FinderState) {
    val text = when {
        state.totalRules == 0 && state.done -> "没有可用的片源规则：请到「设置 → 片源」同步规则"
        state.totalRules == 0 && state.ranked.isEmpty() -> "正在准备片源…"
        state.ranked.isNotEmpty() -> {
            val top = state.ranked.first()
            "✓ 已找到 ${state.foundCount} 个片源 · 首选 ${top.rule.name}" + (if (top.remembered) "（上次使用）" else "") +
                if (!state.done) " · 仍在搜索 ${state.finishedCount}/${state.totalRules}" else ""
        }
        !state.done -> "正在 ${state.totalRules} 个片源中查找… ${state.finishedCount}/${state.totalRules}"
        else -> "没有在已启用的片源中找到这部番"
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (state.ranked.isNotEmpty()) Palette.Ok else Palette.TextDim,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun EpisodeCard(
    ep: BgmEpisode,
    watched: Boolean,
    current: Boolean,
    progress: Float?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    TvCard(
        onClick = onClick,
        modifier = modifier.width(176.dp).height(96.dp).onFocusChanged { focused = it.isFocused },
        container = if (current) Palette.MoonDim else Palette.Surface,
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "%02d".format(ep.number),
                    style = MaterialTheme.typography.headlineSmall,
                    color = if (current || focused) Palette.Moon else Palette.Text,
                )
                Spacer(Modifier.weight(1f))
                if (watched) Text("✓ 看过", style = MaterialTheme.typography.labelSmall, color = Palette.Ok)
            }
            Text(
                ep.title.ifBlank { ep.airdate },
                style = MaterialTheme.typography.bodySmall,
                color = Palette.TextDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            if (progress != null && progress > 0f) ProgressLine(progress, Modifier.height(4.dp))
        }
    }
}

private val EMPTY_FINDER = MutableStateFlow(FinderState())
