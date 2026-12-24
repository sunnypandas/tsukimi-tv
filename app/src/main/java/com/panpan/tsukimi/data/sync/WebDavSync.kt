package com.panpan.tsukimi.data.sync

import android.os.Build
import android.util.Log
import com.panpan.tsukimi.BuildConfig
import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.core.HttpException
import com.panpan.tsukimi.core.await
import com.panpan.tsukimi.data.rule.RuleRepository
import com.panpan.tsukimi.data.store.AppSettings
import com.panpan.tsukimi.data.store.DanmakuBinding
import com.panpan.tsukimi.data.store.DanmakuProvider
import com.panpan.tsukimi.data.store.LocalData
import com.panpan.tsukimi.data.store.SeriesPrefs
import com.panpan.tsukimi.data.store.SettingsStore
import com.panpan.tsukimi.data.store.SourceMemory
import com.panpan.tsukimi.data.store.WatchRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/** 备份文件内容。令牌、弹幕服务地址与凭证、WebDAV 密码保留在本机。 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Backup(
    val app: String = "tsukimi-tv",
    val version: String = BuildConfig.VERSION_NAME,
    val device: String = "",
    val exportedAt: Long = System.currentTimeMillis(),
    val settings: AppSettings = AppSettings(),
    val history: List<WatchRecord> = emptyList(),
    val sourceMemory: Map<Int, SourceMemory> = emptyMap(),
    val seriesPrefs: Map<Int, SeriesPrefs> = emptyMap(),
    val danmakuBindings: Map<Int, DanmakuBinding> = emptyMap(),
    val disabledRules: List<String> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val danmuApiBindings: Map<String, Map<Int, DanmakuBinding>> = emptyMap(),
)

/** 最简 WebDAV 客户端：GET / PUT / MKCOL，Basic 认证。 */
class WebDavClient(private val http: OkHttpClient, base: String, private val user: String, private val password: String) {
    private val root = base.trim().trimEnd('/')

    private fun req(path: String): Request.Builder {
        val b = Request.Builder().url("$root/$path")
        if (user.isNotBlank()) b.header("Authorization", Credentials.basic(user, password, Charsets.UTF_8))
        return b
    }

    suspend fun get(path: String): String? {
        http.newCall(req(path).get().build()).await().use { r ->
            if (r.code == 404) return null
            if (!r.isSuccessful) throw HttpException(r.code, "WebDAV 读取失败（HTTP ${r.code}）")
            return r.body.string()
        }
    }

    suspend fun put(path: String, text: String) {
        val body: RequestBody = text.toRequestBody("application/json; charset=utf-8".toMediaType())
        http.newCall(req(path).put(body).build()).await().use { r ->
            if (!r.isSuccessful) throw HttpException(r.code, "WebDAV 写入失败（HTTP ${r.code}）")
        }
    }

    /** 建目录；已存在（405）也算成功。 */
    suspend fun mkdir(path: String) {
        http.newCall(req("$path/").method("MKCOL", null).build()).await().use { r ->
            if (!r.isSuccessful && r.code != 405 && r.code != 301) throw HttpException(r.code, "WebDAV 建目录失败（HTTP ${r.code}）")
        }
    }
}

/**
 * 观看记录与设置的 WebDAV 备份 / 多台电视同步。
 *
 * 远端只有一个文件 tsukimi/backup.json。同步时先拉取合并（观看记录按每部番的更新时间取新），再上传。
 */
class WebDavSync(
    private val http: OkHttpClient,
    private val settings: SettingsStore,
    private val local: LocalData,
    private val rules: RuleRepository,
) {
    private val mutex = Mutex()
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status.asStateFlow()

    val configured: Boolean get() = settings.current.webdavUrl.isNotBlank()

    private fun client(): WebDavClient {
        val s = settings.current
        require(s.webdavUrl.isNotBlank()) { "还没有设置 WebDAV 地址" }
        return WebDavClient(http, s.webdavUrl, s.webdavUser, s.webdavPassword)
    }

    private fun snapshot(): Backup {
        val s = settings.current
        return Backup(
            device = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            settings = s.copy(
                bangumiToken = "", bangumiUsername = "", bangumiNickname = "",
                dandanAppId = "", dandanAppSecret = "",
                webdavUrl = "", webdavUser = "", webdavPassword = "",
                danmakuProvider = DanmakuProvider.DANDANPLAY, danmuApiUrl = null, danmuApiToken = "",
            ),
            history = local.history.value,
            sourceMemory = local.sourceMemory.value,
            seriesPrefs = local.seriesPrefs.value,
            danmakuBindings = local.danmakuBindings.value,
            disabledRules = rules.rules.value.filter { !it.state.enabled }.map { it.rule.name },
            danmuApiBindings = local.danmuApiBindings.value.filterKeys(DANMU_API_ENDPOINT_HASH::matches),
        )
    }

    /** 拉取远端并合并观看记录等；[withSettings] 为 true 时连同界面/播放/弹幕设置一起恢复。 */
    private suspend fun pullAndMerge(c: WebDavClient, withSettings: Boolean): Backup? {
        settings.awaitLoaded()
        local.awaitLoaded()
        rules.awaitLoaded()
        val text = c.get(FILE) ?: return null
        val remote = AppJson.decodeFromString(Backup.serializer(), text)
        local.history.update { mine ->
            val merged = (mine + remote.history).groupBy { it.subjectId }.values.map { list -> list.maxBy { it.updatedAt } }
            merged.sortedByDescending { it.updatedAt }.take(200)
        }
        local.sourceMemory.update { mine ->
            mergeMapsByTime(mine, remote.sourceMemory, preferRemoteOnTie = withSettings) { it.updatedAt }
        }
        local.pruneSourceMemory(rules.rules.value)
        local.seriesPrefs.update { mine ->
            if (withSettings) mine + remote.seriesPrefs
            else mergeMapsByTime(mine, remote.seriesPrefs, preferRemoteOnTie = true) { it.updatedAt }
        }
        local.danmakuBindings.update { mine ->
            if (withSettings) mine + remote.danmakuBindings
            else mergeMapsByTime(mine, remote.danmakuBindings, preferRemoteOnTie = true) { it.updatedAt }
        }
        val remoteApiBindings = remote.danmuApiBindings.filterKeys(DANMU_API_ENDPOINT_HASH::matches)
        if (remoteApiBindings.isNotEmpty()) local.danmuApiBindings.update { mine ->
            (mine.keys + remoteApiBindings.keys).associateWith { endpoint ->
                val localBindings = mine[endpoint].orEmpty()
                val remoteBindings = remoteApiBindings[endpoint].orEmpty()
                if (withSettings) localBindings + remoteBindings
                else mergeMapsByTime(localBindings, remoteBindings, preferRemoteOnTie = true) { it.updatedAt }
            }
        }
        if (withSettings) {
            val r = remote.settings
            settings.update {
                it.copy(
                    uiScale = r.uiScale, danmaku = r.danmaku, player = r.player,
                    syncProgressToBangumi = r.syncProgressToBangumi, savedFilters = r.savedFilters,
                    ruleRepoUrl = r.ruleRepoUrl, preferredMirror = r.preferredMirror,
                )
            }
            val disabledSet = remote.disabledRules.toSet()
            for (installed in rules.rules.value) {
                val wantEnabled = installed.rule.name !in disabledSet
                if (installed.state.enabled != wantEnabled) {
                    rules.setEnabled(installed.rule.name, wantEnabled)
                }
            }
        }
        return remote
    }

    /** 同步：拉取合并后上传。启动时和退出播放后自动调用（开启自动同步时）。 */
    suspend fun sync(): Result<String> = run("同步") { c ->
        pullAndMerge(c, withSettings = false)
        c.mkdir(DIR)
        c.put(FILE, AppJson.encodeToString(Backup.serializer(), snapshot()))
        "已同步 ${local.history.value.size} 条观看记录"
    }

    /** 立即备份（同样会先合并远端记录，避免覆盖另一台电视的进度）。 */
    suspend fun backup(): Result<String> = sync()

    /** 从备份恢复：观看记录合并，设置以备份为准。 */
    suspend fun restore(): Result<String> = run("恢复") { c ->
        val remote = pullAndMerge(c, withSettings = true) ?: error("WebDAV 上还没有备份")
        "已从 ${remote.device.ifBlank { "备份" }} 恢复（${remote.history.size} 条记录）"
    }

    private suspend fun run(action: String, block: suspend (WebDavClient) -> String): Result<String> = mutex.withLock {
        withContext(Dispatchers.IO) {
            _status.value = "正在$action…"
            runCatching { block(client()) }
                .onSuccess {
                    _status.value = it
                    settings.update { s -> s.copy(lastWebdavSyncAt = System.currentTimeMillis()) }
                }
                .onFailure {
                    Log.w(TAG, "$action 失败", it)
                    _status.value = "${action}失败：${it.message}"
                }
        }
    }

    companion object {
        private const val TAG = "WebDavSync"
        private const val DIR = "tsukimi"
        private const val FILE = "tsukimi/backup.json"
        private val DANMU_API_ENDPOINT_HASH = Regex("[0-9a-f]{64}")

        internal fun <K, V> mergeMapsByTime(
            mine: Map<K, V>,
            remote: Map<K, V>,
            preferRemoteOnTie: Boolean = false,
            timestamp: (V) -> Long,
        ): Map<K, V> {
            val keys = mine.keys + remote.keys
            return keys.associateWith { k ->
                val m = mine[k]
                val r = remote[k]
                when {
                    m == null -> r!!
                    r == null -> m
                    timestamp(r) > timestamp(m) -> r
                    timestamp(m) > timestamp(r) -> m
                    else -> if (preferRemoteOnTie) r else m
                }
            }
        }
    }
}
