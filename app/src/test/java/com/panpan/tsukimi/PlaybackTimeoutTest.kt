package com.panpan.tsukimi

import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.ui.player.StartupBufferTimeout
import okhttp3.CookieJar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlaybackTimeoutTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun playbackKeepsSiteCookiesAndIoTimeoutsWithoutLimitingStreamLifetime() {
        val cookies = object : CookieJar {
            override fun loadForRequest(url: okhttp3.HttpUrl) = emptyList<okhttp3.Cookie>()
            override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) = Unit
        }
        val site = Http.createClient(temp.newFolder()).newBuilder().cookieJar(cookies).build()
        val media = Http.playbackClient(site)
        assertEquals(25_000, site.callTimeoutMillis)
        assertEquals(0, media.callTimeoutMillis)
        assertEquals(site.connectTimeoutMillis, media.connectTimeoutMillis)
        assertEquals(site.readTimeoutMillis, media.readTimeoutMillis)
        assertSame(cookies, media.cookieJar)
        assertNull(media.cache)
    }

    @Test
    fun stalledStartupExpiresEvenIfRetriesKeepResettingTheBuffer() {
        val timer = StartupBufferTimeout()
        assertFalse(timer.stalled(100, 0))
        assertFalse(timer.stalled(10_100, 250))
        assertFalse(timer.stalled(20_100, 0))
        assertFalse(timer.stalled(30_099, 250))
        assertTrue(timer.stalled(30_100, 250))
    }

    @Test
    fun advancingBufferAndNewSourceGetFreshTime() {
        val timer = StartupBufferTimeout()
        repeat(5) { assertFalse(timer.stalled(it * 15_000L, it * 100L)) }
        timer.reset()
        assertFalse(timer.stalled(100_000, 0))
        assertTrue(timer.stalled(120_000, 0))
    }
}
