package com.panpan.tsukimi

import android.app.Application
import com.panpan.tsukimi.data.rule.RuleRepository
import com.panpan.tsukimi.data.store.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class RuleRepositoryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun bundledRuleLoadsWithoutSyncAndSurvivesOfficialSync() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val settingsScope = CoroutineScope(Dispatchers.IO)
        try {
            val settings = SettingsStore(app, settingsScope)
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val req = chain.request()
                val body = when (req.url.pathSegments.last()) {
                    "index.json" -> """[{"name":"nnyy","version":"remote"},{"name":"official_fixture","version":"1"}]"""
                    "official_fixture.json" -> """{"name":"official_fixture","version":"1"}"""
                    else -> null
                }
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                    .code(if (body == null) 404 else 200)
                    .message(if (body == null) "Not Found" else "OK")
                    .body(body.orEmpty().toResponseBody())
                    .build()
            }.build()
            val filesDir = temp.newFolder()
            val repo = RuleRepository(client, settings, filesDir, app.assets)
            withTimeout(10_000) {
                repo.awaitLoaded()
                val bundled = repo.activeRules().single { it.name == "nnyy" }
                assertFalse(repo.rules.value.single { it.rule.name == "nnyy" }.state.custom)
                assertFalse(repo.hasNonBundledRules)

                repo.setEnabled("nnyy", false)
                filesDir.resolve("rules/nnyy.json").writeText("""{"name":"nnyy","version":"cached"}""")
                val reloaded = RuleRepository(client, settings, filesDir, app.assets)
                reloaded.awaitLoaded()
                assertFalse(reloaded.hasNonBundledRules)
                val synced = reloaded.sync()
                assertEquals(1, synced.installed)
                assertEquals(0, synced.updated)
                assertEquals(0, synced.failed)
                assertEquals(bundled, reloaded.find("nnyy"))
                assertTrue(reloaded.hasNonBundledRules)
                assertTrue(reloaded.activeRules().any { it.name == "official_fixture" })
                assertFalse(reloaded.activeRules().any { it.name == "nnyy" })

                reloaded.importRule("""{"name":"nnyy","version":"manual"}""")
                reloaded.sync()
                assertEquals("manual", reloaded.find("nnyy")?.version)
                assertTrue(reloaded.rules.value.single { it.rule.name == "nnyy" }.state.custom)
            }
        } finally {
            settingsScope.cancel()
        }
    }
}
