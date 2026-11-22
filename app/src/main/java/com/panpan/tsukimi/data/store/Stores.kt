package com.panpan.tsukimi.data.store

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.panpan.tsukimi.core.AppJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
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
    private val key = stringPreferencesKey("app_settings")

    private fun decode(text: String?): AppSettings =
        text?.let { runCatching { AppJson.decodeFromString(AppSettings.serializer(), it) }.getOrNull() } ?: AppSettings()

    /** 启动时同步读一次，保证首帧就用上界面缩放等设置。 */
    private val initial: AppSettings = runBlocking { decode(store.data.first()[key]) }

    val settings: StateFlow<AppSettings> = store.data
        .map { decode(it[key]) }
        .stateIn(scope, SharingStarted.Eagerly, initial)

    val current: AppSettings get() = settings.value

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { prefs ->
            val next = transform(decode(prefs[key]))
            prefs[key] = AppJson.encodeToString(AppSettings.serializer(), next)
        }
    }
}

/** 以单个 JSON 文件保存的小型数据集；读写串行化，写入先写临时文件再替换。 */
class JsonFileStore<T>(
    private val file: File,
    private val serializer: KSerializer<T>,
    private val default: () -> T,
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(load())
    val state: StateFlow<T> = _state.asStateFlow()
    val value: T get() = _state.value

    private fun load(): T = runCatching {
        if (file.exists()) AppJson.decodeFromString(serializer, file.readText()) else default()
    }.getOrElse { default() }

    suspend fun update(transform: (T) -> T) {
        mutex.withLock {
            val next = transform(_state.value)
            _state.value = next
            withContext(Dispatchers.IO) {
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

    suspend fun saveProgress(record: WatchRecord) {
        history.update { list ->
            (listOf(record) + list.filterNot { it.subjectId == record.subjectId }).take(200)
        }
    }

    fun lastRecord(subjectId: Int): WatchRecord? = history.value.firstOrNull { it.subjectId == subjectId }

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
