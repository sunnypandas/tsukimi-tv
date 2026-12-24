package com.panpan.tsukimi.data.store

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.data.rule.InstalledRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsStore(context: Context, scope: CoroutineScope) {
    private val store = context.dataStore
    private val bootPrefs = context.getSharedPreferences("boot_ui", Context.MODE_PRIVATE)
    private val key = stringPreferencesKey("app_settings")
    private val mutex = Mutex()
    private val loaded = CompletableDeferred<Unit>()
    private val pendingSave = MutableSharedFlow<AppSettings>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private fun decode(text: String?): AppSettings =
        text?.let { runCatching { AppJson.decodeFromString(AppSettings.serializer(), it) }.getOrNull() } ?: AppSettings()

    private val _settings = MutableStateFlow(AppSettings(uiScale = bootPrefs.getFloat("ui_scale", 1.0f)))
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val current: AppSettings get() = _settings.value

    init {
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                val disk = runCatching { decode(store.data.first()[key]) }.getOrDefault(AppSettings())
                _settings.value = disk
                bootPrefs.edit().putFloat("ui_scale", disk.uiScale).apply()
                loaded.complete(Unit)
            }
        }
        // 高频调节（如按住 ◀ ▶ 调整弹幕字号/透明度/偏移）在内存中立即生效，落盘合并防抖
        scope.launch(Dispatchers.IO) {
            pendingSave.collect { snapshot ->
                delay(250)
                val latest = _settings.value
                withContext(NonCancellable) {
                    store.edit { prefs ->
                        prefs[key] = AppJson.encodeToString(AppSettings.serializer(), latest)
                    }
                }
            }
        }
    }

    suspend fun awaitLoaded() = loaded.await()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        loaded.await()
        mutex.withLock {
            val next = transform(_settings.value)
            if (next == _settings.value) return
            if (next.uiScale != _settings.value.uiScale) {
                bootPrefs.edit().putFloat("ui_scale", next.uiScale).apply()
            }
            _settings.value = next
            pendingSave.tryEmit(next)
        }
    }
}

/** 以单个 JSON 文件保存的小型数据集；异步预加载避免阻塞启动主线程，写入先写临时文件再原子替换。 */
class JsonFileStore<T>(
    private val file: File,
    private val serializer: KSerializer<T>,
    private val default: () -> T,
) {
    private val mutex = Mutex()
    private val loaded = CompletableDeferred<Unit>()
    private val _state = MutableStateFlow(default())
    val state: StateFlow<T> = _state.asStateFlow()
    val value: T get() = _state.value

    init {
        ioScope.launch {
            mutex.withLock {
                _state.value = loadFromDisk()
                loaded.complete(Unit)
            }
        }
    }

    private fun loadFromDisk(): T = runCatching {
        if (file.exists()) AppJson.decodeFromString(serializer, file.readText()) else default()
    }.getOrElse { default() }

    suspend fun awaitLoaded() = loaded.await()

    suspend fun update(transform: (T) -> T) {
        loaded.await()
        mutex.withLock {
            val next = transform(_state.value)
            _state.value = next
            withContext(Dispatchers.IO + NonCancellable) {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(AppJson.encodeToString(serializer, next))
                if (!tmp.renameTo(file)) {
                    file.writeText(tmp.readText())
                    tmp.delete()
                }
            }
        }
    }

    companion object {
        private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/** 本地数据集合：观看记录、源记忆、规则健康度。 */
class LocalData(dir: File) {
    val history = JsonFileStore(
        File(dir, "history.json"),
        ListSerializer(WatchRecord.serializer()),
    ) { emptyList() }

    val sourceMemory = JsonFileStore(
        File(dir, "source_memory.json"),
        MapSerializer(Int.serializer(), SourceMemory.serializer()),
    ) { emptyMap() }

    val ruleHealth = JsonFileStore(
        File(dir, "rule_health.json"),
        MapSerializer(String.serializer(), RuleHealth.serializer()),
    ) { emptyMap() }

    val seriesPrefs = JsonFileStore(
        File(dir, "series_prefs.json"),
        MapSerializer(Int.serializer(), SeriesPrefs.serializer()),
    ) { emptyMap() }

    val danmakuBindings = JsonFileStore(
        File(dir, "danmaku_bindings.json"),
        MapSerializer(Int.serializer(), DanmakuBinding.serializer()),
    ) { emptyMap() }

    val danmuApiBindings = JsonFileStore(
        File(dir, "danmu_api_bindings.json"),
        MapSerializer(String.serializer(), MapSerializer(Int.serializer(), DanmakuBinding.serializer())),
    ) { emptyMap() }

    suspend fun awaitLoaded() {
        history.awaitLoaded()
        sourceMemory.awaitLoaded()
        ruleHealth.awaitLoaded()
        seriesPrefs.awaitLoaded()
        danmakuBindings.awaitLoaded()
        danmuApiBindings.awaitLoaded()
    }

    suspend fun updateSeries(subjectId: Int, transform: (SeriesPrefs) -> SeriesPrefs) {
        seriesPrefs.update { m ->
            val raw = transform(m[subjectId] ?: SeriesPrefs())
            if (raw.introEndMs <= 0L && raw.outroMs <= 0L) {
                m - subjectId
            } else {
                m + (subjectId to raw.copy(updatedAt = System.currentTimeMillis()))
            }
        }
    }

    suspend fun pruneSourceMemory(installed: List<InstalledRule>) {
        val available = installed.filterNot { it.state.retired }.associateBy { it.rule.name }
        sourceMemory.update { memories ->
            memories.filterValues { m -> available[m.ruleName]?.rule?.let(m::matches) == true }
        }
    }

    suspend fun saveProgress(record: WatchRecord) {
        history.update { list ->
            (listOf(record) + list.filterNot { it.subjectId == record.subjectId }).take(200)
        }
    }

    fun lastRecord(subjectId: Int): WatchRecord? = history.value.firstOrNull { it.subjectId == subjectId }

    suspend fun recordProbe(rule: String, ok: Boolean?, elapsedMs: Long, error: String) {
        ruleHealth.update { map ->
            val h = map[rule] ?: RuleHealth()
            map + (rule to h.copy(probeAt = System.currentTimeMillis(), probeOk = ok, probeMs = elapsedMs, probeError = error))
        }
    }

    suspend fun recordHealth(rule: String, search: Boolean, ok: Boolean, elapsedMs: Long = 0, error: String = "") {
        ruleHealth.update { map ->
            val h = map[rule] ?: RuleHealth()
            val next = when {
                search && ok -> h.copy(searchOk = h.searchOk + 1, lastOkAt = System.currentTimeMillis())
                search -> h.copy(searchFail = h.searchFail + 1, lastError = error)
                ok -> h.copy(
                    resolveOk = h.resolveOk + 1,
                    avgResolveMs = if (h.avgResolveMs == 0L) elapsedMs else (h.avgResolveMs * 7 + elapsedMs) / 8,
                    lastOkAt = System.currentTimeMillis(),
                )
                else -> h.copy(resolveFail = h.resolveFail + 1, lastError = error)
            }
            // 只保留近期样本的权重：总数过大时整体减半
            val total = next.searchOk + next.searchFail + next.resolveOk + next.resolveFail
            map + (rule to if (total > 200) next.copy(
                searchOk = next.searchOk / 2, searchFail = next.searchFail / 2,
                resolveOk = next.resolveOk / 2, resolveFail = next.resolveFail / 2,
            ) else next)
        }
    }
}
