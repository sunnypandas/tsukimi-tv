package com.panpan.tsukimi.ui.home

import com.panpan.tsukimi.ui.components.trapHorizontalExit
import com.panpan.tsukimi.ui.components.tryFocus
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.TabRowDefaults
import androidx.tv.material3.Text
import com.panpan.tsukimi.data.bangumi.BgmSlimSubject
import com.panpan.tsukimi.data.bangumi.CollectionType
import com.panpan.tsukimi.ui.components.CenterMessage
import com.panpan.tsukimi.ui.components.ChoiceChip
import com.panpan.tsukimi.ui.components.ConsoleQr
import com.panpan.tsukimi.ui.components.FocusRegistry
import com.panpan.tsukimi.ui.components.LocalFocusRegistry
import com.panpan.tsukimi.ui.components.PillButton
import com.panpan.tsukimi.ui.components.PosterCard
import com.panpan.tsukimi.ui.components.PosterItem
import com.panpan.tsukimi.ui.components.PosterRow
import com.panpan.tsukimi.ui.components.RestoreFocus
import com.panpan.tsukimi.ui.components.TvCard
import com.panpan.tsukimi.ui.components.focusMemory
import com.panpan.tsukimi.ui.nav.LocalGraph
import com.panpan.tsukimi.ui.nav.LocalNavEntry
import com.panpan.tsukimi.ui.nav.LocalNavigator
import com.panpan.tsukimi.ui.nav.Route
import com.panpan.tsukimi.ui.nav.rememberScreenModel
import com.panpan.tsukimi.ui.settings.SettingsTab
import com.panpan.tsukimi.ui.theme.Dimens
import com.panpan.tsukimi.ui.theme.Palette

private val TABS = listOf("首页", "时间表", "追番", "搜索", "设置")

@Composable
fun HomeScreen() {
    val graph = LocalGraph.current
    val model = rememberScreenModel { HomeModel(graph) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabRequesters = remember { TABS.map { FocusRequester() } }
    var tabsFocused by remember { mutableStateOf(false) }
    val registry = remember { FocusRegistry() }

    // 手机控制台发来的搜索词
    LaunchedEffect(Unit) {
        graph.pendingSearch.collect { kw ->
            if (kw != null) {
                graph.pendingSearch.value = null
                tab = 3
                model.search(kw)
            }
        }
    }

    // 内容区按返回：先回到顶部 Tab；Tab 上再按返回则退出应用
    BackHandler(enabled = !tabsFocused) {
        tabRequesters[tab].tryFocus()
    }

    CompositionLocalProvider(LocalFocusRegistry provides registry) {
        Column(Modifier.fillMaxSize().background(Palette.Bg)) {
            Row(
                Modifier.fillMaxWidth().padding(start = Dimens.SafeH, end = Dimens.SafeH, top = Dimens.SafeV, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("🌙 月见", style = MaterialTheme.typography.headlineMedium, color = Palette.Moon)
                Spacer(Modifier.width(32.dp))
                TabRow(
                    selectedTabIndex = tab,
                    modifier = Modifier.focusRestorer(tabRequesters[tab]).onFocusChanged { tabsFocused = it.hasFocus },
                    indicator = { positions, rowFocused ->
                        positions.getOrNull(tab)?.let {
                            TabRowDefaults.PillIndicator(
                                currentTabPosition = it,
                                doesTabRowHaveFocus = rowFocused,
                                activeColor = Palette.Moon,
                                inactiveColor = Palette.MoonDim,
                            )
                        }
                    },
                ) {
                    TABS.forEachIndexed { i, label ->
                        key(i) {
                            Tab(
                                selected = i == tab,
                                onFocus = { tab = i },
                                modifier = Modifier.focusRequester(tabRequesters[i]),
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = when {
                                        i == tab && tabsFocused -> Color(0xFF1A1A1A)
                                        i == tab -> Palette.Moon
                                        else -> Palette.TextDim
                                    },
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    0 -> RecommendTab(model)
                    1 -> ScheduleTab(model)
                    2 -> CollectionTab(model)
                    3 -> SearchTab(model)
                    else -> SettingsTab()
                }
            }
        }
        // 返回首页时回到离开前的海报；首次进入时焦点放在当前 Tab 上
        val entry = LocalNavEntry.current
        val hadFocusKey = remember { entry.focusKey != null }
        RestoreFocus(registry, defaultKey = null, ready = hadFocusKey)
        LaunchedEffect(Unit) {
            if (hadFocusKey) return@LaunchedEffect
            repeat(10) {
                if (tabRequesters[tab].tryFocus()) return@LaunchedEffect
                withFrameNanos { }
            }
        }
    }
}

private fun BgmSlimSubject.toPoster(prefix: String, subtitle: String = ""): PosterItem = PosterItem(
    key = "$prefix-$id",
    title = displayName,
    image = images?.poster,
    subtitle = subtitle,
    badge = displayScore?.let { "%.1f".format(it) },
)

@Composable
private fun RecommendTab(model: HomeModel) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val history by graph.local.history.state.collectAsStateWithLifecycle()
    val calendar by model.calendar.collectAsStateWithLifecycle()
    val calendarError by model.calendarError.collectAsStateWithLifecycle()
    val collections by model.collections.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()

    val today = remember(calendar) { calendar.firstOrNull { it.weekday.id == model.todayWeekday() }?.items.orEmpty() }
    val hot = remember(calendar) { calendar.flatMap { it.items }.sortedByDescending { it.doingCount }.take(30) }
    val doing = collections[CollectionType.Doing].orEmpty()

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 8.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        if (history.isNotEmpty()) item("continue") {
            PosterRow(
                title = "继续观看",
                items = history.take(20).map {
                    PosterItem(
                        key = "h-${it.subjectId}",
                        title = it.subjectName,
                        image = it.cover,
                        subtitle = "第 ${it.episodeNumber} 集" + if (it.durationMs > 0) " · ${(it.progress * 100).toInt()}%" else "",
                        progress = it.progress,
                    )
                },
                onClick = { item ->
                    val r = history.first { "h-${it.subjectId}" == item.key }
                    nav.push(Route.Player(r.subjectId, r.episodeIndex))
                },
            )
        }
        if (settings.bangumiLoggedIn && doing.isNotEmpty()) item("doing") {
            PosterRow(
                title = "我在看",
                items = doing.mapNotNull { c ->
                    c.subject?.let {
                        PosterItem("d-${it.id}", it.displayName, it.images?.poster, "看到 ${c.epStatus} 集" + (it.eps?.let { e -> " / $e" } ?: ""))
                    }
                },
                onClick = { nav.push(Route.Detail(it.key.removePrefix("d-").toInt())) },
            )
        }
        if (today.isNotEmpty()) item("today") {
            PosterRow("今日放送", today.map { it.toPoster("t") }, onClick = { nav.push(Route.Detail(it.key.removePrefix("t-").toInt())) })
        }
        if (hot.isNotEmpty()) item("hot") {
            PosterRow("本季热门", hot.map { it.toPoster("p", "${it.doingCount} 人在看") }, onClick = { nav.push(Route.Detail(it.key.removePrefix("p-").toInt())) })
        }
        if (calendar.isEmpty()) item("loading") {
            Box(Modifier.fillMaxWidth().padding(top = 80.dp), contentAlignment = Alignment.Center) {
                if (calendarError != null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(calendarError.orEmpty(), color = Palette.TextDim, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.padding(8.dp))
                        PillButton("重试", onClick = { model.loadCalendar() })
                    }
                } else Text("正在加载…", color = Palette.TextDim, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun PosterGrid(
    items: List<PosterItem>,
    onClick: (PosterItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(Dimens.PosterW + 8.dp),
        modifier = modifier.fillMaxSize().focusRestorer().trapHorizontalExit(),
        contentPadding = PaddingValues(start = Dimens.SafeH, end = Dimens.SafeH, top = 12.dp, bottom = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(Dimens.Gap),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        items(items, key = { it.key }) { item ->
            PosterCard(item, onClick = { onClick(item) }, modifier = Modifier.focusMemory("grid/${item.key}"))
        }
    }
}

@Composable
private fun ScheduleTab(model: HomeModel) {
    val nav = LocalNavigator.current
    val calendar by model.calendar.collectAsStateWithLifecycle()
    val calendarError by model.calendarError.collectAsStateWithLifecycle()
    var day by rememberSaveable { mutableIntStateOf(model.todayWeekday()) }
    val names = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
    Column(Modifier.fillMaxSize()) {
        // 从下方回到星期行时落在当前选中的那天
        val dayFocus = remember { FocusRequester() }
        LazyRow(
            modifier = Modifier.focusRestorer(dayFocus).trapHorizontalExit(),
            contentPadding = PaddingValues(horizontal = Dimens.SafeH, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(7) { i ->
                val id = i + 1
                ChoiceChip(
                    text = names[i] + if (id == model.todayWeekday()) "·今天" else "",
                    selected = id == day,
                    onFocusSelect = { day = id },
                    modifier = if (id == day) Modifier.focusRequester(dayFocus) else Modifier,
                )
            }
        }
        val items = calendar.firstOrNull { it.weekday.id == day }?.items.orEmpty()
        if (calendar.isEmpty()) LoadOrError(calendarError, "正在加载时间表…") { model.loadCalendar() }
        else PosterGrid(items.map { it.toPoster("s") }, onClick = { nav.push(Route.Detail(it.key.removePrefix("s-").toInt())) })
    }
}

@Composable
private fun CollectionTab(model: HomeModel) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val collections by model.collections.collectAsStateWithLifecycle()
    val loading by model.collectionLoading.collectAsStateWithLifecycle()
    val error by model.collectionError.collectAsStateWithLifecycle()
    var type by rememberSaveable { mutableStateOf(CollectionType.Doing) }

    if (!settings.bangumiLoggedIn) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = Dimens.SafeH, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text("登录 Bangumi 同步追番进度", style = MaterialTheme.typography.headlineSmall)
            Text(
                "用手机扫码打开控制台，按提示在 next.bgm.tv 生成个人令牌并粘贴，电视会自动登录。",
                style = MaterialTheme.typography.bodyLarge, color = Palette.TextDim,
            )
            ConsoleQr("手机扫码登录", size = 180.dp)
            // 让这个页面也有可聚焦元素，方便从 Tab 往下移
            PillButton("刷新", onClick = { graph.console.refreshAddress() })
        }
        return
    }
    LaunchedEffect(type) { model.loadCollection(type) }
    Column(Modifier.fillMaxSize()) {
        val typeFocus = remember { FocusRequester() }
        // 普通 Row 必须加 focusGroup，focusRestorer / 退出拦截才会生效
        Row(
            Modifier.padding(horizontal = Dimens.SafeH, vertical = 8.dp).focusRestorer(typeFocus).trapHorizontalExit().focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            listOf(CollectionType.Doing, CollectionType.Wish, CollectionType.Done, CollectionType.OnHold).forEach { t ->
                ChoiceChip(
                    t.label,
                    selected = t == type,
                    onFocusSelect = { type = t },
                    modifier = if (t == type) Modifier.focusRequester(typeFocus) else Modifier,
                )
            }
            PillButton("刷新", onClick = { model.loadCollection(type, force = true) })
        }
        val list = collections[type]
        when {
            list == null && loading -> CenterMessage("正在加载…")
            list == null && error != null -> LoadOrError(error, "") { model.loadCollection(type, force = true) }
            list.isNullOrEmpty() -> CenterMessage("这里还没有番剧")
            else -> PosterGrid(
                list.mapNotNull { c ->
                    c.subject?.let {
                        PosterItem("c-${it.id}", it.displayName, it.images?.poster, if (c.epStatus > 0) "看到 ${c.epStatus} 集" else "", it.displayScore?.let { s -> "%.1f".format(s) })
                    }
                },
                onClick = { nav.push(Route.Detail(it.key.removePrefix("c-").toInt())) },
            )
        }
    }
}

@Composable
private fun SearchTab(model: HomeModel) {
    val nav = LocalNavigator.current
    val results by model.searchResults.collectAsStateWithLifecycle()
    val searching by model.searching.collectAsStateWithLifecycle()
    var fieldFocused by remember { mutableStateOf(false) }
    // 遥控器上：焦点经过输入框时只读（不建立输入连接，系统不会自动弹键盘），按确认键才进入编辑
    var editing by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val inputMode = LocalInputModeManager.current
    val fieldFocus = remember { FocusRequester() }
    LaunchedEffect(editing) {
        if (editing) {
            withFrameNanos { }
            keyboard?.show()
        }
    }
    Column(Modifier.fillMaxSize()) {
        // 从标签栏按下时先落到输入框（而不是正下方的「搜索」按钮）
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Dimens.SafeH, vertical = 8.dp).focusRestorer(fieldFocus).focusGroup(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // 文本框不包在可点击卡片里，确认键直接弹出输入法；移动焦点经过时不自动弹出
            Box(
                Modifier.weight(1f)
                    .background(Palette.Surface, RoundedCornerShape(14.dp))
                    .border(if (fieldFocused) 3.dp else 1.dp, if (fieldFocused) Palette.Moon else Palette.Line, RoundedCornerShape(14.dp)),
            ) {
                BasicTextField(
                    value = model.query,
                    onValueChange = { model.query = it },
                    readOnly = !editing,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.titleLarge.copy(color = Palette.Text),
                    cursorBrush = SolidColor(Palette.Moon),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, showKeyboardOnFocus = false),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); editing = false; model.search() }),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)
                        .onFocusChanged {
                            fieldFocused = it.isFocused
                            // 手机触屏点进来直接编辑；离开输入框就退出编辑
                            editing = it.isFocused && (editing || inputMode.inputMode == InputMode.Touch)
                        }
                        .onPreviewKeyEvent { e ->
                            val confirm = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                            when {
                                confirm && e.type == KeyEventType.KeyDown -> {
                                    if (editing) keyboard?.show() else editing = true
                                    true
                                }
                                confirm -> true
                                // 方向键：单行输入框里上下没有编辑含义，直接移走焦点；不在编辑时左右也移走焦点。
                                // 否则文本框会把方向键当成移动光标吞掉（键盘型遥控器、空鼠上尤其明显），焦点出不去。
                                else -> {
                                    val dir = when (e.key) {
                                        Key.DirectionUp -> FocusDirection.Up
                                        Key.DirectionDown -> FocusDirection.Down
                                        Key.DirectionLeft -> if (editing) null else FocusDirection.Left
                                        Key.DirectionRight -> if (editing) null else FocusDirection.Right
                                        else -> null
                                    }
                                    when {
                                        dir == null -> false
                                        e.type == KeyEventType.KeyDown -> { focusManager.moveFocus(dir); true }
                                        else -> true
                                    }
                                }
                            }
                        }
                        .focusMemory("search/field")
                        .focusRequester(fieldFocus),
                    decorationBox = { inner ->
                        if (model.query.isEmpty()) Text("按确认键输入番剧名…", style = MaterialTheme.typography.titleLarge, color = Palette.TextDim)
                        inner()
                    },
                )
            }
            PillButton(if (searching) "搜索中…" else "搜索", onClick = { model.search() }, primary = true)
            ConsoleQr("用手机输入", size = 96.dp)
        }
        val list = results
        when {
            list == null -> CenterMessage("输入关键词搜索 Bangumi 上的番剧", sub = "也可以用手机扫码，在手机上打字")
            list.isEmpty() && !searching -> CenterMessage("没有找到「${model.query}」")
            else -> PosterGrid(
                list.orEmpty().map { it.toPoster("q", it.date?.take(7).orEmpty()) },
                onClick = { nav.push(Route.Detail(it.key.removePrefix("q-").toInt())) },
            )
        }
    }
}

/** 加载中显示提示；出错时显示原因和「重试」按钮（网络恢复后也会自动重试）。 */
@Composable
private fun LoadOrError(error: String?, loading: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (error == null) {
            Text(loading, style = MaterialTheme.typography.titleLarge, color = Palette.TextDim)
        } else {
            Text(error, style = MaterialTheme.typography.titleMedium, color = Palette.TextDim)
            Text("网络恢复后会自动重新加载", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, modifier = Modifier.padding(top = 6.dp, bottom = 16.dp))
            PillButton("重试", onClick = onRetry, primary = true)
        }
    }
}
