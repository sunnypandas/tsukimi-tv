package com.panpan.tsukimi.ui.player

import com.panpan.tsukimi.ui.components.trapHorizontalExit
import com.panpan.tsukimi.ui.components.tryFocus
import android.view.KeyEvent as NativeKeyEvent
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.panpan.tsukimi.data.store.DanmakuProvider
import com.panpan.tsukimi.source.FinderState
import com.panpan.tsukimi.source.RuleStatus
import com.panpan.tsukimi.source.SourceCandidate
import com.panpan.tsukimi.ui.components.ActionRow
import com.panpan.tsukimi.ui.components.ChoiceChip
import com.panpan.tsukimi.ui.components.PillButton
import com.panpan.tsukimi.ui.components.ProgressLine
import com.panpan.tsukimi.ui.components.StepperRow
import com.panpan.tsukimi.ui.components.ToggleRow
import com.panpan.tsukimi.ui.components.TvCard
import com.panpan.tsukimi.ui.components.formatTime
import com.panpan.tsukimi.ui.nav.LocalGraph
import com.panpan.tsukimi.ui.nav.LocalNavigator
import com.panpan.tsukimi.ui.nav.rememberScreenModel
import com.panpan.tsukimi.ui.theme.Dimens
import com.panpan.tsukimi.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class Panel { None, Danmaku, Bottom }
private enum class BottomTab(val label: String) { Episodes("选集"), Sources("换源"), Settings("播放设置") }

private val EMPTY_FINDER = MutableStateFlow(FinderState())
private val SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f)

@Composable
fun PlayerScreen(subjectId: Int, startIndex: Int) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val model = rememberScreenModel { PlayerModel(graph, subjectId, startIndex) }
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val phase by model.phase.collectAsStateWithLifecycle()
    val isPlaying by model.isPlaying.collectAsStateWithLifecycle()
    val danmaku by model.danmaku.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var panel by remember { mutableStateOf(Panel.None) }
    var bottomTab by remember { mutableStateOf(BottomTab.Episodes) }
    var osdShown by remember { mutableStateOf(true) }
    var osdToken by remember { mutableIntStateOf(0) }
    var seekTarget by remember { mutableStateOf<Long?>(null) }
    var lastBack by remember { mutableLongStateOf(0L) }
    val rootFocus = remember { FocusRequester() }
    val lifecycleOwner = LocalLifecycleOwner.current

    // 电视按 Home 键或切到其他应用进入后台时：自动暂停播放并保存进度
    DisposableEffect(lifecycleOwner, model) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) model.onBackgrounded()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val ready = phase is PlayerPhase.Playing || phase is PlayerPhase.Buffering
    val osdVisible = panel == Panel.None && ready && (!isPlaying || osdShown || seekTarget != null)
    fun showOsd() {
        osdShown = true
        osdToken++
    }

    // 播放状态下 OSD 显示满 4 秒后自动收起（事件驱动，不再 250ms 轮询重组整页）
    LaunchedEffect(osdToken, isPlaying, ready) {
        if (osdShown && isPlaying && ready) {
            delay(4000)
            osdShown = false
        }
    }

    // 面板关闭后焦点回到播放器根节点
    LaunchedEffect(panel, phase is PlayerPhase.Error) {
        if (panel != Panel.None || phase is PlayerPhase.Error) return@LaunchedEffect
        repeat(10) {
            if (rootFocus.tryFocus()) return@LaunchedEffect
            withFrameNanos { }
        }
    }

    BackHandler {
        when {
            panel != Panel.None -> panel = Panel.None
            seekTarget != null -> seekTarget = null
            osdVisible && isPlaying -> osdShown = false
            System.currentTimeMillis() - lastBack < 2000 -> nav.pop()
            else -> {
                lastBack = System.currentTimeMillis()
                graph.toast("再按一次返回键退出播放")
            }
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(rootFocus)
            .focusable(enabled = panel == Panel.None && phase !is PlayerPhase.Error)
            .onKeyEvent { e ->
                if (panel != Panel.None || phase is PlayerPhase.Error) return@onKeyEvent false
                val native = e.nativeKeyEvent
                val code = native.keyCode
                val isSeekKey = code == NativeKeyEvent.KEYCODE_DPAD_LEFT || code == NativeKeyEvent.KEYCODE_DPAD_RIGHT
                if (e.type == KeyEventType.KeyUp) {
                    val target = seekTarget
                    if (isSeekKey && target != null) {
                        model.seekTo(target)
                        seekTarget = null
                        showOsd()
                        return@onKeyEvent true
                    }
                    return@onKeyEvent false
                }
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (code) {
                    NativeKeyEvent.KEYCODE_DPAD_CENTER, NativeKeyEvent.KEYCODE_ENTER, NativeKeyEvent.KEYCODE_NUMPAD_ENTER,
                    NativeKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, NativeKeyEvent.KEYCODE_SPACE -> {
                        if (native.repeatCount == 0 && ready) model.togglePlay()
                        showOsd()
                        true
                    }
                    NativeKeyEvent.KEYCODE_MEDIA_PLAY -> { model.player.play(); showOsd(); true }
                    NativeKeyEvent.KEYCODE_MEDIA_PAUSE -> { model.player.pause(); showOsd(); true }
                    NativeKeyEvent.KEYCODE_DPAD_LEFT, NativeKeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (!ready) return@onKeyEvent true
                        val dir = if (code == NativeKeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                        val base = seekTarget ?: model.player.currentPosition
                        // 按住越久跳得越快
                        val factor = (1 + native.repeatCount / 4).coerceAtMost(12)
                        val step = settings.player.seekStepSeconds * 1000L * factor
                        val d = model.duration.value.takeIf { it > 0 } ?: Long.MAX_VALUE
                        seekTarget = (base + dir * step).coerceIn(0, d)
                        showOsd()
                        true
                    }
                    NativeKeyEvent.KEYCODE_DPAD_UP -> { panel = Panel.Danmaku; true }
                    NativeKeyEvent.KEYCODE_DPAD_DOWN -> {
                        bottomTab = if (ready) BottomTab.Episodes else BottomTab.Sources
                        panel = Panel.Bottom
                        true
                    }
                    NativeKeyEvent.KEYCODE_MENU -> { bottomTab = BottomTab.Settings; panel = Panel.Bottom; true }
                    NativeKeyEvent.KEYCODE_MEDIA_NEXT, NativeKeyEvent.KEYCODE_CHANNEL_UP -> { model.next(); true }
                    NativeKeyEvent.KEYCODE_MEDIA_PREVIOUS, NativeKeyEvent.KEYCODE_CHANNEL_DOWN -> { model.previous(); true }
                    NativeKeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { model.seekTo(model.player.currentPosition + 30_000); showOsd(); true }
                    NativeKeyEvent.KEYCODE_MEDIA_REWIND -> { model.seekTo(model.player.currentPosition - 30_000); showOsd(); true }
                    else -> false
                }
            },
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    player = model.player
                    keepScreenOn = true
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                }
            },
            update = { view ->
                view.resizeMode = when (settings.player.resizeMode) {
                    1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize(),
        )

        DanmakuLayer(
            items = danmaku,
            config = settings.danmaku,
            clock = { model.player.currentPosition },
            playing = isPlaying && phase is PlayerPhase.Playing,
        )

        when (val p = phase) {
            is PlayerPhase.LoadingInfo -> StatusOverlay(model, "正在加载番剧信息…", null)
            is PlayerPhase.Resolving -> StatusOverlay(model, "正在为你找片源…", p)
            is PlayerPhase.Error -> ErrorOverlay(
                message = p.message,
                onRetry = { model.retry() },
                onPickSource = { bottomTab = BottomTab.Sources; panel = Panel.Bottom },
                onBack = { nav.pop() },
            )
            PlayerPhase.Buffering -> Text(
                "缓冲中…",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.align(Alignment.Center).background(Color(0x99000000), RoundedCornerShape(12.dp)).padding(horizontal = 20.dp, vertical = 10.dp),
            )
            PlayerPhase.Playing -> {}
        }

        AnimatedVisibility(osdVisible, enter = fadeIn(), exit = fadeOut()) {
            Osd(model, seekTarget, isPlaying)
        }

        AnimatedVisibility(
            panel == Panel.Danmaku,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            DanmakuPanel(model, onChange = { d -> scope.launch { graph.settings.update { it.copy(danmaku = d) } } })
        }

        AnimatedVisibility(
            panel == Panel.Bottom,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            BottomPanel(
                model = model,
                tab = bottomTab,
                onTab = { bottomTab = it },
                onEpisode = { i -> panel = Panel.None; model.playEpisode(i) },
                onSource = { c, road -> panel = Panel.None; model.switchTo(c, road) },
            )
        }
    }
}

@Composable
private fun Osd(model: PlayerModel, seekTarget: Long?, isPlaying: Boolean) {
    val subject by model.subject.collectAsStateWithLifecycle()
    val episodes by model.episodes.collectAsStateWithLifecycle()
    val index by model.episodeIndex.collectAsStateWithLifecycle()
    val position by model.position.collectAsStateWithLifecycle()
    val duration by model.duration.collectAsStateWithLifecycle()
    val buffered by model.buffered.collectAsStateWithLifecycle()
    val playable by model.playable.collectAsStateWithLifecycle()
    val danmakuStatus by model.danmakuStatus.collectAsStateWithLifecycle()
    val speed by model.speed.collectAsStateWithLifecycle()
    val ep = episodes.getOrNull(index)
    val clockFormat = remember { SimpleDateFormat("HH:mm", Locale.CHINA) }
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().align(Alignment.TopStart)
                .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                .padding(horizontal = Dimens.SafeH, vertical = Dimens.SafeV),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${subject?.displayName.orEmpty()}  ·  第 ${ep?.number ?: "-"} 集 ${ep?.title.orEmpty()}",
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(clockFormat.format(Date()), style = MaterialTheme.typography.headlineSmall, color = Palette.TextDim)
            }
            val src = playable?.let { "片源：${it.candidate.key} · ${it.roads.getOrNull(it.roadIndex)?.name.orEmpty()}" }.orEmpty()
            Text(listOf(src, danmakuStatus).filter { it.isNotBlank() }.joinToString("    "), style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
        }
        if (!isPlaying && seekTarget == null) {
            Text(
                "❚❚",
                style = MaterialTheme.typography.displaySmall,
                modifier = Modifier.align(Alignment.Center).background(Color(0x99000000), RoundedCornerShape(50)).padding(horizontal = 26.dp, vertical = 14.dp),
            )
        }
        Column(
            Modifier.fillMaxWidth().align(Alignment.BottomStart)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                .padding(horizontal = Dimens.SafeH, vertical = Dimens.SafeV),
        ) {
            val shown = seekTarget ?: position
            Row(verticalAlignment = Alignment.Bottom) {
                Text(formatTime(shown), style = MaterialTheme.typography.headlineSmall, color = if (seekTarget != null) Palette.Moon else Palette.Text)
                if (seekTarget != null) {
                    val delta = (seekTarget - position) / 1000
                    Text("  (${if (delta >= 0) "+" else ""}${delta}s)", style = MaterialTheme.typography.titleMedium, color = Palette.Moon)
                }
                Spacer(Modifier.weight(1f))
                if (speed != 1.0f) Text("${speed}x   ", style = MaterialTheme.typography.titleMedium, color = Palette.Moon)
                Text(formatTime(duration), style = MaterialTheme.typography.titleMedium, color = Palette.TextDim)
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(6.dp)) {
                ProgressLine(if (duration > 0) buffered.toFloat() / duration else 0f, Modifier.height(6.dp), Color(0x66FFFFFF))
                ProgressLine(if (duration > 0) shown.toFloat() / duration else 0f, Modifier.height(6.dp))
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "OK 暂停/播放    ← → 快退/快进（按住加速）    ↑ 弹幕设置    ↓ 选集/换源    菜单 播放设置",
                style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
            )
        }
    }
}

@Composable
private fun StatusOverlay(model: PlayerModel, title: String, resolving: PlayerPhase.Resolving?) {
    val subject by model.subject.collectAsStateWithLifecycle()
    val episodes by model.episodes.collectAsStateWithLifecycle()
    val index by model.episodeIndex.collectAsStateWithLifecycle()
    val finderFlow by model.finder.collectAsStateWithLifecycle()
    val finder by (finderFlow ?: EMPTY_FINDER).collectAsStateWithLifecycle()
    var now by remember(resolving?.startedAt) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(resolving?.startedAt) {
        if (resolving == null) return@LaunchedEffect
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    Box(Modifier.fillMaxSize().background(Palette.Bg.copy(alpha = 0.92f)), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 620.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, color = Palette.Moon)
            subject?.let { s ->
                val ep = episodes.getOrNull(index)
                Text("${s.displayName}  第 ${ep?.number ?: "-"} 集", style = MaterialTheme.typography.titleLarge)
            }
            if (resolving != null) {
                val secs = (now - resolving.startedAt) / 1000
                Text(
                    "已搜索 ${finder.finishedCount}/${finder.totalRules} 个片源，找到 ${finder.foundCount} 个 · 已用 ${secs}s",
                    style = MaterialTheme.typography.bodyLarge, color = Palette.TextDim,
                )
                val failedNames = resolving.failed.map { it.substringBefore('：') }.toSet()
                resolving.trying.filter { it !in failedNames }.forEach {
                    Text("⋯ 正在解析 $it", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                }
                resolving.failed.takeLast(4).forEach {
                    Text("✗ $it", style = MaterialTheme.typography.bodyMedium, color = Palette.Bad, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("按 ↓ 可以手动选择片源", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun ErrorOverlay(message: String, onRetry: () -> Unit, onPickSource: () -> Unit, onBack: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(message) {
        repeat(10) {
            if (first.tryFocus()) return@LaunchedEffect
            withFrameNanos { }
        }
    }
    Box(Modifier.fillMaxSize().background(Palette.Bg.copy(alpha = 0.94f)), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 680.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("播放不了", style = MaterialTheme.typography.headlineMedium, color = Palette.Bad)
            Text(message, style = MaterialTheme.typography.bodyLarge, color = Palette.Text, maxLines = 8, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PillButton("重试", onClick = onRetry, primary = true, modifier = Modifier.focusRequester(first))
                PillButton("手动选源", onClick = onPickSource)
                PillButton("返回", onClick = onBack)
            }
        }
    }
}

@Composable
private fun DanmakuPanel(model: PlayerModel, onChange: (com.panpan.tsukimi.data.store.DanmakuConfig) -> Unit) {
    val graph = LocalGraph.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val status by model.danmakuStatus.collectAsStateWithLifecycle()
    var matching by remember(settings.danmakuProvider) { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(matching) {
        if (matching) return@LaunchedEffect
        repeat(10) {
            if (first.tryFocus()) return@LaunchedEffect
            withFrameNanos { }
        }
    }
    Column(
        Modifier.fillMaxHeight().width(460.dp).background(Color(0xF0101420))
            .padding(top = Dimens.SafeV, start = 20.dp, end = 28.dp)
            .focusProperties { onExit = { cancelFocusChange() } }
            .focusGroup(),
    ) {
        Text("弹幕", style = MaterialTheme.typography.headlineSmall, color = Palette.Moon)
        Text(status, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 2, modifier = Modifier.padding(bottom = 10.dp))
        if (matching) {
            DanmakuMatch(model, onDone = { matching = false })
            return@Column
        }
        val binding = remember(status, settings.danmakuProvider, settings.danmuApiUrl, settings.danmuApiToken) {
            graph.danmaku.binding(model.subjectId)
        }
        LazyColumn(
            Modifier.focusRestorer(),
            contentPadding = PaddingValues(bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                ToggleRow("显示弹幕", settings.danmaku.enabled, { onChange(settings.danmaku.copy(enabled = it)) }, modifier = Modifier.focusRequester(first))
            }
            item {
                ActionRow(
                    "弹幕来源", binding?.animeTitle ?: "自动匹配",
                    onClick = { matching = true },
                    hint = "从${settings.danmakuProvider.displayName}搜索并选择对应剧集",
                )
            }
            if (binding != null) item { ActionRow("恢复自动匹配", onClick = { model.unbindDanmaku() }) }
            item {
                DanmakuSettingsList(
                    settings.danmaku, onChange, showEnable = false,
                    showChConvert = settings.danmakuProvider == DanmakuProvider.DANDANPLAY,
                )
            }
            item { ActionRow("重新加载弹幕", onClick = { model.reloadDanmaku() }) }
        }
    }
}

/** 在当前弹幕服务中搜索番剧，再选择与当前集对应的分集。 */
@Composable
private fun DanmakuMatch(model: PlayerModel, onDone: () -> Unit) {
    val subject by model.subject.collectAsStateWithLifecycle()
    val results by model.danmakuResults.collectAsStateWithLifecycle()
    val searching by model.danmakuSearching.collectAsStateWithLifecycle()
    val index by model.episodeIndex.collectAsStateWithLifecycle()
    var keyword by remember { mutableStateOf(subject?.displayName.orEmpty()) }
    var anime by remember { mutableStateOf<com.panpan.tsukimi.data.danmaku.DanmakuAnime?>(null) }
    val fieldFocus = remember { FocusRequester() }
    val listFocus = remember { FocusRequester() }
    BackHandler {
        if (anime != null) anime = null else {
            model.danmakuResults.value = null
            onDone()
        }
    }
    LaunchedEffect(Unit) {
        if (model.danmakuResults.value == null) model.searchDanmaku(keyword)
        repeat(10) {
            if (fieldFocus.tryFocus()) return@LaunchedEffect
            withFrameNanos { }
        }
    }
    LaunchedEffect(anime, results) {
        if (anime == null && results.isNullOrEmpty()) return@LaunchedEffect
        repeat(10) {
            if (listFocus.tryFocus()) return@LaunchedEffect
            withFrameNanos { }
        }
    }
    val a = anime
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (a == null) {
            com.panpan.tsukimi.ui.components.TvTextField(
                value = keyword,
                onValueChange = { keyword = it },
                placeholder = "番剧名",
                fieldModifier = Modifier.focusRequester(fieldFocus),
                imeAction = androidx.compose.ui.text.input.ImeAction.Search,
                textStyle = MaterialTheme.typography.titleMedium,
                onSubmit = { model.searchDanmaku(keyword) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(if (searching) "搜索中…" else "搜索", primary = true, onClick = { model.searchDanmaku(keyword) })
                PillButton("返回", onClick = { model.danmakuResults.value = null; onDone() })
            }
            val list = results
            when {
                list == null -> {}
                list.isEmpty() && !searching -> Text("没有搜到，换个名字试试（原名、简称）", color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium)
                else -> LazyColumn(
                    Modifier.focusRestorer(listFocus),
                    contentPadding = PaddingValues(bottom = 40.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(list, key = { _, it -> it.animeId }) { i, item ->
                        ActionRow(
                            item.title, "${item.episodes.size} 集",
                            onClick = { anime = item },
                            modifier = if (i == 0) Modifier.focusRequester(listFocus) else Modifier,
                        )
                    }
                }
            }
        } else {
            Text("《${a.title}》里哪一集对应现在播放的第 ${index + 1} 集？", style = MaterialTheme.typography.titleMedium)
            Text("之后的集数会按同样的顺序对齐。按返回键重新选番。", style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
            val target = index.coerceIn(0, (a.episodes.size - 1).coerceAtLeast(0))
            val state = rememberLazyListState(initialFirstVisibleItemIndex = (target - 2).coerceAtLeast(0))
            LazyColumn(
                Modifier.focusRestorer(listFocus),
                state = state,
                contentPadding = PaddingValues(bottom = 40.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(a.episodes, key = { _, e -> e.episodeId }) { i, e ->
                    ActionRow(
                        "第 ${e.number} 话", e.title.take(24),
                        onClick = { model.bindDanmaku(a, i); onDone() },
                        modifier = if (i == target) Modifier.focusRequester(listFocus) else Modifier,
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomPanel(
    model: PlayerModel,
    tab: BottomTab,
    onTab: (BottomTab) -> Unit,
    onEpisode: (Int) -> Unit,
    onSource: (SourceCandidate, Int?) -> Unit,
) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val episodes by model.episodes.collectAsStateWithLifecycle()
    val index by model.episodeIndex.collectAsStateWithLifecycle()
    val playable by model.playable.collectAsStateWithLifecycle()
    val speed by model.speed.collectAsStateWithLifecycle()
    val series by model.series.collectAsStateWithLifecycle()
    val finderFlow by model.finder.collectAsStateWithLifecycle()
    val finder by (finderFlow ?: EMPTY_FINDER).collectAsStateWithLifecycle()
    val contentFocus = remember { FocusRequester() }
    val tabFocus = remember { FocusRequester() }
    val captchaFocus = remember { FocusRequester() }
    // 验证码弹窗关闭后回到验证码卡片；验证通过后卡片消失，就回到当前片源
    com.panpan.tsukimi.ui.components.RefocusAfterCaptcha(captchaFocus, contentFocus)

    // 面板打开时把焦点放到当前集/当前源；切换 Tab 时焦点留在 Tab 行，按 ↓ 进入内容
    LaunchedEffect(Unit) {
        repeat(15) {
            if (contentFocus.tryFocus()) return@LaunchedEffect
            withFrameNanos { }
        }
        tabFocus.tryFocus()
    }

    Column(
        Modifier.fillMaxWidth().fillMaxHeight(0.6f)
            .background(Brush.verticalGradient(listOf(Color(0xF00E1118), Color(0xFC0E1118))))
            .padding(top = 16.dp, bottom = Dimens.SafeV)
            .focusProperties { onExit = { cancelFocusChange() } }
            .focusGroup(),
    ) {
        Row(Modifier.padding(horizontal = Dimens.SafeH).focusRestorer(tabFocus).trapHorizontalExit().focusGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BottomTab.entries.forEach { t ->
                ChoiceChip(
                    t.label, selected = t == tab, onFocusSelect = { onTab(t) },
                    modifier = if (t == tab) Modifier.focusRequester(tabFocus) else Modifier,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        when (tab) {
            BottomTab.Episodes -> {
                val state = rememberLazyListState(initialFirstVisibleItemIndex = (index - 2).coerceAtLeast(0))
                LazyRow(
                    state = state,
                    modifier = Modifier.focusRestorer(contentFocus).trapHorizontalExit(),
                    contentPadding = PaddingValues(horizontal = Dimens.SafeH, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(episodes, key = { _, e -> e.id }) { i, ep ->
                        TvCard(
                            onClick = { onEpisode(i) },
                            modifier = Modifier.width(150.dp).height(84.dp).then(if (i == index) Modifier.focusRequester(contentFocus) else Modifier),
                            container = if (i == index) Palette.MoonDim else Palette.Surface,
                        ) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Text("%02d".format(ep.number), style = MaterialTheme.typography.headlineSmall, color = if (i == index) Palette.Moon else Palette.Text)
                                Text(ep.title, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            BottomTab.Sources -> {
                val current = playable
                Text(
                    "已搜索 ${finder.finishedCount}/${finder.totalRules} 个片源，找到 ${finder.foundCount} 个" + if (!finder.done) "（搜索中…）" else "",
                    style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
                    modifier = Modifier.padding(horizontal = Dimens.SafeH, vertical = 4.dp),
                )
                val ranked = finder.ranked
                val failed = finder.progress.values.filter { it.status == RuleStatus.Failed || it.status == RuleStatus.NotFound }
                LazyRow(
                    modifier = Modifier.focusRestorer(contentFocus).trapHorizontalExit(),
                    contentPadding = PaddingValues(horizontal = Dimens.SafeH, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(ranked, key = { _, c -> c.key }) { i, c ->
                        val isCurrent = current?.candidate?.key == c.key
                        TvCard(
                            onClick = { onSource(c, null) },
                            modifier = Modifier.width(230.dp).height(100.dp)
                                .then(if (isCurrent || (current == null && i == 0)) Modifier.focusRequester(contentFocus) else Modifier),
                            container = if (isCurrent) Palette.MoonDim else Palette.Surface,
                        ) {
                            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                Text(
                                    (if (isCurrent) "▶ " else "") + c.key + if (c.remembered) " · 上次" else "",
                                    style = MaterialTheme.typography.titleMedium, color = if (isCurrent) Palette.Moon else Palette.Text,
                                )
                                Text(c.title, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val fail = finder.failures[c.key]
                                if (fail != null && !isCurrent) {
                                    Text("✕ $fail", style = MaterialTheme.typography.labelSmall, color = Palette.Bad, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                } else {
                                    Text("匹配 ${(c.match * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
                                }
                            }
                        }
                    }
                    // 搜索时遇到验证码的站点：验证后自动重新搜索
                    itemsIndexed(finder.needsCaptcha, key = { _, n -> "captcha-$n" }) { i, name ->
                        TvCard(
                            onClick = { graph.rules.find(name)?.let { graph.captcha.begin(it) } },
                            modifier = Modifier.width(230.dp).height(100.dp)
                                .then(if (i == 0) Modifier.focusRequester(captchaFocus) else Modifier),
                        ) {
                            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                Text("🔒 $name", style = MaterialTheme.typography.titleMedium)
                                Text("需要验证码", style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
                                Text("按确认键验证", style = MaterialTheme.typography.labelSmall, color = Palette.Moon)
                            }
                        }
                    }
                    // 当前源的其他线路
                    if (current != null && current.roads.size > 1) {
                        itemsIndexed(current.roads, key = { i, _ -> "road-$i" }) { i, road ->
                            TvCard(
                                onClick = { onSource(current.candidate, i) },
                                modifier = Modifier.width(150.dp).height(100.dp),
                                container = if (i == current.roadIndex) Palette.MoonDim else Palette.Surface,
                            ) {
                                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                    Text("线路", style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
                                    Text(road.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                if (failed.isNotEmpty()) {
                    Text(
                        "未找到/失败：" + failed.joinToString("、") { it.ruleName },
                        style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = Dimens.SafeH, vertical = 6.dp),
                    )
                }
            }
            BottomTab.Settings -> {
                LazyColumn(
                    Modifier.padding(horizontal = Dimens.SafeH).widthIn(max = 720.dp).focusRestorer(contentFocus),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    item {
                        StepperRow(
                            "播放速度", "${speed}x",
                            onDecrease = { model.setSpeed(SPEEDS[(SPEEDS.indexOf(speed).takeIf { it >= 0 } ?: 2).minus(1).coerceAtLeast(0)]) },
                            onIncrease = { model.setSpeed(SPEEDS[(SPEEDS.indexOf(speed).takeIf { it >= 0 } ?: 2).plus(1).coerceAtMost(SPEEDS.lastIndex)]) },
                            modifier = Modifier.focusRequester(contentFocus),
                        )
                    }
                    item {
                        val modes = listOf("适应屏幕", "填充裁切", "拉伸铺满")
                        StepperRow(
                            "画面比例", modes[settings.player.resizeMode.coerceIn(0, 2)],
                            onDecrease = { scope.launch { graph.settings.update { it.copy(player = it.player.copy(resizeMode = (it.player.resizeMode + 2) % 3)) } } },
                            onIncrease = { scope.launch { graph.settings.update { it.copy(player = it.player.copy(resizeMode = (it.player.resizeMode + 1) % 3)) } } },
                        )
                    }
                    item {
                        ActionRow(
                            "跳过片头",
                            if (series.introEndMs > 0) "跳到 ${formatTime(series.introEndMs)}" else "前进 ${settings.player.introSeconds} 秒",
                            onClick = { model.skipIntro() },
                        )
                    }
                    item {
                        StepperRow(
                            "本番片头结束于", if (series.introEndMs > 0) formatTime(series.introEndMs) else "未标记",
                            onDecrease = { model.adjustIntro(-5_000) },
                            onIncrease = { model.adjustIntro(5_000) },
                            hint = "标记后从头播放会自动跳过片头；◀ ▶ 微调 5 秒",
                        )
                    }
                    item { ActionRow("把当前位置记为片头结束", onClick = { model.markIntroEnd() }) }
                    item {
                        StepperRow(
                            "本番片尾长度", if (series.outroMs > 0) "${series.outroMs / 1000} 秒" else "未标记",
                            onDecrease = { model.adjustOutro(-5_000) },
                            onIncrease = { model.adjustOutro(5_000) },
                            hint = "标记后播到片尾直接下一集（需开启自动播放下一集）",
                        )
                    }
                    item { ActionRow("把当前位置记为片尾开始", onClick = { model.markOutroStart() }) }
                    item { ActionRow("跳过片尾 · 播放下一集", onClick = { model.next() }) }
                    // 一直显示（没有标记时只是提示）：按下后这一行不会消失，焦点也就不会跳走
                    item {
                        val marked = series.introEndMs > 0 || series.outroMs > 0
                        ActionRow(
                            "清除本番的片头/片尾标记", if (marked) "" else "没有标记",
                            onClick = { if (marked) model.clearSeriesMarks() },
                        )
                    }
                    item {
                        ToggleRow("自动播放下一集", settings.player.autoNext, { v ->
                            scope.launch { graph.settings.update { it.copy(player = it.player.copy(autoNext = v)) } }
                        })
                    }
                }
            }
        }
    }
}
