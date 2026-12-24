package com.panpan.tsukimi

import android.app.Application
import com.panpan.tsukimi.data.resolve.CaptchaSolver
import com.panpan.tsukimi.data.resolve.VideoSniffer
import com.panpan.tsukimi.data.rule.RuleEngine
import com.panpan.tsukimi.data.rule.RuleRepository
import com.panpan.tsukimi.data.store.LocalData
import com.panpan.tsukimi.data.store.SettingsStore
import com.panpan.tsukimi.data.store.SourceMemory
import com.panpan.tsukimi.data.store.WatchRecord
import com.panpan.tsukimi.source.SourceSession
import com.panpan.tsukimi.source.SubjectRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class RuleMigrationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun catalogUpgradeKeepsHistoryAndUserPreferences() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.IO)
        val files = temp.newFolder()
        val settings = SettingsStore(app, scope)
        val local = LocalData(files)
        var index = """[{"name":"current","version":"1","lastUpdate":2}]"""
        var domain = "new.test"
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val name = request.url.pathSegments.last().removeSuffix(".json")
            val body = if (name == "index") index else """{"name":"$name","version":"1","baseURL":"https://$domain/"}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        try {
            val repo = RuleRepository(http, settings, files, app.assets)
            repo.importRule("""{"name":"manual"}""")
            for (name in listOf("retired", "disabled", "current")) {
                repo.importRule("""{"name":"$name","version":"1","baseURL":"https://old.test/"}""", custom = false)
            }
            repo.setEnabled("disabled", false)
            val history = WatchRecord(42, "历史", episodeIndex = 5, episodeNumber = 6, positionMs = 610000, durationMs = 1440000)
            local.saveProgress(history)
            val valid = SourceMemory("current", "test", "/detail", ruleVersion = "1", ruleBaseUrl = "https://new.test/")
            local.sourceMemory.update {
                mapOf(1 to valid, 2 to valid.copy(ruleName = "retired"), 3 to valid.copy(ruleVersion = "0"),
                    4 to valid.copy(ruleBaseUrl = "https://old.test/"), 5 to SourceMemory("current","old","/old"))
            }
            assertTrue(repo.needsCatalogRefresh)
            assertEquals(2, repo.sync().retired)
            local.pruneSourceMemory(repo.rules.value)
            val reopened = RuleRepository(http, settings, files, app.assets)
            reopened.awaitLoaded()
            assertFalse(reopened.needsCatalogRefresh)
            assertEquals(setOf("nnyy", "manual", "current"), reopened.activeRules().map { it.name }.toSet())
            val stored = LocalData(files)
            stored.awaitLoaded()
            assertEquals(history, stored.lastRecord(42))
            assertEquals(mapOf(1 to valid), stored.sourceMemory.value)
            index = "[]"
            assertTrue(runCatching { reopened.sync() }.isFailure)
            assertTrue(reopened.activeRules().any { it.name == "current" })
            index = """[{"name":"current","version":"1","lastUpdate":3},{"name":"retired","version":"1"},{"name":"disabled","version":"1"}]"""
            domain = "newer.test"
            reopened.sync()
            assertEquals("https://newer.test/", reopened.find("current")?.baseUrl)
            assertTrue(reopened.activeRules().any { it.name == "retired" })
            assertFalse(reopened.activeRules().any { it.name == "disabled" })
            settings.update { it.copy(ruleRepoUrl = "https://custom.test/") }
            index = """[{"name":"other","version":"1"}]"""
            reopened.sync()
            assertTrue(reopened.activeRules().any { it.name == "current" })
            settings.update { it.copy(ruleRepoUrl = "") }
            index = """[{"name":"current","version":"1","lastUpdate":3}]"""
            reopened.sync()
            assertTrue(reopened.activeRules().any { it.name == "other" })
            local.recordProbe("current", false, 15000, "timeout")
            local.sourceMemory.update { mapOf(1 to valid.copy(ruleBaseUrl = "https://newer.test/")) }
            val session = SourceSession(SubjectRef(1, listOf("test")), reopened, RuleEngine(http),
                VideoSniffer(app, http), local, CaptchaSolver(app, http))
            try {
                session.start()
                val state = withTimeout(8000) { session.state.first { it.done } }
                assertFalse(state.ranked.any { it.remembered })
                assertFalse(local.sourceMemory.value.containsKey(1))
            } finally {
                session.close()
            }
        } finally {
            scope.cancel()
        }
    }
}
