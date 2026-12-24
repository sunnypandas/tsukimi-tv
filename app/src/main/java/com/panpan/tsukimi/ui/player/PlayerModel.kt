package com.panpan.tsukimi.ui.player

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.panpan.tsukimi.AppGraph
import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.data.bangumi.BgmEpisode
import com.panpan.tsukimi.data.bangumi.BgmSubject
import com.panpan.tsukimi.data.bangumi.CollectionType
import com.panpan.tsukimi.data.danmaku.DanmakuAnime
import com.panpan.tsukimi.data.danmaku.danmuApiConfiguration
import com.panpan.tsukimi.data.danmaku.DanmakuItem
import com.panpan.tsukimi.data.resolve.CapturedPlaylist
import com.panpan.tsukimi.data.store.AppSettings
import com.panpan.tsukimi.data.store.DanmakuProvider
import com.panpan.tsukimi.data.store.SeriesPrefs
import com.panpan.tsukimi.data.store.WatchRecord
import com.panpan.tsukimi.source.FinderState
import com.panpan.tsukimi.source.PlayableSource
import com.panpan.tsukimi.source.ResolveEvent
import com.panpan.tsukimi.source.SourceCandidate
import com.panpan.tsukimi.source.SourceSession
import com.panpan.tsukimi.source.SubjectRef
import com.panpan.tsukimi.ui.nav.ScreenModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

sealed interface PlayerPhase {
    data object LoadingInfo : PlayerPhase
    data class Resolving(val trying: List<String>, val failed: List<String>, val startedAt: Long) : PlayerPhase
    data object Buffering : PlayerPhase
    data object Playing : PlayerPhase
    data class Error(val message: String) : PlayerPhase
}

class PlayerModel(private val graph: AppGraph, val subjectId: Int, startIndex: Int) : ScreenModel() {
    private val playbackHttp = Http.playbackClient(graph.siteHttp)
    private val dataSourceFactory = OkHttpDataSource.Factory(playbackHttp)
    private val startup = StartupBufferTimeout()

    val player: ExoPlayer = ExoPlayer.Builder(graph.app)
        .setLoadControl(
            // 1 秒缓冲即开播，减少起播等待
            DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 60_000, 1_000, 2_500).build(),
        )
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
        .build()

    val subject = MutableStateFlow<BgmSubject?>(null)
    val episodes = MutableStateFlow<List<BgmEpisode>>(emptyList())
    val episodeIndex = MutableStateFlow(startIndex.coerceAtLeast(0))
    val phase = MutableStateFlow<PlayerPhase>(PlayerPhase.LoadingInfo)
    val playable = MutableStateFlow<PlayableSource?>(null)
    val isPlaying = MutableStateFlow(false)
    val position = MutableStateFlow(0L)
    val duration = MutableStateFlow(0L)
    val buffered = MutableStateFlow(0L)
    val danmaku = MutableStateFlow<List<DanmakuItem>>(emptyList())
    val danmakuStatus = MutableStateFlow("")
    /** 手动选择弹幕来源：搜索结果（null 表示还没搜）。 */
    val danmakuResults = MutableStateFlow<List<DanmakuAnime>?>(null)
    val danmakuSearching = MutableStateFlow(false)
    val speed = MutableStateFlow(graph.settings.current.player.speed)
    /** 本番的片头/片尾设置。 */
    val series: StateFlow<SeriesPrefs> = graph.local.seriesPrefs.state
        .map { it[subjectId] ?: SeriesPrefs() }
        .stateIn(scope, SharingStarted.Eagerly, graph.local.seriesPrefs.value[subjectId] ?: SeriesPrefs())

    private val initialIndex = startIndex
    private var historyOnly: WatchRecord? = null
    private fun sourceIndex(index: Int): Int {
        val record = historyOnly ?: return index
        return record.indexFor(episodes.value[index].number)
    }
    private var session: SourceSession? = null
    /** 片源搜索状态（换源面板用）；会话建立前为 null。 */
    val finder = MutableStateFlow<StateFlow<FinderState>?>(null)

    private var playJob: Job? = null
    private var danmakuJob: Job? = null
    private var danmakuSearchJob: Job? = null
    private var danmakuSearchConnection: Triple<DanmakuProvider, String, String>? = null
    private var readyOnce = false
    private var pendingSeekMs = 0L
    /** 手动换源后、新源起播前：原来的源和位置，新源失败时切回。 */
    private var revertTo: Pair<PlayableSource, Long>? = null
    private var markedWatched = false
    private var outroHandled = false
    private var prefetched = false
    private var retriedSameSource = false
    private var excluded = mutableSetOf<String>()

    init {
        if (com.panpan.tsukimi.BuildConfig.DEBUG) {
            scope.launch { phase.collect { Log.d(TAG, "阶段: ${it.javaClass.simpleName} ${(it as? PlayerPhase.Error)?.message.orEmpty()}") } }
            graph.debugProbe = {
                val s = session
                val ep = episodes.value.getOrNull(episodeIndex.value)
                if (s != null && ep != null) com.panpan.tsukimi.server.DebugHooks.runSourceProbe(playbackHttp, s, ep.number, sourceIndex(episodeIndex.value))
            }
        }
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData,
                error: IOException,
                wasCanceled: Boolean,
            ) {
                val type = if (mediaLoadData.dataType == C.DATA_TYPE_MANIFEST) "播放列表" else "媒体"
                Log.w(TAG, "[${playable.value?.candidate?.key}] $type 加载失败 host=${loadEventInfo.uri.host} " +
                    "offset=${loadEventInfo.dataSpec.position} bytes=${loadEventInfo.bytesLoaded} " +
                    "ms=${loadEventInfo.loadDurationMs} ${error.javaClass.simpleName}/${error.cause?.javaClass?.simpleName}")
            }
        })
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        if (!readyOnce) {
                            readyOnce = true
                            revertTo = null
                            playable.value?.let { ps -> scope.launch { session?.markPlaying(ps) } }
                        }
                        phase.value = PlayerPhase.Playing
                    }
                    Player.STATE_BUFFERING -> if (readyOnce) phase.value = PlayerPhase.Buffering
                    Player.STATE_ENDED -> onEnded()
                    else -> {}
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying.value = playing
                graph.playing.value = playing
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "播放出错: ${error.errorCodeName}", error)
                onPlaybackError(error.errorCodeName)
            }
        })
        player.setPlaybackSpeed(speed.value)
        startTicker()
        // 手机遥控
        scope.launch {
            graph.playerCommands.collect { c ->
                when (c.cmd) {
                    "toggle" -> togglePlay()
                    "seek" -> seekTo(player.currentPosition + c.value)
                    "seekTo" -> seekTo(c.value)
                    "next" -> next()
                    "prev" -> previous()
                    "skipIntro" -> skipIntro()
                    "danmaku" -> graph.settings.update { it.copy(danmaku = it.danmaku.copy(enabled = !it.danmaku.enabled)) }
                }
            }
        }
        // 当前服务或简繁转换设置变化时，重新加载当前集弹幕。
        scope.launch {
            var connection = danmakuConnection(graph.settings.current)
            graph.settings.settings.map { danmakuConnection(it) to it.danmaku.chConvert }
                .distinctUntilChanged().drop(1).collect { (current, _) ->
                    val changed = current != connection
                    if (changed) {
                        danmakuSearchJob?.cancel()
                        danmakuSearchConnection = null
                        danmakuSearching.value = false
                        danmakuResults.value = null
                        connection = current
                    }
                    if (subject.value != null) reloadDanmaku(force = changed)
                }
        }
        scope.launch { loadInfo(startIndex) }
    }

    private suspend fun loadInfo(startIndex: Int) {
        try {
            graph.local.awaitLoaded()
            graph.settings.awaitLoaded()
            val record = graph.local.lastRecord(subjectId)
            val info = playbackInfo(record, startIndex) {
                val s = graph.bangumi.subject(subjectId)
                graph.finder.session(SubjectRef(s.id, s.searchNames))
                PlaybackInfo(s, graph.bangumi.episodes(subjectId))
            }
            historyOnly = info.historyOnly
            if (historyOnly != null) {
                Log.w(TAG, "番剧信息不可用，使用历史记录续播第 ${historyOnly?.episodeNumber} 集")
                graph.toast("暂时无法获取分集列表，按历史记录续播本集")
            }
            subject.value = info.subject
            val eps = info.episodes
            episodes.value = eps
            if (eps.isEmpty()) {
                phase.value = PlayerPhase.Error("Bangumi 上还没有这部番的分集信息")
                return
            }
            val idx = if (startIndex >= 0) startIndex else record?.episodeIndex ?: 0
            playEpisode(idx.coerceIn(0, eps.lastIndex))
            if (info.historyOnly != null) scope.launch { recoverEpisodes() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            phase.value = PlayerPhase.Error("加载番剧信息失败：${e.message}")
        }
    }

    /** 直接重试分集接口，条目接口不可用时也有机会恢复。只更新列表，不重启播放。 */
    private suspend fun recoverEpisodes() {
        delay(1_000)
        val remote = try {
            graph.bangumi.episodes(subjectId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "分集信息仍不可用，保留片源选集：${e.message}")
            return
        }
        if (replaceEpisodes(remote)) historyOnly = null
    }

    private fun replaceEpisodes(list: List<BgmEpisode>): Boolean {
        val index = replacementIndex(episodes.value, episodeIndex.value, list) ?: return false
        episodes.value = list
        episodeIndex.value = index
        Log.d(TAG, "选集已恢复，共 ${list.size} 集，当前第 ${list[index].number} 集")
        return true
    }

    /** 播放某一集：自动选源（对冲解析），并从上次位置续播。 */
    fun playEpisode(
        index: Int,
        keepSource: Boolean = true,
        resumePositionMs: Long? = null,
        reloadDanmaku: Boolean = true,
    ) {
        val eps = episodes.value
        if (index !in eps.indices) return
        val ep = eps[index]
        val seasonIndex = sourceIndex(index)
        playJob?.cancel()
        player.stop()
        revertTo = null
        episodeIndex.value = index
        readyOnce = false
        markedWatched = false
        outroHandled = false
        prefetched = false
        retriedSameSource = false
        if (!keepSource || resumePositionMs == null) excluded.clear()
        pendingSeekMs = if (resumePositionMs != null) {
            resumePositionMs.coerceAtLeast(0L)
        } else {
            val record = graph.local.lastRecord(subjectId)
            val introEnd = series.value.introEndMs
            when {
                record != null && record.episodeIndex == seasonIndex && record.episodeNumber == ep.number && record.durationMs > 0 && record.positionMs < record.durationMs * 0.95 -> record.positionMs
                // 这部番标记过片头：从头播时直接跳过
                introEnd > 0 -> introEnd.also { graph.toast("已跳过片头") }
                graph.settings.current.player.autoSkipIntro -> graph.settings.current.player.introSeconds * 1000L
                else -> 0L
            }
        }
        if (reloadDanmaku) loadDanmaku(ep, index, force = false)
        val info = subject.value ?: return
        val s = graph.finder.session(SubjectRef(info.id, info.searchNames))
        session = s
        finder.value = s.state
        playJob = scope.launch {
            val started = System.currentTimeMillis()
            val trying = mutableListOf<String>()
            val failed = mutableListOf<String>()
            phase.value = PlayerPhase.Resolving(emptyList(), emptyList(), started)
            try {
                val ps = s.resolve(ep.number, seasonIndex, totalEpisodes = eps.size, exclude = excluded) { e ->
                    when (e) {
                        is ResolveEvent.Trying -> trying += e.ruleName
                        is ResolveEvent.Failed -> failed += "${e.ruleName}：${e.reason}"
                    }
                    phase.value = PlayerPhase.Resolving(trying.toList(), failed.toList(), started)
                }
                start(ps)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                phase.value = PlayerPhase.Error(e.message ?: "解析失败")
            }
        }
    }

    /** 手动换源（换源面板）。 */
    /**
     * 手动换源：解析新源期间当前画面继续播放；新源解析失败或起播失败时自动切回原来的源，
     * 不让用户掉进"播放不了"的错误页。
     */
    fun switchTo(candidate: SourceCandidate, roadIndex: Int? = null) {
        val s = session ?: return
        val ep = episodes.value.getOrNull(episodeIndex.value) ?: return
        val previous = playable.value?.takeIf { readyOnce && phase.value !is PlayerPhase.Error }
        playJob?.cancel()
        playJob = scope.launch {
            if (previous == null) {
                player.stop()
                readyOnce = false
                phase.value = PlayerPhase.Resolving(listOf(candidate.key), emptyList(), System.currentTimeMillis())
            } else {
                graph.toast("正在切换到 ${candidate.key}…")
            }
            try {
                val ps = s.resolveWith(candidate, ep.number, sourceIndex(episodeIndex.value), roadIndex)
                val resumeAt = if (previous != null) player.currentPosition else pendingSeekMs
                revertTo = previous?.let { it to player.currentPosition }
                readyOnce = false
                retriedSameSource = false
                pendingSeekMs = resumeAt
                start(ps)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (previous != null) {
                    graph.toast("${candidate.key} 不可用（${e.message}），继续播放 ${previous.candidate.key}")
                } else {
                    phase.value = PlayerPhase.Error("${candidate.key} 不可用：${e.message}")
                }
            }
        }
    }

    private fun start(ps: PlayableSource) {
        val record = historyOnly
        val road = ps.roads.getOrNull(ps.roadIndex)
        if (record != null && road != null && road.episodes.size > episodes.value.size) {
            val current = episodes.value[episodeIndex.value]
            val list = sourceEpisodes(record, current, road, ps.episodeIndexInRoad)
            if (list.size > episodes.value.size) replaceEpisodes(list)
        }
        playable.value = ps
        startup.reset()
        Log.d(TAG, "[${ps.candidate.key}] 起播 seekMs=$pendingSeekMs hls=${ps.stream.isHls}")
        dataSourceFactory.setDefaultRequestProperties(ps.stream.headers)
        val item = MediaItem.Builder()
            .setUri(ps.stream.url)
            .apply { if (ps.stream.isHls) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .build()
        val playlist = ps.stream.playlist
        if (playlist == null) {
            player.setMediaItem(item, pendingSeekMs)
        } else {
            val http = CapturedPlaylist.client(playbackHttp, ps.stream.url, playlist)
            val factory = OkHttpDataSource.Factory(http).setDefaultRequestProperties(ps.stream.headers)
            player.setMediaSource(DefaultMediaSourceFactory(factory).createMediaSource(item), pendingSeekMs)
        }
        player.prepare()
        player.playWhenReady = true
        phase.value = PlayerPhase.Buffering
    }

    private fun onPlaybackError(reason: String) {
        val ps = playable.value ?: return
        val pos = player.currentPosition
        // 手动换的源起播失败：切回原来能播的源
        val back = revertTo
        if (back != null && !readyOnce) {
            revertTo = null
            playJob = scope.launch {
                session?.markBroken(ps, reason)
                graph.toast("${ps.candidate.key} 播放失败，已切回 ${back.first.candidate.key}")
                pendingSeekMs = back.second
                start(back.first)
            }
            return
        }
        // 已经正常播过一段：先原地重试一次（多为网络抖动）
        if (readyOnce && pos > 10_000 && !retriedSameSource) {
            retriedSameSource = true
            player.prepare()
            return
        }
        // 起播或重连失败：标记坏源，自动换下一个（保持当前进度与已加载的弹幕）
        val resumeMs = if (readyOnce) pos else pendingSeekMs
        excluded += ps.candidate.key
        playJob = scope.launch {
            session?.markBroken(ps, reason)
            graph.toast("${ps.candidate.key} 播放失败，正在换源…")
            playEpisode(episodeIndex.value, keepSource = true, resumePositionMs = resumeMs, reloadDanmaku = false)
        }
    }

    private fun onEnded() {
        saveProgress()
        val next = episodeIndex.value + 1
        if (graph.settings.current.player.autoNext && next < episodes.value.size) {
            graph.toast("自动播放下一集")
            playEpisode(next)
        }
    }

    fun next() {
        val n = episodeIndex.value + 1
        if (n < episodes.value.size) playEpisode(n) else graph.toast("已经是最后一集")
    }

    fun previous() {
        val p = episodeIndex.value - 1
        if (p >= 0) playEpisode(p) else graph.toast("已经是第一集")
    }

    fun togglePlay() {
        if (player.isPlaying) player.pause() else player.play()
    }

    fun seekTo(ms: Long) {
        val d = player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        player.seekTo(ms.coerceIn(0, (d - 1000).coerceAtLeast(0)))
        position.value = player.currentPosition
    }

    /** 跳过片头：这部番标记过片头就跳到标记处，否则前进全局设置的秒数。 */
    fun skipIntro() {
        val end = series.value.introEndMs
        if (end > 0 && player.currentPosition < end) seekTo(end)
        else seekTo(player.currentPosition + graph.settings.current.player.introSeconds * 1000L)
    }

    /** 把当前位置记为这部番的片头结束。 */
    fun markIntroEnd() {
        val pos = player.currentPosition
        scope.launch { graph.local.updateSeries(subjectId) { it.copy(introEndMs = pos) } }
        graph.toast("已记住：本番片头在 ${com.panpan.tsukimi.ui.components.formatTime(pos)} 结束，以后从头播放会自动跳过")
    }

    fun adjustIntro(deltaMs: Long) {
        scope.launch {
            graph.local.updateSeries(subjectId) {
                it.copy(introEndMs = (it.introEndMs.takeIf { v -> v > 0 } ?: graph.settings.current.player.introSeconds * 1000L)
                    .plus(deltaMs).coerceIn(0, 10 * 60_000L))
            }
        }
    }

    /** 把当前位置记为这部番的片尾开始（存的是片尾长度，各集时长略有不同也适用）。 */
    fun markOutroStart() {
        val d = duration.value
        if (d <= 0) return
        val len = (d - player.currentPosition).coerceAtLeast(0)
        scope.launch { graph.local.updateSeries(subjectId) { it.copy(outroMs = len) } }
        graph.toast("已记住：本番片尾约 ${len / 1000} 秒，播到这里会直接下一集")
    }

    fun adjustOutro(deltaMs: Long) {
        scope.launch {
            graph.local.updateSeries(subjectId) {
                it.copy(outroMs = (it.outroMs.takeIf { v -> v > 0 } ?: 90_000L).plus(deltaMs).coerceIn(0, 10 * 60_000L))
            }
        }
    }

    fun clearSeriesMarks() {
        scope.launch { graph.local.updateSeries(subjectId) { SeriesPrefs() } }
        graph.toast("已清除本番的片头/片尾标记")
    }

    fun setSpeed(v: Float) {
        speed.value = v
        player.setPlaybackSpeed(v)
        scope.launch { graph.settings.update { it.copy(player = it.player.copy(speed = v)) } }
    }

    private fun danmakuConnection(settings: AppSettings) = when (settings.danmakuProvider) {
        DanmakuProvider.DANDANPLAY -> Triple(settings.danmakuProvider, settings.dandanAppId, settings.dandanAppSecret)
        DanmakuProvider.DANMU_API -> {
            val (url, token) = settings.danmuApiConfiguration() ?: ("" to "")
            Triple(settings.danmakuProvider, url, token)
        }
    }

    private fun loadDanmaku(ep: BgmEpisode, index: Int, force: Boolean = false) {
        danmakuJob?.cancel()
        danmaku.value = emptyList()
        val settings = graph.settings.current
        val connection = danmakuConnection(settings)
        val repository = graph.danmaku
        if (!repository.configured) {
            danmakuStatus.value = "${settings.danmakuProvider.displayName}未配置，请在手机控制台填写"
            return
        }
        danmakuStatus.value = "弹幕加载中…"
        val seasonIndex = sourceIndex(index)
        danmakuJob = scope.launch {
            try {
                val name = subject.value?.displayName.orEmpty()
                val load = repository.load(
                    subjectId,
                    name,
                    ep.number,
                    seasonIndex,
                    settings.danmaku.chConvert,
                    forceRefresh = force,
                )
                if (connection != danmakuConnection(graph.settings.current)) return@launch
                danmaku.value = load.items
                danmakuStatus.value = (if (load.items.isEmpty()) "没有找到弹幕" else "弹幕 ${load.items.size} 条") + " · ${load.source}"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                danmakuStatus.value = "弹幕加载失败：${e.message}"
            }
        }
    }

    fun searchDanmaku(keyword: String) {
        if (keyword.isBlank()) return
        danmakuSearchJob?.cancel()
        danmakuResults.value = null
        danmakuSearchConnection = null
        val repository = graph.danmaku
        val connection = danmakuConnection(graph.settings.current)
        danmakuSearchJob = scope.launch {
            danmakuSearching.value = true
            try {
                val results = repository.search(keyword.trim())
                if (connection == danmakuConnection(graph.settings.current)) {
                    danmakuSearchConnection = connection
                    danmakuResults.value = results
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                graph.toast("弹幕搜索失败：${e.message}")
            } finally {
                if (isActive) danmakuSearching.value = false
            }
        }
    }

    /** 当前这一集对应 [anime] 的第 [pickedIndex] 集；之后各集按同样的偏移对齐。 */
    fun bindDanmaku(anime: DanmakuAnime, pickedIndex: Int) {
        val connection = danmakuConnection(graph.settings.current)
        if (danmakuSearchConnection != connection || danmakuResults.value?.contains(anime) != true) return
        val repository = graph.danmaku
        val index = sourceIndex(episodeIndex.value)
        scope.launch {
            repository.bind(subjectId, anime, index, pickedIndex)
            if (connection == danmakuConnection(graph.settings.current)) {
                danmakuSearchConnection = null
                danmakuResults.value = null
                reloadDanmaku()
            }
        }
    }

    fun unbindDanmaku() {
        val repository = graph.danmaku
        scope.launch {
            repository.unbind(subjectId)
            reloadDanmaku()
        }
    }

    fun reloadDanmaku(force: Boolean = true) {
        episodes.value.getOrNull(episodeIndex.value)?.let { loadDanmaku(it, episodeIndex.value, force = force) }
    }

    private fun startTicker() {
        scope.launch {
            var lastSave = 0L
            while (isActive) {
                // Media3 会在同一个源上多次重试。首次就绪前，持续没有缓冲进展才换源。
                if (!readyOnce && phase.value == PlayerPhase.Buffering && player.playWhenReady &&
                    player.playbackState == Player.STATE_BUFFERING
                ) {
                    if (startup.stalled(SystemClock.elapsedRealtime(), player.totalBufferedDuration)) {
                        Log.w(TAG, "[${playable.value?.candidate?.key}] 起播缓冲超时 seekMs=$pendingSeekMs")
                        player.stop()
                        onPlaybackError("起播缓冲超时")
                    }
                } else {
                    startup.reset()
                }
                position.value = player.currentPosition
                buffered.value = player.bufferedPosition
                duration.value = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
                subject.value?.let { s ->
                    val ep = episodes.value.getOrNull(episodeIndex.value)
                    graph.nowPlaying.value = com.panpan.tsukimi.NowPlaying(
                        title = s.displayName,
                        episode = ep?.let { "第 ${it.number} 集 ${it.title}".trim() }.orEmpty(),
                        positionMs = position.value,
                        durationMs = duration.value,
                        playing = player.isPlaying,
                    )
                }
                val d = duration.value
                if (readyOnce && d > 0) {
                    val ratio = position.value.toFloat() / d
                    if (!prefetched && ratio > 0.7f) {
                        prefetched = true
                        val n = episodeIndex.value + 1
                        episodes.value.getOrNull(n)?.let { session?.prefetch(it.number, sourceIndex(n)) }
                    }
                    if (!markedWatched && ratio > 0.85f) {
                        markedWatched = true
                        syncWatched()
                    }
                    // 播到标记过的片尾：直接下一集
                    val outro = series.value.outroMs
                    if (!outroHandled && outro > 0 && d > outro + 60_000 && position.value >= d - outro && player.isPlaying) {
                        outroHandled = true
                        val n = episodeIndex.value + 1
                        if (graph.settings.current.player.autoNext && n < episodes.value.size) {
                            if (!markedWatched) {
                                markedWatched = true
                                syncWatched()
                            }
                            saveProgress()
                            graph.toast("跳过片尾，播放下一集")
                            playEpisode(n)
                        }
                    }
                    if (System.currentTimeMillis() - lastSave > 5_000) {
                        lastSave = System.currentTimeMillis()
                        saveProgress()
                    }
                }
                delay(500)
            }
        }
    }

    private fun saveProgress(target: kotlinx.coroutines.CoroutineScope = scope) {
        val s = subject.value ?: return
        val ep = episodes.value.getOrNull(episodeIndex.value) ?: return
        if (!readyOnce) return
        val record = WatchRecord(
            subjectId = subjectId,
            subjectName = s.displayName,
            cover = s.images?.poster ?: graph.local.lastRecord(subjectId)?.cover,
            episodeIndex = sourceIndex(episodeIndex.value),
            episodeNumber = ep.number,
            episodeTitle = ep.title,
            positionMs = player.currentPosition,
            durationMs = player.duration.takeIf { it > 0 } ?: historyOnly?.durationMs ?: duration.value,
        )
        target.launch { graph.local.saveProgress(record) }
    }

    private fun syncWatched() {
        val st = graph.settings.current
        if (!st.bangumiLoggedIn || !st.syncProgressToBangumi) return
        val ep = episodes.value.getOrNull(episodeIndex.value) ?: return
        if (ep.id <= 0) return
        scope.launch {
            val ok = runCatching { graph.bangumi.markEpisodeWatched(ep.id) }.isSuccess ||
                runCatching {
                    // 未收藏的条目需要先收藏为“在看”
                    graph.bangumi.setCollection(subjectId, CollectionType.Doing)
                    graph.bangumi.markEpisodeWatched(ep.id)
                }.isSuccess
            if (ok) {
                graph.notifyBangumiUpdated(subjectId)
                graph.toast("已同步到 Bangumi：第 ${ep.number} 集看过")
            }
        }
    }

    /** 应用退到后台（如按电视 Home 键）：暂停播放并立即保存进度与触发同步，防止后台出声或进程被杀丢进度。 */
    fun onBackgrounded() {
        if (player.isPlaying) player.pause()
        saveProgress(graph.appScope)
        graph.onPlaybackClosed()
    }

    /** 出错页的“重试”：清空已排除的源，重新自动选源。 */
    fun retry() {
        if (episodes.value.isEmpty()) {
            phase.value = PlayerPhase.LoadingInfo
            playJob?.cancel()
            playJob = scope.launch { loadInfo(initialIndex) }
        } else {
            graph.finder.invalidate(subjectId)
            playEpisode(episodeIndex.value, keepSource = false)
        }
    }

    override fun onCleared() {
        if (com.panpan.tsukimi.BuildConfig.DEBUG) graph.debugProbe = null
        graph.playing.value = false
        graph.nowPlaying.value = null
        graph.onPlaybackClosed()
        saveProgress(graph.appScope)
        player.release()
    }

    companion object {
        private const val TAG = "PlayerModel"
    }
}
