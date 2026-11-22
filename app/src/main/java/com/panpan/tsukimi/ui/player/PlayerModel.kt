package com.panpan.tsukimi.ui.player

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.panpan.tsukimi.AppGraph
import com.panpan.tsukimi.data.bangumi.BgmEpisode
import com.panpan.tsukimi.data.bangumi.BgmSubject
import com.panpan.tsukimi.data.bangumi.CollectionType
import com.panpan.tsukimi.data.danmaku.DanmakuItem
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface PlayerPhase {
    data object LoadingInfo : PlayerPhase
    data class Resolving(val trying: List<String>, val failed: List<String>, val startedAt: Long) : PlayerPhase
    data object Buffering : PlayerPhase
    data object Playing : PlayerPhase
    data class Error(val message: String) : PlayerPhase
}

class PlayerModel(private val graph: AppGraph, val subjectId: Int, startIndex: Int) : ScreenModel() {
    private val dataSourceFactory = OkHttpDataSource.Factory(graph.http)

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
    val speed = MutableStateFlow(graph.settings.current.player.speed)

    private var session: SourceSession? = null
    /** 片源搜索状态（换源面板用）；会话建立前为 null。 */
    val finder = MutableStateFlow<StateFlow<FinderState>?>(null)

    private var playJob: Job? = null
    private var danmakuJob: Job? = null
    private var readyOnce = false
    private var pendingSeekMs = 0L
    /** 手动换源后、新源起播前：原来的源和位置，新源失败时切回。 */
    private var revertTo: Pair<PlayableSource, Long>? = null
    private var markedWatched = false
    private var prefetched = false
    private var retriedSameSource = false
    private var excluded = mutableSetOf<String>()

    init {
        if (com.panpan.tsukimi.BuildConfig.DEBUG) {
            scope.launch { phase.collect { Log.d(TAG, "阶段: ${it.javaClass.simpleName} ${(it as? PlayerPhase.Error)?.message.orEmpty()}") } }
            graph.debugProbe = {
                val s = session
                val ep = episodes.value.getOrNull(episodeIndex.value)
                if (s != null && ep != null) com.panpan.tsukimi.server.SourceProbe.run(graph.http, s, ep.number, episodeIndex.value)
            }
        }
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
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "播放出错: ${error.errorCodeName}", error)
                onPlaybackError(error)
            }
        })
        player.setPlaybackSpeed(speed.value)
        startTicker()
        scope.launch { loadInfo(startIndex) }
    }

    private suspend fun loadInfo(startIndex: Int) {
        try {
            val s = graph.bangumi.subject(subjectId)
            subject.value = s
            session = graph.finder.session(SubjectRef(s.id, s.searchNames)).also { finder.value = it.state }
            val eps = graph.bangumi.episodes(subjectId)
            episodes.value = eps
            if (eps.isEmpty()) {
                phase.value = PlayerPhase.Error("Bangumi 上还没有这部番的分集信息")
                return
            }
            val record = graph.local.lastRecord(subjectId)
            val idx = if (startIndex >= 0) startIndex else record?.episodeIndex ?: 0
            playEpisode(idx.coerceIn(0, eps.lastIndex))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            phase.value = PlayerPhase.Error("加载番剧信息失败：${e.message}")
        }
    }

    /** 播放某一集：自动选源（对冲解析），并从上次位置续播。 */
    fun playEpisode(index: Int, keepSource: Boolean = true) {
        val eps = episodes.value
        if (index !in eps.indices) return
        val ep = eps[index]
        playJob?.cancel()
        player.stop()
        episodeIndex.value = index
        readyOnce = false
        markedWatched = false
        prefetched = false
        retriedSameSource = false
        if (!keepSource) excluded.clear()
        val record = graph.local.lastRecord(subjectId)
        pendingSeekMs = when {
            record != null && record.episodeIndex == index && record.durationMs > 0 && record.positionMs < record.durationMs * 0.95 -> record.positionMs
            graph.settings.current.player.autoSkipIntro -> graph.settings.current.player.introSeconds * 1000L
            else -> 0L
        }
        loadDanmaku(ep, index)
        val s = session ?: return
        playJob = scope.launch {
            val started = System.currentTimeMillis()
            val trying = mutableListOf<String>()
            val failed = mutableListOf<String>()
            phase.value = PlayerPhase.Resolving(emptyList(), emptyList(), started)
            try {
                val ps = s.resolve(ep.number, index, totalEpisodes = eps.size, exclude = excluded) { e ->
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
                val ps = s.resolveWith(candidate, ep.number, episodeIndex.value, roadIndex)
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
        playable.value = ps
        dataSourceFactory.setDefaultRequestProperties(ps.stream.headers)
        val item = MediaItem.Builder()
            .setUri(ps.stream.url)
            .apply { if (ps.stream.isHls) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .build()
        player.setMediaItem(item, pendingSeekMs)
        player.prepare()
        player.playWhenReady = true
        phase.value = PlayerPhase.Buffering
    }

    private fun onPlaybackError(error: PlaybackException) {
        val ps = playable.value ?: return
        val pos = player.currentPosition
        // 手动换的源起播失败：切回原来能播的源
        val back = revertTo
        if (back != null && !readyOnce) {
            revertTo = null
            scope.launch {
                session?.markBroken(ps, error.errorCodeName)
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
        // 起播失败：标记坏源，自动换下一个
        excluded += ps.candidate.key
        pendingSeekMs = if (readyOnce) pos else pendingSeekMs
        scope.launch {
            session?.markBroken(ps, error.errorCodeName)
            graph.toast("${ps.candidate.key} 播放失败，正在换源…")
            val idx = episodeIndex.value
            val keep = pendingSeekMs
            playEpisode(idx, keepSource = true)
            if (keep > 0) pendingSeekMs = keep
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

    fun skipIntro() = seekTo(player.currentPosition + graph.settings.current.player.introSeconds * 1000L)

    fun setSpeed(v: Float) {
        speed.value = v
        player.setPlaybackSpeed(v)
        scope.launch { graph.settings.update { it.copy(player = it.player.copy(speed = v)) } }
    }

    private fun loadDanmaku(ep: BgmEpisode, index: Int) {
        danmakuJob?.cancel()
        danmaku.value = emptyList()
        if (!graph.danmaku.configured) {
            danmakuStatus.value = "弹幕未配置（设置 → 手机控制台填写弹弹play 凭证）"
            return
        }
        danmakuStatus.value = "弹幕加载中…"
        danmakuJob = scope.launch {
            try {
                val name = subject.value?.displayName.orEmpty()
                val list = graph.danmaku.load(subjectId, name, ep.number, index, graph.settings.current.danmaku.chConvert)
                danmaku.value = list
                danmakuStatus.value = if (list.isEmpty()) "没有找到弹幕" else "弹幕 ${list.size} 条"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                danmakuStatus.value = "弹幕加载失败：${e.message}"
            }
        }
    }

    fun reloadDanmaku() {
        episodes.value.getOrNull(episodeIndex.value)?.let { loadDanmaku(it, episodeIndex.value) }
    }

    private fun startTicker() {
        scope.launch {
            var lastSave = 0L
            while (isActive) {
                position.value = player.currentPosition
                buffered.value = player.bufferedPosition
                duration.value = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
                val d = duration.value
                if (readyOnce && d > 0) {
                    val ratio = position.value.toFloat() / d
                    if (!prefetched && ratio > 0.7f) {
                        prefetched = true
                        val n = episodeIndex.value + 1
                        episodes.value.getOrNull(n)?.let { session?.prefetch(it.number, n) }
                    }
                    if (!markedWatched && ratio > 0.85f) {
                        markedWatched = true
                        syncWatched()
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
            cover = s.images?.poster,
            episodeIndex = episodeIndex.value,
            episodeNumber = ep.number,
            episodeTitle = ep.title,
            positionMs = player.currentPosition,
            durationMs = duration.value,
        )
        target.launch { graph.local.saveProgress(record) }
    }

    private fun syncWatched() {
        val st = graph.settings.current
        if (!st.bangumiLoggedIn || !st.syncProgressToBangumi) return
        val ep = episodes.value.getOrNull(episodeIndex.value) ?: return
        scope.launch {
            val ok = runCatching { graph.bangumi.markEpisodeWatched(ep.id) }.isSuccess ||
                runCatching {
                    // 未收藏的条目需要先收藏为“在看”
                    graph.bangumi.setCollection(subjectId, CollectionType.Doing)
                    graph.bangumi.markEpisodeWatched(ep.id)
                }.isSuccess
            if (ok) graph.toast("已同步到 Bangumi：第 ${ep.number} 集看过")
        }
    }

    /** 出错页的“重试”：清空已排除的源，重新自动选源。 */
    fun retry() = playEpisode(episodeIndex.value, keepSource = false)

    override fun onCleared() {
        if (com.panpan.tsukimi.BuildConfig.DEBUG) graph.debugProbe = null
        saveProgress(graph.appScope)
        player.release()
    }

    companion object {
        private const val TAG = "PlayerModel"
    }
}
