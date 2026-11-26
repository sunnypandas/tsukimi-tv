package com.panpan.tsukimi.ui.detail

import com.panpan.tsukimi.AppGraph
import com.panpan.tsukimi.data.bangumi.BgmEpisode
import com.panpan.tsukimi.data.bangumi.BgmRelated
import com.panpan.tsukimi.data.bangumi.BgmSubject
import com.panpan.tsukimi.data.bangumi.CollectionType
import com.panpan.tsukimi.source.FinderState
import com.panpan.tsukimi.source.SourceSession
import com.panpan.tsukimi.source.SubjectRef
import com.panpan.tsukimi.ui.nav.ScreenModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** 详情页：番剧信息、分集、收藏状态；同时启动片源预热。 */
class DetailModel(private val graph: AppGraph, val subjectId: Int) : ScreenModel() {
    val subject = MutableStateFlow<BgmSubject?>(null)
    val episodes = MutableStateFlow<List<BgmEpisode>>(emptyList())
    val error = MutableStateFlow<String?>(null)
    val collection = MutableStateFlow<CollectionType?>(null)
    val watched = MutableStateFlow<Set<Int>>(emptySet())
    val finder = MutableStateFlow<StateFlow<FinderState>?>(null)
    /** 前传、续集、剧场版等关联动画。 */
    val related = MutableStateFlow<List<BgmRelated>>(emptyList())
    private var session: SourceSession? = null

    init {
        load()
        scope.launch {
            graph.networkBack.collect { if (error.value != null) load() }
        }
        scope.launch {
            graph.bangumiUpdated.collect { id ->
                if (id == subjectId) loadUserState()
            }
        }
    }

    fun load() {
        scope.launch {
            error.value = null
            try {
                val s = graph.bangumi.subject(subjectId)
                subject.value = s
                // 进入详情页立即开始找源（预热），用户按播放时多半已经找好了
                session = graph.finder.session(SubjectRef(s.id, s.searchNames)).also { finder.value = it.state }
                episodes.value = graph.bangumi.episodes(subjectId)
                launch { runCatching { graph.bangumi.related(subjectId) }.onSuccess { related.value = it } }
                loadUserState()
            } catch (e: Exception) {
                error.value = "加载失败：${e.message}"
            }
        }
    }

    private suspend fun loadUserState() {
        val s = graph.settings.current
        if (!s.bangumiLoggedIn) return
        runCatching { graph.bangumi.collectionOf(s.bangumiUsername, subjectId) }
            .onSuccess { collection.value = CollectionType.of(it?.type) }
        if (collection.value != null) {
            runCatching { graph.bangumi.episodeStatus(subjectId) }
                .onSuccess { list -> watched.value = list.filter { it.type == 2 }.map { it.episode.id }.toSet() }
        }
    }

    /** 收藏状态循环切换：想看 → 在看 → 看过 → 想看。 */
    fun cycleCollection() {
        val s = graph.settings.current
        if (!s.bangumiLoggedIn) {
            graph.toast("请先在「设置」里扫码登录 Bangumi")
            return
        }
        val next = when (collection.value) {
            CollectionType.Wish -> CollectionType.Doing
            CollectionType.Doing -> CollectionType.Done
            CollectionType.Done -> CollectionType.Wish
            else -> CollectionType.Doing
        }
        scope.launch {
            runCatching { graph.bangumi.setCollection(subjectId, next) }
                .onSuccess {
                    collection.value = next
                    graph.notifyBangumiUpdated(subjectId)
                    graph.toast("已标记为「${next.label}」")
                }
                .onFailure { graph.toast("收藏失败：${it.message}") }
        }
    }

    /** 默认要播的集：本地记录的那一集；否则第一个未看过的；否则第一集。 */
    fun suggestedEpisodeIndex(): Int {
        val eps = episodes.value
        if (eps.isEmpty()) return 0
        graph.local.lastRecord(subjectId)?.let { r ->
            val idx = r.episodeIndex.coerceIn(0, eps.lastIndex)
            // 上次看完了就接下一集
            return if (r.durationMs > 0 && r.positionMs > r.durationMs * 0.9 && idx < eps.lastIndex) idx + 1 else idx
        }
        val w = watched.value
        val firstUnwatched = eps.indexOfFirst { it.id !in w }
        return if (firstUnwatched >= 0) firstUnwatched else 0
    }
}
