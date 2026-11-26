package com.panpan.tsukimi.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.panpan.tsukimi.AppGraph
import com.panpan.tsukimi.data.bangumi.BgmCalendarDay
import com.panpan.tsukimi.data.bangumi.BgmSlimSubject
import com.panpan.tsukimi.data.bangumi.BgmUserCollection
import com.panpan.tsukimi.data.bangumi.CollectionType
import com.panpan.tsukimi.data.bangumi.SEARCH_MAX_OFFSET
import com.panpan.tsukimi.data.bangumi.SearchSort
import com.panpan.tsukimi.data.bangumi.SubjectFilters
import com.panpan.tsukimi.ui.nav.ScreenModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import java.util.Calendar

class HomeModel(private val graph: AppGraph) : ScreenModel() {
    val calendar = MutableStateFlow<List<BgmCalendarDay>>(emptyList())
    val calendarError = MutableStateFlow<String?>(null)

    val collections = MutableStateFlow<Map<CollectionType, List<BgmUserCollection>>>(emptyMap())
    val collectionLoading = MutableStateFlow(false)
    val collectionError = MutableStateFlow<String?>(null)

    /** null = 还没搜索（显示提示和快捷筛选）。 */
    val searchResults = MutableStateFlow<List<BgmSlimSubject>?>(null)
    val searchTotal = MutableStateFlow(0)
    val searching = MutableStateFlow(false)
    val searchError = MutableStateFlow<String?>(null)
    val filters = MutableStateFlow(SubjectFilters())
    var query by mutableStateOf("")

    private var searchJob: Job? = null
    private var moreJob: Job? = null
    private var searchGen = 0
    private var nextOffset = 0
    private var exhausted = false
    private val collectionOffsets = HashMap<CollectionType, Int>()
    private val collectionExhausted = HashSet<CollectionType>()
    private val collectionMoreJobs = HashMap<CollectionType, Job>()

    init {
        loadCalendar()
        // 网络恢复后自动补上没加载出来的内容
        scope.launch {
            graph.networkBack.collect {
                if (calendar.value.isEmpty()) loadCalendar()
                val st = graph.settings.current
                if (st.bangumiLoggedIn && collectionError.value != null) {
                    clearCollections()
                    loadCollection(CollectionType.Doing, force = true)
                }
                if (searchError.value != null) search()
            }
        }
        scope.launch {
            graph.settings.settings.distinctUntilChangedBy { it.bangumiUsername }.collect {
                clearCollections()
                if (it.bangumiLoggedIn) loadCollection(CollectionType.Doing)
            }
        }
        scope.launch {
            graph.bangumiUpdated.collect {
                if (graph.settings.current.bangumiLoggedIn) {
                    loadCollection(CollectionType.Doing, force = true)
                }
            }
        }
    }

    private fun clearCollections() {
        collections.value = emptyMap()
        collectionOffsets.clear()
        collectionExhausted.clear()
        collectionMoreJobs.values.forEach { it.cancel() }
        collectionMoreJobs.clear()
    }

    private var calendarJob: Job? = null

    /** 加载时间表：失败自动重试两次（2 秒、5 秒后），仍失败才显示错误。 */
    fun loadCalendar() {
        if (calendarJob?.isActive == true) return
        calendarJob = scope.launch {
            calendarError.value = null
            var last: Throwable? = null
            for (wait in listOf(0L, 2_000L, 5_000L)) {
                if (wait > 0) delay(wait)
                val r = runCatching { graph.bangumi.calendar() }
                if (r.isSuccess) {
                    calendar.value = r.getOrThrow()
                    return@launch
                }
                last = r.exceptionOrNull()
                android.util.Log.w("HomeModel", "时间表加载失败（等待 ${wait}ms 后）", last)
            }
            calendarError.value = "时间表加载失败：${last?.message ?: "网络错误"}"
        }
    }

    fun loadCollection(type: CollectionType, force: Boolean = false) {
        val s = graph.settings.current
        if (!s.bangumiLoggedIn) return
        if (!force && collections.value.containsKey(type)) return
        collectionMoreJobs.remove(type)?.cancel()
        scope.launch {
            collectionLoading.value = true
            collectionError.value = null
            runCatching { graph.bangumi.collections(s.bangumiUsername, type, offset = 0, limit = COLLECTION_PAGE_SIZE) }
                .onSuccess { page ->
                    collections.value = collections.value + (type to page.data)
                    collectionOffsets[type] = page.data.size
                    if (page.data.isEmpty() || page.data.size >= page.total) collectionExhausted += type else collectionExhausted -= type
                }
                .onFailure { collectionError.value = "收藏加载失败：${it.message}" }
            collectionLoading.value = false
        }
    }

    fun loadMoreCollection(type: CollectionType) {
        val s = graph.settings.current
        if (!s.bangumiLoggedIn || type in collectionExhausted || collectionLoading.value || collectionMoreJobs[type]?.isActive == true) return
        val offset = collectionOffsets[type] ?: return
        collectionMoreJobs[type] = scope.launch {
            runCatching { graph.bangumi.collections(s.bangumiUsername, type, offset = offset, limit = COLLECTION_PAGE_SIZE) }
                .onSuccess { page ->
                    val current = collections.value[type].orEmpty()
                    val seen = current.mapTo(HashSet()) { it.subjectId }
                    collections.value = collections.value + (type to (current + page.data.filter { seen.add(it.subjectId) }))
                    val next = offset + page.data.size
                    collectionOffsets[type] = next
                    if (page.data.isEmpty() || next >= page.total) collectionExhausted += type
                }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    /**
     * 按关键词 + 筛选条件搜索（从第一页开始）。关键词和筛选都为空时回到初始状态。
     */
    fun search(keyword: String = query) {
        query = keyword.trim()
        val f = filters.value
        searchJob?.cancel()
        moreJob?.cancel()
        val gen = ++searchGen
        if (query.isEmpty() && !f.hasConditions && f.sort == SearchSort.Auto) {
            searchResults.value = null
            searchTotal.value = 0
            searching.value = false
            searchError.value = null
            return
        }
        searchJob = scope.launch {
            searching.value = true
            searchError.value = null
            runCatching { graph.bangumi.searchPage(query, f, offset = 0) }
                .onSuccess { page ->
                    if (gen != searchGen) return@onSuccess
                    searchResults.value = page.data
                    searchTotal.value = page.total
                    nextOffset = page.data.size
                    exhausted = page.data.isEmpty() || nextOffset >= page.total || nextOffset >= SEARCH_MAX_OFFSET
                }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    if (gen == searchGen) searchError.value = "搜索失败：${it.message}"
                }
            if (gen == searchGen) searching.value = false
        }
    }

    /** 修改筛选条件并立即重新搜索。 */
    fun updateFilters(transform: (SubjectFilters) -> SubjectFilters) {
        val next = transform(filters.value)
        if (next == filters.value) return
        filters.value = next
        search()
    }

    fun resetFilters() = updateFilters { SubjectFilters() }

    /** 手机控制台发来的搜索：按片名找，清掉筛选以免把结果筛没了。 */
    fun searchByTitle(keyword: String) {
        filters.value = SubjectFilters()
        search(keyword)
    }

    /** 滚到结果末尾时加载下一页。 */
    fun loadMore() {
        if (exhausted || searching.value || moreJob?.isActive == true || searchResults.value == null) return
        val gen = searchGen
        val f = filters.value
        val q = query
        moreJob = scope.launch {
            runCatching { graph.bangumi.searchPage(q, f, offset = nextOffset) }
                .onSuccess { page ->
                    if (gen != searchGen) return@onSuccess
                    val current = searchResults.value.orEmpty()
                    val seen = current.mapTo(HashSet()) { it.id }
                    searchResults.value = current + page.data.filter { seen.add(it.id) }
                    nextOffset += page.data.size
                    exhausted = page.data.isEmpty() || nextOffset >= page.total || nextOffset >= SEARCH_MAX_OFFSET
                }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    /** Bangumi 星期编号：1=周一 … 7=周日。 */
    fun todayWeekday(): Int {
        val d = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        return if (d == Calendar.SUNDAY) 7 else d - 1
    }

    companion object {
        private const val COLLECTION_PAGE_SIZE = 50
    }
}
