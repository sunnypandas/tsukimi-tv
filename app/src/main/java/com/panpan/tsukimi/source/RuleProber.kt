package com.panpan.tsukimi.source

import android.util.Log
import com.panpan.tsukimi.core.Titles
import com.panpan.tsukimi.data.resolve.SniffPreemptedException
import com.panpan.tsukimi.data.resolve.VideoSniffer
import com.panpan.tsukimi.data.rule.RuleEngine
import com.panpan.tsukimi.data.rule.RuleException
import com.panpan.tsukimi.data.rule.RuleRepository
import com.panpan.tsukimi.data.store.LocalData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 片源体检：空闲时用一部各站基本都有的番，对每个启用的规则走一遍"搜索 → 选集 → 解析第 1 集"。
 * 结果写进规则健康度，坏掉的源在找源时直接排到后面，设置页也能看到每个源能不能用。
 */
class RuleProber(
    private val rules: RuleRepository,
    private val engine: RuleEngine,
    private val sniffer: VideoSniffer,
    private val local: LocalData,
) {
    data class Progress(val running: Boolean = false, val done: Int = 0, val total: Int = 0, val current: String = "")

    private val _progress = MutableStateFlow(Progress())
    val progress: StateFlow<Progress> = _progress.asStateFlow()
    private val mutex = Mutex()

    /**
     * 依次体检全部启用的规则，只在空闲时进行：正在播放（[busy]）或最近一分钟内用户解析过片源时等待；
     * 体检中用户开始解析，当前这条的嗅探会被前台抢占，等空闲后重做这一条。
     */
    suspend fun runAll(busy: StateFlow<Boolean>) {
        rules.awaitLoaded()
        local.awaitLoaded()
        if (!mutex.tryLock()) return
        val list = rules.activeRules()
        _progress.value = Progress(true, 0, list.size)
        try {
            list.forEachIndexed { i, rule ->
                _progress.value = Progress(true, i, list.size, rule.name)
                var t0: Long
                var outcome: Pair<Boolean?, String>? = null
                while (outcome == null) {
                    awaitIdle(busy)
                    t0 = System.currentTimeMillis()
                    outcome = try {
                        probeOne(rule)
                    } catch (e: SniffPreemptedException) {
                        Log.d(TAG, "[${rule.name}] 体检让给前台解析，稍后重做")
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RuleException.Captcha) {
                        null to "需要验证码"
                    } catch (e: RuleException.NoResult) {
                        null to "没有收录测试番剧"
                    } catch (e: Exception) {
                        false to (e.message ?: e.javaClass.simpleName).take(60)
                    }
                    if (outcome != null) {
                        val (ok, error) = outcome
                        val ms = System.currentTimeMillis() - t0
                        Log.i(TAG, "[${rule.name}] 体检 ${if (ok == true) "可用" else if (ok == false) "失败" else "跳过"} ${ms}ms $error")
                        local.recordProbe(rule.name, ok, ms, error)
                    }
                }
            }
        } finally {
            _progress.value = Progress(false, list.size, list.size)
            mutex.unlock()
        }
    }

    /** 等到没在播放、并且前台已经一分钟没有解析片源。 */
    private suspend fun awaitIdle(busy: StateFlow<Boolean>) {
        while (true) {
            if (busy.value) busy.first { !it }
            val idle = sniffer.foregroundIdleMs()
            if (idle >= IDLE_BEFORE_PROBE_MS) return
            delay((IDLE_BEFORE_PROBE_MS - idle).coerceIn(1_000, IDLE_BEFORE_PROBE_MS))
        }
    }

    /** 返回 (true, "") 表示能解析出视频；(null, 原因) 表示无法判断（没收录、需要验证）。 */
    private suspend fun probeOne(rule: com.panpan.tsukimi.data.rule.KazumiRule): Pair<Boolean?, String> {
        val items = withTimeoutOrNull(12_000) { engine.search(rule, PROBE_NAMES.first()) }
            ?: return false to "搜索超时"
        val best = items.map { it to Titles.matchScore(PROBE_NAMES, it.name) }.maxByOrNull { it.second }
        if (best == null || best.second < SourceSession.MIN_MATCH) return null to "没有收录测试番剧"
        val roads = withTimeoutOrNull(12_000) { engine.chapters(rule, best.first.src) }
            ?: return false to "选集超时"
        val (r, e) = SourceSession.pickEpisode(
            roads, 0, 1, 0, strictNumbers = rule.chapterLinkConfig?.sortByEpisodeNumber == true,
        ) ?: return false to "没有剧集"
        sniffer.resolve(roads[r].episodes[e].url, rule, timeoutMs = 15_000, background = true)
        return true to ""
    }

    companion object {
        private const val TAG = "RuleProber"
        /** 前台最近一次解析片源后，至少空闲这么久才开始体检。 */
        private const val IDLE_BEFORE_PROBE_MS = 60_000L
        /** 测试用番剧：各站收录最全的长期热门。 */
        private val PROBE_NAMES = listOf("葬送的芙莉莲", "葬送のフリーレン", "Sousou no Frieren")
    }
}
