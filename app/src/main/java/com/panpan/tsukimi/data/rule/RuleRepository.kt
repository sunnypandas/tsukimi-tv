package com.panpan.tsukimi.data.rule

import android.util.Log
import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.core.fetchText
import com.panpan.tsukimi.data.store.JsonFileStore
import com.panpan.tsukimi.data.store.RuleState
import com.panpan.tsukimi.data.store.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

data class InstalledRule(val rule: KazumiRule, val state: RuleState)

data class SyncResult(val installed: Int, val updated: Int, val failed: Int, val mirror: String)

/**
 * 规则的安装、订阅更新与启用状态。规则以原始 JSON 保存在 files/rules/ 下。
 */
class RuleRepository(
    private val http: OkHttpClient,
    private val settings: SettingsStore,
    filesDir: File,
) {
    private val dir = File(filesDir, "rules").apply { mkdirs() }
    private val stateStore = JsonFileStore(
        File(filesDir, "rules_state.json"),
        MapSerializer(String.serializer(), RuleState.serializer()),
    ) { emptyMap() }

    private val _rules = MutableStateFlow(loadAll())
    val rules: StateFlow<List<InstalledRule>> = _rules.asStateFlow()

    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    /** 参与自动选源的规则（启用且不需要验证码）。 */
    fun activeRules(): List<KazumiRule> = _rules.value.filter { it.state.enabled && !it.rule.needsCaptcha }.map { it.rule }

    fun find(name: String): KazumiRule? = _rules.value.firstOrNull { it.rule.name == name }?.rule

    private fun fileOf(name: String) = File(dir, name.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".json")

    private fun loadAll(): List<InstalledRule> {
        val states = runCatching { stateStore.value }.getOrDefault(emptyMap())
        return dir.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f ->
            runCatching { AppJson.decodeFromString(KazumiRule.serializer(), f.readText()) }.getOrNull()
        }.map { r -> InstalledRule(r, states[r.name] ?: RuleState(enabled = !r.needsCaptcha, version = r.version)) }
            .sortedBy { it.rule.name.lowercase() }
    }

    private suspend fun reload() {
        _rules.value = withContext(Dispatchers.IO) { loadAll() }
    }

    suspend fun setEnabled(name: String, enabled: Boolean) {
        stateStore.update { it + (name to (it[name] ?: RuleState()).copy(enabled = enabled)) }
        reload()
    }

    /** 导入单条规则 JSON（来自手机控制台）。 */
    suspend fun importRule(json: String, custom: Boolean = true): KazumiRule {
        val rule = AppJson.decodeFromString(KazumiRule.serializer(), json)
        require(rule.name.isNotBlank()) { "规则缺少 name" }
        withContext(Dispatchers.IO) { fileOf(rule.name).writeText(json) }
        stateStore.update {
            it + (rule.name to RuleState(enabled = !rule.needsCaptcha, version = rule.version, custom = custom))
        }
        reload()
        return rule
    }

    suspend fun remove(name: String) {
        withContext(Dispatchers.IO) { fileOf(name).delete() }
        stateStore.update { it - name }
        reload()
    }

    // ------------------------------------------------------------ 订阅

    private val officialRaw = "https://raw.githubusercontent.com/Predidit/KazumiRules/main/"

    /** 官方仓库及国内镜像，按顺序尝试，记住可用的那个。 */
    val mirrors: List<Pair<String, String>> = listOf(
        "GitHub 直连" to officialRaw,
        "ghfast 镜像" to "https://ghfast.top/$officialRaw",
        "gh-proxy 镜像" to "https://gh-proxy.org/$officialRaw",
        "GitCode 镜像" to "https://raw.gitcode.com/gh_mirrors/ka/KazumiRules/raw/main/",
    )

    private fun repoBases(): List<Pair<String, String>> {
        val custom = settings.current.ruleRepoUrl.trim()
        if (custom.isNotEmpty()) {
            val base = custom.removeSuffix("index.json").let { if (it.endsWith("/")) it else "$it/" }
            return listOf("自定义仓库" to base)
        }
        val preferred = settings.current.preferredMirror.coerceIn(0, mirrors.lastIndex)
        return listOf(mirrors[preferred]) + mirrors.filterIndexed { i, _ -> i != preferred }
    }

    private suspend fun get(url: String, timeoutMs: Long): String = withTimeout(timeoutMs) {
        http.fetchText(Request.Builder().url(url).header("User-Agent", Http.BROWSER_UA).build())
    }

    /**
     * 同步仓库：安装新规则、更新版本变化的规则。
     * @param installNew 是否安装本地还没有的规则（首次启动为 true）。
     */
    suspend fun sync(installNew: Boolean = true): SyncResult {
        if (_syncing.value) return SyncResult(0, 0, 0, "")
        _syncing.value = true
        try {
            var lastError: Throwable? = null
            for ((label, base) in repoBases()) {
                val index = try {
                    AppJson.decodeFromString(ListSerializer(RuleIndexEntry.serializer()), get(base + "index.json", 8_000))
                } catch (e: Throwable) {
                    lastError = e
                    Log.w(TAG, "仓库 $label 不可用: ${e.message}")
                    continue
                }
                val mirrorIdx = mirrors.indexOfFirst { it.second == base }
                if (mirrorIdx >= 0) settings.update { it.copy(preferredMirror = mirrorIdx) }

                val installed = _rules.value.associateBy { it.rule.name }
                val todo = index.filter { e ->
                    val local = installed[e.name]
                    (local == null && installNew) || (local != null && !local.state.custom && local.rule.version != e.version)
                }
                val sem = Semaphore(4)
                val results = coroutineScope {
                    todo.map { e ->
                        async {
                            sem.withPermit {
                                runCatching {
                                    val json = get(base + e.name + ".json", 10_000)
                                    val existed = installed.containsKey(e.name)
                                    val rule = AppJson.decodeFromString(KazumiRule.serializer(), json)
                                    withContext(Dispatchers.IO) { fileOf(rule.name).writeText(json) }
                                    val prev = installed[e.name]?.state
                                    stateStore.update {
                                        it + (rule.name to RuleState(
                                            enabled = prev?.enabled ?: !rule.needsCaptcha,
                                            version = rule.version,
                                        ))
                                    }
                                    existed
                                }
                            }
                        }
                    }.awaitAll()
                }
                reload()
                settings.update { it.copy(lastRuleSyncAt = System.currentTimeMillis()) }
                return SyncResult(
                    installed = results.count { it.getOrNull() == false },
                    updated = results.count { it.getOrNull() == true },
                    failed = results.count { it.isFailure },
                    mirror = label,
                )
            }
            throw lastError ?: IllegalStateException("没有可用的规则仓库")
        } finally {
            _syncing.value = false
        }
    }

    companion object {
        private const val TAG = "RuleRepository"
    }
}
