package com.panpan.tsukimi.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.panpan.tsukimi.AppGraph
import com.panpan.tsukimi.data.bangumi.BgmCalendarDay
import com.panpan.tsukimi.data.bangumi.BgmSlimSubject
import com.panpan.tsukimi.data.bangumi.BgmUserCollection
import com.panpan.tsukimi.data.bangumi.CollectionType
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

    val searchResults = MutableStateFlow<List<BgmSlimSubject>?>(null)
    val searching = MutableStateFlow(false)
    var query by mutableStateOf("")

    private var searchJob: Job? = null

    init {
        loadCalendar()
        // 网络恢复后自动补上没加载出来的内容
        scope.launch {
            graph.networkBack.collect {
                if (calendar.value.isEmpty()) loadCalendar()
                val st = graph.settings.current
                if (st.bangumiLoggedIn && collectionError.value != null) {
                    collections.value = emptyMap()
                    loadCollection(CollectionType.Doing, force = true)
                }
                if (searchResults.value == null && query.isNotBlank()) search()
            }
        }
        scope.launch {
            graph.settings.settings.distinctUntilChangedBy { it.bangumiUsername }.collect {
                collections.value = emptyMap()
                if (it.bangumiLoggedIn) loadCollection(CollectionType.Doing)
            }
        }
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
        scope.launch {
            collectionLoading.value = true
            collectionError.value = null
            runCatching { graph.bangumi.collections(s.bangumiUsername, type, limit = 60).data }
                .onSuccess { collections.value = collections.value + (type to it) }
                .onFailure { collectionError.value = "收藏加载失败：${it.message}" }
            collectionLoading.value = false
        }
    }

    fun search(keyword: String = query) {
        val q = keyword.trim()
        if (q.isEmpty()) return
        query = q
        searchJob?.cancel()
        searchJob = scope.launch {
            searching.value = true
            runCatching { graph.bangumi.search(q) }
                .onSuccess { searchResults.value = it }
                .onFailure { graph.toast("搜索失败：${it.message}") }
            searching.value = false
        }
    }

    /** Bangumi 星期编号：1=周一 … 7=周日。 */
    fun todayWeekday(): Int {
        val d = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        return if (d == Calendar.SUNDAY) 7 else d - 1
    }
}
