package com.panpan.tsukimi.source

import android.util.Log
import com.panpan.tsukimi.core.Episodes
import com.panpan.tsukimi.core.Titles
import com.panpan.tsukimi.data.resolve.ResolvedStream
import com.panpan.tsukimi.data.resolve.VideoSniffer
import com.panpan.tsukimi.data.rule.KazumiRule
import com.panpan.tsukimi.data.rule.RuleEngine
import com.panpan.tsukimi.data.rule.RuleEpisode
import com.panpan.tsukimi.data.rule.RuleException
import com.panpan.tsukimi.data.rule.RuleRepository
import com.panpan.tsukimi.data.rule.RuleRoad
import com.panpan.tsukimi.data.store.LocalData
import com.panpan.tsukimi.data.store.RuleHealth
import com.panpan.tsukimi.data.store.SourceMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/** 用于搜索与匹配的条目信息。 */
data class SubjectRef(val id: Int, val names: List<String>) {
    val primaryName: String get() = names.firstOrNull().orEmpty()
}

data class SourceCandidate(
    val rule: KazumiRule,
    val title: String,
    val detailUrl: String,
    val match: Double,
    val remembered: Boolean = false,
    val roadHint: Int = 0,
) {
    val key: String get() = rule.name
}

enum class RuleStatus { Searching, Found, NotFound, Failed }

data class RuleProgress(
    val ruleName: String,
    val status: RuleStatus,
    val candidate: SourceCandidate? = null,
    val message: String = "",
    val elapsedMs: Long = 0,
)

data class FinderState(
    val progress: Map<String, RuleProgress> = emptyMap(),
    val totalRules: Int = 0,
    val done: Boolean = false,
    val ranked: List<SourceCandidate> = emptyList(),
    /** 本次会话里解析或播放失败过的源 → 原因（换源面板展示）。 */
    val failures: Map<String, String> = emptyMap(),
) {
    val finishedCount: Int get() = progress.values.count { it.status != RuleStatus.Searching }
    val foundCount: Int get() = ranked.size
}

data class PlayableSource(
    val candidate: SourceCandidate,
    val roads: List<RuleRoad>,
    val roadIndex: Int,
    val episodeIndexInRoad: Int,
    val episode: RuleEpisode,
    val stream: ResolvedStream,
)

sealed interface ResolveEvent {
    data class Trying(val ruleName: String) : ResolveEvent
    data class Failed(val ruleName: String, val reason: String) : ResolveEvent
}

class NoSourceException(val reasons: List<String>) :
    Exception(if (reasons.isEmpty()) "没有找到可用片源" else "没有可用片源：\n" + reasons.takeLast(6).joinToString("\n"))

/**
 * 片源会话：一部番一个。进入详情页即开始并发搜索（预热），播放时按排序对冲解析。
 * 会话在离开页面后仍保留一段时间（LRU），返回时无需重新找源。
 */
class SourceSession internal constructor(
    val subject: SubjectRef,
    private val rules: RuleRepository,
    private val engine: RuleEngine,
    private val sniffer: VideoSniffer,
    private val local: LocalData,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(FinderState())
    val state: StateFlow<FinderState> = _state.asStateFlow()

    private val roadJobs = ConcurrentHashMap<String, Deferred<List<RuleRoad>>>()
    private val streamCache = ConcurrentHashMap<String, ResolvedStream>()
    private val changes = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    var current: PlayableSource? = null
        private set

    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            var active = rules.activeRules()
            // 首次启动时规则可能还在同步：等同步结束再搜索
            if (active.isEmpty() && rules.syncing.value) {
                rules.syncing.first { !it }
                active = rules.activeRules()
            }
            _state.value = FinderState(totalRules = active.size)
            val memory = local.sourceMemory.value[subject.id]
            val memRule = memory?.let { m -> active.firstOrNull { it.name == m.ruleName } }
            if (memory != null && memRule != null) {
                val c = SourceCandidate(memRule, memory.title, memory.detailUrl, 1.0, remembered = true, roadHint = memory.roadIndex)
                put(RuleProgress(memRule.name, RuleStatus.Found, c, "上次使用"))
                prefetchRoads(c)
                // 有记忆源时稍等片刻再全网搜索，把带宽留给记忆源
                delay(1500)
            }
            val sem = Semaphore(SEARCH_PARALLEL)
            val jobs = active.filter { it.name != memRule?.name }.map { rule ->
                launch { sem.withPermit { searchRule(rule) } }
            }
            jobs.forEach { it.join() }
            _state.update { it.copy(done = true) }
            changes.trySend(Unit)
        }
    }

    fun close() = scope.cancel()

    private fun health(name: String): RuleHealth = local.ruleHealth.value[name] ?: RuleHealth()

    private fun score(c: SourceCandidate): Double =
        if (c.remembered) 10.0 else c.match * 0.55 + health(c.key).successRate * 0.30 + health(c.key).speedScore * 0.15

    private fun put(p: RuleProgress) {
        _state.update { s ->
            val progress = s.progress + (p.ruleName to p)
            val ranked = progress.values.mapNotNull { it.candidate }.sortedByDescending { score(it) }
            s.copy(progress = progress, ranked = ranked)
        }
        changes.trySend(Unit)
    }

    private suspend fun searchRule(rule: KazumiRule) {
        val t0 = System.currentTimeMillis()
        put(RuleProgress(rule.name, RuleStatus.Searching))
        val keywords = buildList {
            add(subject.primaryName)
            add(Titles.stripSeason(subject.primaryName))
            // 中文别名优先（国内站点多用中文名），其次原名
            addAll(subject.names.drop(2).filter { n -> n.any { it.code in 0x4E00..0x9FFF } })
            subject.names.getOrNull(1)?.let { add(it) }
        }.filter { it.isNotBlank() }.distinct().take(3)
        var lastError: String? = null
        var best: Pair<com.panpan.tsukimi.data.rule.SearchItem, Double>? = null
        for (kw in keywords) {
            try {
                val items = withTimeout(SEARCH_TIMEOUT_MS) { engine.search(rule, kw) }
                val top = items.map { it to Titles.matchScore(subject.names, it.name) }.maxByOrNull { it.second }
                if (top != null && top.second > (best?.second ?: 0.0)) best = top
                if ((best?.second ?: 0.0) >= GOOD_MATCH) break
                lastError = "没有匹配的条目"
            } catch (e: CancellationException) {
                if (e is kotlinx.coroutines.TimeoutCancellationException) {
                    lastError = "搜索超时"
                    break
                }
                throw e
            } catch (e: RuleException.NoResult) {
                if (lastError == null) lastError = "没有搜索结果"
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                break
            }
        }
        val b = best
        Log.d(TAG, "[${rule.name}] 搜索 ${keywords.joinToString("|")} → ${b?.first?.name} (${"%.2f".format(b?.second ?: 0.0)}) ${if ((b?.second ?: 0.0) >= MIN_MATCH) "" else lastError.orEmpty()} ${System.currentTimeMillis() - t0}ms")
        if (b != null && b.second >= MIN_MATCH) {
            val c = SourceCandidate(rule, b.first.name, b.first.src, b.second)
            put(RuleProgress(rule.name, RuleStatus.Found, c, b.first.name, System.currentTimeMillis() - t0))
            local.recordHealth(rule.name, search = true, ok = true)
            if (b.second >= 0.8) prefetchRoads(c)
            return
        }
        if (b != null) lastError = "没有匹配的条目"
        val failed = lastError != "没有搜索结果" && lastError != "没有匹配的条目"
        put(RuleProgress(rule.name, if (failed) RuleStatus.Failed else RuleStatus.NotFound, null, lastError.orEmpty(), System.currentTimeMillis() - t0))
        if (failed) local.recordHealth(rule.name, search = true, ok = false, error = lastError.orEmpty())
    }

    private fun prefetchRoads(c: SourceCandidate) {
        roadJobs.computeIfAbsent(c.key) {
            scope.async { engine.chapters(c.rule, c.detailUrl) }
        }
    }

    suspend fun roadsOf(c: SourceCandidate): List<RuleRoad> {
        val job = roadJobs.compute(c.key) { _, old ->
            if (old == null || old.isCancelled) {
                scope.async { engine.chapters(c.rule, c.detailUrl) }
            } else old
        }!!
        return job.await()
    }

    /** 等到有足够好的候选（或搜索结束/超时）再开始解析，避免过早选中差源。 */
    private suspend fun awaitCandidates() {
        withTimeoutOrNull(CANDIDATE_WAIT_MS) {
            state.first { s -> s.done || s.ranked.any { it.remembered || it.match >= 0.85 } }
        }
        if (_state.value.ranked.isEmpty()) {
            state.first { it.done || it.ranked.isNotEmpty() }
        }
    }

    /**
     * 自动选源并解析某一集：先试排序最高的源，[HEDGE_DELAY_MS] 内没出流就并行试下一个，谁先成功用谁。
     */
    suspend fun resolve(
        episodeNumber: Int,
        episodeIndex: Int,
        totalEpisodes: Int = 0,
        exclude: Set<String> = emptySet(),
        onEvent: (ResolveEvent) -> Unit = {},
    ): PlayableSource = coroutineScope {
        start()
        awaitCandidates()
        val tried = exclude.toMutableSet()
        val failures = mutableListOf<String>()
        val winner = CompletableDeferred<PlayableSource>()
        val running = mutableListOf<Job>()
        var lastLaunch = 0L

        fun next(): SourceCandidate? = _state.value.ranked.firstOrNull { it.key !in tried }

        while (!winner.isCompleted) {
            val active = running.count { it.isActive }
            val candidate = if (active < MAX_ATTEMPTS_PARALLEL) next() else null
            val hedgeDue = System.currentTimeMillis() - lastLaunch >= HEDGE_DELAY_MS
            if (candidate != null && (active == 0 || hedgeDue)) {
                tried += candidate.key
                lastLaunch = System.currentTimeMillis()
                running += launch {
                    try {
                        val ps = attempt(candidate, episodeNumber, episodeIndex, onEvent, totalEpisodes)
                        winner.complete(ps)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val reason = e.message ?: e.javaClass.simpleName
                        synchronized(failures) { failures += "${candidate.key}：$reason" }
                        onEvent(ResolveEvent.Failed(candidate.key, reason))
                    } finally {
                        changes.trySend(Unit)
                    }
                }
                continue
            }
            if (active == 0 && candidate == null && _state.value.done) {
                throw NoSourceException(synchronized(failures) { failures.toList() })
            }
            val wait = if (candidate != null) (HEDGE_DELAY_MS - (System.currentTimeMillis() - lastLaunch)).coerceAtLeast(50) else 1000
            withTimeoutOrNull(wait) { changes.receive() }
        }
        running.forEach { it.cancel() }
        winner.await().also { current = it }
    }

    /** 手动指定片源（换源面板）。 */
    suspend fun resolveWith(
        candidate: SourceCandidate,
        episodeNumber: Int,
        episodeIndex: Int,
        roadIndex: Int? = null,
    ): PlayableSource {
        val c = if (roadIndex != null) candidate.copy(roadHint = roadIndex) else candidate
        return attempt(c, episodeNumber, episodeIndex, onEvent = {}).also { current = it }
    }

    private suspend fun attempt(
        c: SourceCandidate,
        episodeNumber: Int,
        episodeIndex: Int,
        onEvent: (ResolveEvent) -> Unit,
        totalEpisodes: Int = 0,
    ): PlayableSource {
        onEvent(ResolveEvent.Trying(c.key))
        Log.d(TAG, "[${c.key}] 尝试解析第 $episodeNumber 集（${c.title}）")
        val t0 = System.currentTimeMillis()
        try {
            val roads = roadsOf(c)
            // 集数差得离谱（如 12 集的外传对上 1000+ 集的长篇）多半不是同一部
            val maxEps = roads.maxOfOrNull { it.episodes.size } ?: 0
            if (!c.remembered && totalEpisodes >= 24 && maxEps * 10 < totalEpisodes) {
                throw IllegalStateException("集数不符（$maxEps / $totalEpisodes），疑似不是同一部")
            }
            val (roadIdx, epIdx) = pickEpisode(roads, c.roadHint, episodeNumber, episodeIndex)
                ?: throw IllegalStateException("该源没有第 $episodeNumber 集")
            val ep = roads[roadIdx].episodes[epIdx]
            val cached = streamCache[ep.url]?.takeIf { System.currentTimeMillis() - it.resolvedAt < STREAM_TTL_MS }
            val stream = cached ?: sniffer.resolve(ep.url, c.rule).also { streamCache[ep.url] = it }
            if (cached == null) local.recordHealth(c.key, search = false, ok = true, elapsedMs = System.currentTimeMillis() - t0)
            Log.d(TAG, "[${c.key}] 解析成功 ${System.currentTimeMillis() - t0}ms: ${stream.url}")
            return PlayableSource(c, roads, roadIdx, epIdx, ep, stream)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "[${c.key}] 解析失败 ${System.currentTimeMillis() - t0}ms: ${e.message ?: e.javaClass.simpleName}")
            noteFailure(c.key, e.message ?: e.javaClass.simpleName)
            local.recordHealth(c.key, search = false, ok = false, error = e.message.orEmpty())
            throw e
        }
    }

    /** 调试用：解析某个候选源（不改变当前源、不记失败）。 */
    suspend fun debugAttempt(c: SourceCandidate, episodeNumber: Int, episodeIndex: Int): PlayableSource =
        attempt(c, episodeNumber, episodeIndex, onEvent = {})

    /** 播放器确认能播后调用：记住片源，下次直接用。 */
    suspend fun markPlaying(ps: PlayableSource) {
        local.sourceMemory.update {
            it + (subject.id to SourceMemory(ps.candidate.key, ps.candidate.title, ps.candidate.detailUrl, ps.roadIndex))
        }
    }

    /** 播放器报错：让这个流失效并降低该源的健康度。 */
    private fun noteFailure(key: String, reason: String) {
        _state.update { it.copy(failures = it.failures + (key to reason)) }
    }

    suspend fun markBroken(ps: PlayableSource, reason: String) {
        noteFailure(ps.candidate.key, reason)
        streamCache.remove(ps.episode.url)
        local.recordHealth(ps.candidate.key, search = false, ok = false, error = reason)
        val mem = local.sourceMemory.value[subject.id]
        if (mem?.ruleName == ps.candidate.key) local.sourceMemory.update { it - subject.id }
    }

    /** 预解析下一集（播到 70% 时调用），只用当前片源。 */
    fun prefetch(episodeNumber: Int, episodeIndex: Int) {
        val c = current?.candidate ?: return
        scope.launch {
            runCatching {
                val roads = roadsOf(c)
                val (r, e) = pickEpisode(roads, current?.roadIndex ?: c.roadHint, episodeNumber, episodeIndex) ?: return@launch
                val url = roads[r].episodes[e].url
                if (streamCache[url] == null) streamCache[url] = sniffer.resolve(url, c.rule)
                Log.d(TAG, "预解析完成：第 $episodeNumber 集")
            }
        }
    }

    companion object {
        private const val TAG = "SourceSession"
        private const val SEARCH_PARALLEL = 6
        private const val SEARCH_TIMEOUT_MS = 9_000L
        private const val CANDIDATE_WAIT_MS = 3_000L
        private const val HEDGE_DELAY_MS = 3_000L
        private const val MAX_ATTEMPTS_PARALLEL = 2
        private const val STREAM_TTL_MS = 20 * 60_000L
        const val MIN_MATCH = 0.72
        private const val GOOD_MATCH = 0.9

        /** 在线路中定位某一集：先按集名里的数字匹配，再按序号回退。返回（线路下标, 集下标）。 */
        fun pickEpisode(roads: List<RuleRoad>, roadHint: Int, number: Int, index: Int): Pair<Int, Int>? {
            val order = (listOf(roadHint) + roads.indices.filter { it != roadHint }).filter { it in roads.indices }
            for (r in order) {
                val i = roads[r].episodes.indexOfFirst { Episodes.parseNumber(it.name)?.toInt() == number }
                if (i >= 0) return r to i
            }
            for (r in order) if (index in roads[r].episodes.indices) return r to index
            return null
        }
    }
}

/** 管理各番剧的片源会话（最多保留 4 个）。 */
class SourceFinder(
    private val rules: RuleRepository,
    private val engine: RuleEngine,
    private val sniffer: VideoSniffer,
    private val local: LocalData,
) {
    private val sessions = object : LinkedHashMap<Int, SourceSession>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, SourceSession>): Boolean {
            if (size > 4) {
                eldest.value.close()
                return true
            }
            return false
        }
    }

    @Synchronized
    fun session(subject: SubjectRef): SourceSession =
        sessions.getOrPut(subject.id) { SourceSession(subject, rules, engine, sniffer, local) }.also { it.start() }

    /** 规则变化后丢弃会话，下次重新搜索。 */
    @Synchronized
    fun invalidate(subjectId: Int? = null) {
        if (subjectId == null) {
            sessions.values.forEach { it.close() }
            sessions.clear()
        } else sessions.remove(subjectId)?.close()
    }
}
