package com.panpan.tsukimi.data.rule

import android.content.res.AssetManager
import android.util.Log
import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.core.fetchText
import com.panpan.tsukimi.data.store.JsonFileStore
import com.panpan.tsukimi.data.store.RuleState
import com.panpan.tsukimi.data.store.SettingsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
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

data class SyncResult(val installed: Int, val updated: Int, val failed: Int, val mirror: String, val retired: Int = 0)

/**
 * 规则的安装、订阅更新与启用状态。订阅及手工规则保存在 files/rules/ 下。
 */
class RuleRepository(
    private val http: OkHttpClient,
    private val settings: SettingsStore,
    filesDir: File,
    assets: AssetManager,
) {
    private val dir = File(filesDir, "rules").apply { mkdirs() }
    private val stateStore = JsonFileStore(
        File(filesDir, "rules_state.json"),
        MapSerializer(String.serializer(), RuleState.serializer()),
    ) { emptyMap() }
    private val bundledRules by lazy { loadBundledRules(assets) }

    private val _rules = MutableStateFlow<List<InstalledRule>>(emptyList())
    val rules: StateFlow<List<InstalledRule>> = _rules.asStateFlow()

    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()
    private val syncMutex = Mutex()
    private val loaded = CompletableDeferred<Unit>()

    init {
        ioScope.launch {
            stateStore.awaitLoaded()
            _rules.value = loadAll()
            loaded.complete(Unit)
        }
    }

    suspend fun awaitLoaded() = loaded.await()

    val hasNonBundledRules: Boolean
        get() = _rules.value.any { it.state.custom || it.rule.name !in bundledRules }

    /** 升级后第一次启动即核对旧订阅，避免沿用上一个版本的 24 小时同步时间。 */
    val needsCatalogRefresh: Boolean
        get() = _rules.value.any {
            !it.state.custom && !it.state.retired && it.rule.name !in bundledRules && it.state.catalogUpdatedAt == null
        }

    /** 参与自动选源的规则。有验证码的站点也参与：遇到验证页时交给 CaptchaSolver。 */
    fun activeRules(): List<KazumiRule> = _rules.value.filter { it.state.active }.map { it.rule }

    fun find(name: String): KazumiRule? = _rules.value.firstOrNull { it.rule.name == name }?.rule

    private fun fileOf(name: String) = File(dir, name.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".json")

    private fun loadBundledRules(assets: AssetManager): Map<String, KazumiRule> {
        val files = runCatching { assets.list("rules").orEmpty() }.getOrElse {
            Log.w(TAG, "无法读取内置规则目录", it)
            return emptyMap()
        }
        return files.filter { it.endsWith(".json") }.mapNotNull { filename ->
            runCatching {
                val json = assets.open("rules/$filename").bufferedReader().use { it.readText() }
                val rule = AppJson.decodeFromString(KazumiRule.serializer(), json)
                require(rule.name == filename.removeSuffix(".json")) { "内置规则名与文件名不一致" }
                rule
            }.getOrElse {
                Log.w(TAG, "无法加载内置规则 $filename", it)
                null
            }
        }.associateBy { it.name }
    }

    private fun loadAll(): List<InstalledRule> {
        val states = stateStore.value
        val saved = dir.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f ->
            runCatching { AppJson.decodeFromString(KazumiRule.serializer(), f.readText()) }.getOrNull()
        }.associateBy { it.name }
        val bundled = bundledRules.filterKeys { name -> name !in saved || states[name]?.custom != true }
        return (saved + bundled).values.map { rule ->
            val state = states[rule.name] ?: RuleState(version = rule.version)
            InstalledRule(rule, if (rule.name in bundled) state.copy(version = rule.version, custom = false, retired = false) else state)
        }.sortedBy { it.rule.name.lowercase() }
    }

    private suspend fun reload() {
        _rules.value = withContext(Dispatchers.IO) { loadAll() }
    }

    /**
     * 0.3.0 起验证码站点可以在电视上完成验证：旧版本默认停用的这类规则启用一次。
     * 用标记文件保证只做一次，之后尊重用户的选择。
     */
    suspend fun enableCaptchaRulesOnce(marker: File) {
        loaded.await()
        if (marker.exists()) return
        val names = _rules.value.filter { it.rule.needsCaptcha && !it.state.retired && !it.state.enabled }.map { it.rule.name }
        if (names.isNotEmpty()) {
            stateStore.update { m -> m + names.associateWith { (m[it] ?: RuleState()).copy(enabled = true) } }
            reload()
        }
        withContext(Dispatchers.IO) { marker.writeText("1") }
    }

    suspend fun setEnabled(name: String, enabled: Boolean) {
        loaded.await()
        stateStore.update { it + (name to (it[name] ?: RuleState()).copy(enabled = enabled)) }
        reload()
    }

    /** 导入单条规则 JSON（来自手机控制台）。 */
    suspend fun importRule(json: String, custom: Boolean = true): KazumiRule {
        loaded.await()
        val rule = AppJson.decodeFromString(KazumiRule.serializer(), json)
        require(rule.name.isNotBlank()) { "规则缺少 name" }
        withContext(Dispatchers.IO) { fileOf(rule.name).writeText(json) }
        stateStore.update {
            it + (rule.name to RuleState(enabled = true, version = rule.version, custom = custom))
        }
        reload()
        return rule
    }

    suspend fun remove(name: String) {
        loaded.await()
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
        http.fetchText(Request.Builder().url(url).header("User-Agent", Http.BROWSER_UA)
            .header("Cache-Control", "no-cache").build())
    }

    /**
     * 同步仓库：安装新规则、更新版本变化的规则。
     * @param installNew 是否安装本地还没有的规则（首次启动为 true）。
     */
    suspend fun sync(installNew: Boolean = true): SyncResult {
        loaded.await()
        if (!syncMutex.tryLock()) return SyncResult(0, 0, 0, "")
        _syncing.value = true
        try {
            var lastError: Throwable? = null
            val customRepo = settings.current.ruleRepoUrl.isNotBlank()
            for ((label, base) in repoBases()) {
                val index = try {
                    val entries = AppJson.decodeFromString(ListSerializer(RuleIndexEntry.serializer()), get(base + "index.json", 8_000))
                    require(entries.all { it.name.isNotBlank() } && entries.distinctBy { it.name }.size == entries.size) {
                        "规则索引包含空名或重名"
                    }
                    entries.filterNot { it.deprecated }.also { require(it.isNotEmpty()) { "规则索引为空" } }
                } catch (e: Throwable) {
                    lastError = e
                    Log.w(TAG, "仓库 $label 不可用: ${e.message}")
                    continue
                }
                val mirrorIdx = mirrors.indexOfFirst { it.second == base }
                if (mirrorIdx >= 0) settings.update { it.copy(preferredMirror = mirrorIdx) }

                val installed = _rules.value.associateBy { it.rule.name }
                val todo = index.filterNot { it.name in bundledRules }.filter { e ->
                    val local = installed[e.name]
                    when {
                        local == null -> installNew
                        local.state.custom -> false
                        else -> local.rule.version != e.version || local.state.retired ||
                            local.state.fromCustomRepo != customRepo || local.state.catalogUpdatedAt != e.lastUpdate
                    }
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
                                    require(rule.name == e.name && (e.version.isBlank() || rule.version == e.version)) {
                                        "规则与仓库索引不一致"
                                    }
                                    withContext(Dispatchers.IO) { fileOf(rule.name).writeText(json) }
                                    stateStore.update { states ->
                                        states + (rule.name to RuleState(
                                            enabled = states[rule.name]?.enabled ?: true,
                                            version = rule.version,
                                            fromCustomRepo = customRepo,
                                            catalogUpdatedAt = e.lastUpdate,
                                        ))
                                    }
                                    existed
                                }
                            }
                        }
                    }.awaitAll()
                }
                // 成功拿到官方目录才处理下架。保留文件和手动开关，下载失败的在架项仍用本地版本。
                val listed = index.mapTo(hashSetOf()) { it.name }
                val retired = installed.values.filter { (rule, state) ->
                    !customRepo && !state.custom && !state.fromCustomRepo && !state.retired &&
                        rule.name !in bundledRules && rule.name !in listed
                }
                if (retired.isNotEmpty()) stateStore.update { states ->
                    val next = states.toMutableMap()
                    for ((rule, previous) in retired) {
                        val current = states[rule.name] ?: previous
                        if (!current.custom) next[rule.name] = current.copy(retired = true)
                    }
                    next
                }
                reload()
                settings.update { it.copy(lastRuleSyncAt = System.currentTimeMillis()) }
                return SyncResult(
                    installed = results.count { it.getOrNull() == false },
                    updated = results.count { it.getOrNull() == true },
                    failed = results.count { it.isFailure },
                    mirror = label,
                    retired = retired.size,
                )
            }
            throw lastError ?: IllegalStateException("没有可用的规则仓库")
        } finally {
            _syncing.value = false
            syncMutex.unlock()
        }
    }

    companion object {
        private const val TAG = "RuleRepository"
        private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
