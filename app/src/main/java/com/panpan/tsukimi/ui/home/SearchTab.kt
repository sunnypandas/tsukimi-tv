package com.panpan.tsukimi.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import com.panpan.tsukimi.ui.components.PosterCard
import com.panpan.tsukimi.ui.components.TvTextField
import com.panpan.tsukimi.data.bangumi.SavedFilter
import com.panpan.tsukimi.ui.nav.LocalGraph
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.panpan.tsukimi.ui.components.VoiceSearchButton
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.panpan.tsukimi.data.bangumi.FilterCatalog
import com.panpan.tsukimi.data.bangumi.SearchSort
import com.panpan.tsukimi.data.bangumi.Season
import com.panpan.tsukimi.data.bangumi.SubjectFilters
import com.panpan.tsukimi.ui.components.ConsoleQr
import com.panpan.tsukimi.ui.components.PillButton
import com.panpan.tsukimi.ui.components.TvCard
import com.panpan.tsukimi.ui.components.focusMemory
import com.panpan.tsukimi.ui.components.trapHorizontalExit
import com.panpan.tsukimi.ui.components.tryFocus
import com.panpan.tsukimi.ui.nav.LocalNavigator
import com.panpan.tsukimi.ui.nav.Route
import com.panpan.tsukimi.ui.theme.Dimens
import com.panpan.tsukimi.ui.theme.Palette

/** 筛选栏上的各个筛选项。 */
private enum class FilterKind(val title: String, val multi: Boolean = false) {
    Year("年份"), Season("季度"), Region("地区"), Format("类型"), Source("来源"),
    Genre("题材", multi = true), Score("评分"), Sort("排序"),
}

/** 面板里的一个选项。 */
private data class FilterOption(val label: String, val selected: Boolean, val apply: (SubjectFilters) -> SubjectFilters)

/** 快捷筛选（还没搜索时显示）。 */
private data class Preset(val label: String, val filters: () -> SubjectFilters)

private val presets = listOf(
    Preset("本季新番") { SubjectFilters(year = FilterCatalog.currentYear(), season = FilterCatalog.currentSeason(), sort = SearchSort.Heat) },
    Preset("上季热门") {
        val now = FilterCatalog.currentSeason()
        val prev = Season.entries[(now.ordinal + 3) % 4]
        val year = FilterCatalog.currentYear() - if (now == Season.Winter) 1 else 0
        SubjectFilters(year = year, season = prev, sort = SearchSort.Heat)
    },
    Preset("国产动画") { SubjectFilters(region = "中国", sort = SearchSort.Heat) },
    Preset("欧美动画") { SubjectFilters(region = "欧美", sort = SearchSort.Heat) },
    Preset("今年热门") { SubjectFilters(year = FilterCatalog.currentYear(), sort = SearchSort.Heat) },
    Preset("高分剧场版") { SubjectFilters(format = "剧场版", minScore = 8, sort = SearchSort.Rank) },
    Preset("经典神作") { SubjectFilters(minScore = 8, sort = SearchSort.Rank) },
    Preset("排行榜") { SubjectFilters(sort = SearchSort.Rank) },
)

@Composable
internal fun SearchTab(model: HomeModel) {
    val nav = LocalNavigator.current
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val appSettings by graph.settings.settings.collectAsStateWithLifecycle()
    val saved = appSettings.savedFilters
    val results by model.searchResults.collectAsStateWithLifecycle()
    val searching by model.searching.collectAsStateWithLifecycle()
    val total by model.searchTotal.collectAsStateWithLifecycle()
    val error by model.searchError.collectAsStateWithLifecycle()
    val filters by model.filters.collectAsStateWithLifecycle()
    var panel by remember { mutableStateOf<FilterKind?>(null) }
    val chipFocus = remember { FilterKind.entries.associateWith { FocusRequester() } }
    var lastPanel by remember { mutableStateOf<FilterKind?>(null) }
    // 面板关闭后把焦点还给打开它的那个筛选项
    LaunchedEffect(panel) {
        val back = lastPanel
        if (panel == null && back != null) {
            repeat(10) { if (chipFocus.getValue(back).tryFocus()) return@LaunchedEffect; withFrameNanos { } }
        }
    }

    // 输入框、筛选栏和结果放在同一个网格里：往下翻结果时上面两行一起滚走，电视上能多看一排海报
    val fieldFocus = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    val list = results
    val latestLoadMore by rememberUpdatedState<() -> Unit> { model.loadMore() }
    LaunchedEffect(gridState, list?.size) {
        val size = list?.size ?: return@LaunchedEffect
        snapshotFlow { (gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= size + HEADER_ITEMS - 8 }
            .distinctUntilChanged()
            .filter { it }
            .collect { latestLoadMore() }
    }
    val full: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }

    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(Dimens.PosterW + 8.dp),
            state = gridState,
            modifier = Modifier.fillMaxSize().focusRestorer(fieldFocus).trapHorizontalExit(),
            contentPadding = PaddingValues(start = Dimens.SafeH, end = Dimens.SafeH, bottom = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(Dimens.Gap),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(key = "input", span = full) { SearchInputRow(model, searching, fieldFocus) }
            item(key = "filters", span = full) {
                Column {
                    FilterBar(
                        filters = filters,
                        chipFocus = chipFocus,
                        onOpen = { panel = it; lastPanel = it },
                        onReset = { model.resetFilters() },
                        saved = saved.any { it.filters == filters },
                        onToggleSave = {
                            if (filters.isDefault) return@FilterBar
                            scope.launch {
                                val exists = graph.settings.current.savedFilters.any { it.filters == filters }
                                graph.settings.update { st ->
                                    st.copy(
                                        savedFilters = if (exists) st.savedFilters.filterNot { it.filters == filters }
                                        else (listOf(SavedFilter(summaryOf(filters), filters)) + st.savedFilters).take(12),
                                    )
                                }
                                graph.toast(if (exists) "已从快捷入口移除" else "已收藏：${summaryOf(filters)}（显示在搜索页快捷入口最前面）")
                            }
                        },
                    )
                    if (list != null && list.isNotEmpty()) {
                        Text(
                            buildString {
                                append("共 $total 部")
                                if (total > list.size) append(" · 已显示 ${list.size}")
                                if (searching) append(" · 正在更新…")
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.TextDim,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            when {
                error != null && list == null -> item(key = "error", span = full) {
                    Column(Modifier.fillMaxWidth().padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(error.orEmpty(), style = MaterialTheme.typography.titleMedium, color = Palette.TextDim)
                        Spacer(Modifier.size(12.dp))
                        PillButton("重试", onClick = { model.search() }, primary = true)
                    }
                }
                list == null && searching -> item(key = "searching", span = full) { Message("正在搜索…") }
                list == null -> item(key = "presets", span = full) {
                    PresetPanel(saved = saved, onPick = { p ->
                        // 快捷入口这一行马上会被结果替换掉：先把焦点挪到「年份」，避免焦点丢失后乱跳
                        chipFocus.getValue(FilterKind.Year).tryFocus()
                        model.updateFilters { p.filters() }
                    })
                }
                list.isEmpty() -> item(key = "empty", span = full) { Message("没有符合条件的番剧", "试试减少筛选条件，或换个关键词") }
                else -> items(list, key = { "q-${it.id}" }) { subject ->
                    val item = subject.toPoster("q", subject.date?.take(7).orEmpty())
                    PosterCard(
                        item,
                        onClick = { nav.push(Route.Detail(subject.id)) },
                        modifier = Modifier.focusMemory("grid/${item.key}"),
                    )
                }
            }
        }
        panel?.let { kind ->
            FilterPanel(
                kind = kind,
                filters = filters,
                onApply = { transform -> model.updateFilters(transform) },
                onClose = { panel = null },
            )
        }
    }
}

/** 关键词输入框 + 搜索按钮 + 手机输入二维码。 */
@Composable
private fun SearchInputRow(model: HomeModel, searching: Boolean, fieldFocus: FocusRequester) {
    // 从标签栏按下时先落到输入框（而不是正下方的「搜索」按钮）
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).focusRestorer(fieldFocus).focusGroup(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        TvTextField(
            value = model.query,
            onValueChange = { model.query = it },
            placeholder = "按确认键输入番剧名（可以留空，只用下面的筛选）",
            modifier = Modifier.weight(1f),
            fieldModifier = Modifier.focusMemory("search/field").focusRequester(fieldFocus),
            imeAction = ImeAction.Search,
            onSubmit = { model.search() },
        )
        PillButton(if (searching) "搜索中…" else "搜索", onClick = { model.search() }, primary = true)
        VoiceSearchButton(onResult = { text -> model.query = text; model.search() })
        ConsoleQr("用手机输入", size = 72.dp)
    }
}

/** 一排筛选项：已设置的高亮显示当前值，最后是「重置」。 */
@Composable
private fun FilterBar(
    filters: SubjectFilters,
    chipFocus: Map<FilterKind, FocusRequester>,
    onOpen: (FilterKind) -> Unit,
    onReset: () -> Unit,
    saved: Boolean,
    onToggleSave: () -> Unit,
) {
    LazyRow(
        modifier = Modifier.focusRestorer(chipFocus.getValue(FilterKind.Year)).trapHorizontalExit(),
        contentPadding = PaddingValues(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(FilterKind.entries) { _, kind ->
            val value = valueLabel(kind, filters)
            FilterChip(
                title = kind.title,
                value = value,
                onClick = { onOpen(kind) },
                modifier = Modifier.focusRequester(chipFocus.getValue(kind)).focusMemory("search/filter/${kind.name}"),
            )
        }
        // 「重置」一直显示（没有条件时置灰）：按下后按钮不消失，焦点也就不会丢
        item {
            FilterChip(
                title = "重置",
                value = null,
                onClick = { if (!filters.isDefault) onReset() },
                dropdown = false,
                dimmed = filters.isDefault,
                modifier = Modifier.focusMemory("search/filter/reset"),
            )
        }
        // 收藏当前条件为快捷入口；已收藏时再按一次取消
        item {
            FilterChip(
                title = if (saved) "★ 已收藏" else "☆ 收藏",
                value = null,
                onClick = onToggleSave,
                dropdown = false,
                dimmed = filters.isDefault,
                modifier = Modifier.focusMemory("search/filter/save"),
            )
        }
    }
}

/** 收藏条件的名字：把已设置的筛选值连起来。 */
private fun summaryOf(f: SubjectFilters): String =
    FilterKind.entries.mapNotNull { valueLabel(it, f) }.joinToString(" · ").ifBlank { "全部" }

@Composable
private fun FilterChip(
    title: String,
    value: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dropdown: Boolean = true,
    dimmed: Boolean = false,
) {
    val active = value != null
    TvCard(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(50),
        container = if (active) Palette.MoonDim else Palette.Surface,
        focusedScale = 1.06f,
    ) {
        Text(
            when {
                active -> "$title · $value"
                dropdown -> "$title ▾"
                else -> title
            },
            style = MaterialTheme.typography.titleMedium,
            color = when {
                active -> Palette.Moon
                dimmed -> Palette.TextDim.copy(alpha = 0.45f)
                else -> Palette.TextDim
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
        )
    }
}

/** 筛选项当前值的显示文字；未设置返回 null。 */
private fun valueLabel(kind: FilterKind, f: SubjectFilters): String? = when (kind) {
    FilterKind.Year -> f.year?.let { FilterCatalog.yearLabel(it) }
    FilterKind.Season -> f.season?.takeIf { f.year != null && f.year != FilterCatalog.YEAR_BEFORE }?.shortLabel
    FilterKind.Region -> f.region
    FilterKind.Format -> f.format
    FilterKind.Source -> f.source
    FilterKind.Genre -> f.genres.takeIf { it.isNotEmpty() }?.let { g -> if (g.size <= 2) g.joinToString("、") else "${g.first()} 等 ${g.size} 个" }
    FilterKind.Score -> f.minScore?.let { "$it 分以上" }
    FilterKind.Sort -> f.sort.takeIf { it != SearchSort.Auto }?.label
}

/** 各筛选项的候选值。 */
private fun optionsFor(kind: FilterKind, f: SubjectFilters): List<FilterOption> {
    fun single(values: List<String>, current: String?, set: (SubjectFilters, String?) -> SubjectFilters) =
        listOf(FilterOption("不限", current == null) { set(it, null) }) +
            values.map { v -> FilterOption(v, current == v) { set(it, v) } }
    return when (kind) {
        FilterKind.Year -> listOf(FilterOption("不限", f.year == null) { it.copy(year = null, season = null) }) +
            FilterCatalog.years().map { y ->
                FilterOption(FilterCatalog.yearLabel(y), f.year == y) {
                    it.copy(year = y, season = if (y == FilterCatalog.YEAR_BEFORE) null else it.season)
                }
            }
        FilterKind.Season -> listOf(FilterOption("不限", f.season == null) { it.copy(season = null) }) +
            Season.entries.map { s ->
                FilterOption(s.label, f.season == s && f.year != null) {
                    // 季度从属于年份：还没选年份（或选了“更早”）时默认今年
                    val year = it.year?.takeIf { y -> y != FilterCatalog.YEAR_BEFORE } ?: FilterCatalog.currentYear()
                    it.copy(year = year, season = s)
                }
            }
        FilterKind.Region -> single(FilterCatalog.regions, f.region) { x, v -> x.copy(region = v) }
        FilterKind.Format -> single(FilterCatalog.formats, f.format) { x, v -> x.copy(format = v) }
        FilterKind.Source -> single(FilterCatalog.sources, f.source) { x, v -> x.copy(source = v) }
        FilterKind.Genre -> FilterCatalog.genres.map { g ->
            FilterOption(g, g in f.genres) { it.copy(genres = if (g in it.genres) it.genres - g else it.genres + g) }
        }
        FilterKind.Score -> listOf(FilterOption("不限", f.minScore == null) { it.copy(minScore = null) }) +
            FilterCatalog.scores.map { s -> FilterOption("$s 分以上", f.minScore == s) { it.copy(minScore = s) } }
        FilterKind.Sort -> SearchSort.entries.map { s ->
            val label = if (s == SearchSort.Auto) "默认（有关键词按匹配度，否则按热度）" else "按${s.label}"
            FilterOption(label, f.sort == s) { it.copy(sort = s) }
        }
    }
}

/**
 * 右侧弹出的选项面板。单选：选中即生效并关闭；多选（题材）：逐个勾选，
 * 关闭（返回键或「完成」）时一次性生效，避免每勾一下就重新搜索。
 * 用同一窗口内的浮层而不是 Dialog：焦点被限制在面板内，返回键由面板优先处理。
 */
@Composable
private fun FilterPanel(
    kind: FilterKind,
    filters: SubjectFilters,
    onApply: ((SubjectFilters) -> SubjectFilters) -> Unit,
    onClose: () -> Unit,
) {
    var draft by remember(kind) { mutableStateOf(filters) }
    val options = optionsFor(kind, if (kind.multi) draft else filters)
    fun close() {
        if (kind.multi && draft != filters) {
            val result = draft
            onApply { it.copy(genres = result.genres) }
        }
        onClose()
    }
    BackHandler { close() }

    val firstFocus = remember(kind) { FocusRequester() }
    val initialIndex = remember(kind) {
        val i = options.indexOfFirst { it.selected }
        if (kind.multi) 0 else i.coerceAtLeast(0)
    }
    LaunchedEffect(kind) {
        repeat(10) { if (firstFocus.tryFocus()) return@LaunchedEffect; withFrameNanos { } }
    }

    Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.CenterEnd) {
        Column(
            Modifier.fillMaxHeight().width(340.dp)
                .background(Palette.Surface, RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp))
                .padding(start = 20.dp, end = Dimens.SafeH.coerceAtMost(40.dp), top = 16.dp)
                // 焦点不离开面板
                .focusProperties { onExit = { cancelFocusChange() } }
                .focusGroup(),
        ) {
            Text(kind.title, style = MaterialTheme.typography.headlineSmall, color = Palette.Moon)
            if (kind.multi) {
                Text("可多选，需同时满足 · 按返回键完成", style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
            }
            Spacer(Modifier.size(10.dp))
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 32.dp),
                state = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = (initialIndex - 2).coerceAtLeast(0)),
            ) {
                if (kind.multi) {
                    item("done") {
                        val n = draft.genres.size
                        OptionRow(
                            label = if (n > 0) "完成（已选 $n 个）" else "完成",
                            selected = false,
                            check = false,
                            onClick = { close() },
                            modifier = Modifier.focusRequester(firstFocus),
                        )
                    }
                    if (draft.genres.isNotEmpty()) item("clear") {
                        OptionRow("清空已选", selected = false, check = false, onClick = { draft = draft.copy(genres = emptySet()) })
                    }
                }
                itemsIndexed(options, key = { _, o -> o.label }) { i, o ->
                    OptionRow(
                        label = o.label,
                        selected = o.selected,
                        check = kind.multi,
                        onClick = {
                            if (kind.multi) {
                                draft = o.apply(draft)
                            } else {
                                onApply(o.apply)
                                onClose()
                            }
                        },
                        modifier = if (!kind.multi && i == initialIndex) Modifier.focusRequester(firstFocus) else Modifier,
                    )
                }
            }
        }
    }
}

@Composable
private fun OptionRow(label: String, selected: Boolean, check: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TvCard(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        container = if (selected) Palette.MoonDim else Color.Transparent,
        focusedScale = 1.03f,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.titleMedium,
                color = if (selected) Palette.Moon else Palette.Text,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (check) Text(if (selected) "☑" else "☐", style = MaterialTheme.typography.titleMedium, color = if (selected) Palette.Moon else Palette.TextDim)
            else if (selected) Text("✓", style = MaterialTheme.typography.titleMedium, color = Palette.Moon)
        }
    }
}

/** 还没搜索时：提示 + 几个常用的快捷筛选。 */
@Composable
private fun PresetPanel(saved: List<SavedFilter>, onPick: (Preset) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("输入片名，或者用上面的筛选按条件找番", style = MaterialTheme.typography.titleLarge, color = Palette.TextDim)
        Text(if (saved.isEmpty()) "也可以用手机扫码，在手机上打字；常用的条件组合可以按「☆ 收藏」放到这里" else "也可以用手机扫码，在手机上打字", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, modifier = Modifier.padding(top = 6.dp, bottom = 20.dp))
        val first = remember { FocusRequester() }
        LazyRow(
            modifier = Modifier.focusRestorer(first).trapHorizontalExit(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val all = saved.map { sf -> Preset("★ ${sf.name}") { sf.filters } } + presets
            itemsIndexed(all) { i, p ->
                PillButton(
                    p.label,
                    onClick = { onPick(p) },
                    modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).focusMemory("search/preset/$i"),
                )
            }
        }
    }
}

/** 网格里结果之前的整行条目数（输入框、筛选栏）。 */
private const val HEADER_ITEMS = 2

@Composable
private fun Message(text: String, sub: String = "") {
    Column(Modifier.fillMaxWidth().padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, style = MaterialTheme.typography.titleLarge, color = Palette.TextDim)
        if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, modifier = Modifier.padding(top = 8.dp))
    }
}
