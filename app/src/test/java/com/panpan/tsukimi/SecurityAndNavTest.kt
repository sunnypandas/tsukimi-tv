package com.panpan.tsukimi

import com.panpan.tsukimi.core.Updater
import com.panpan.tsukimi.data.resolve.MediaUrls
import com.panpan.tsukimi.server.RemoteConsole
import com.panpan.tsukimi.ui.nav.Navigator
import com.panpan.tsukimi.ui.nav.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityAndNavTest {
    @Test
    fun updaterSanitizesPathTraversalAndResolvesRelativeUrls() {
        val safe = Updater.sanitizeVersionFileName("../../files/evil", 5)
        assertFalse("不应包含路径分隔符: $safe", safe.contains('/') || safe.contains(".."))
        assertTrue(safe.endsWith(".apk"))

        assertEquals(
            "https://example.com/releases/tsukimi-0.3.1.apk",
            Updater.resolveApkUrl("https://example.com/releases/update.json?token=abc", "tsukimi-0.3.1.apk"),
        )
        assertEquals(
            "https://cdn.example.com/app.apk",
            Updater.resolveApkUrl("https://example.com/releases/update.json", "https://cdn.example.com/app.apk"),
        )
    }

    @Test
    fun remoteConsoleTokenIsHighEntropyUrlSafe() {
        val t1 = RemoteConsole.generateToken()
        val t2 = RemoteConsole.generateToken()
        assertTrue("口令长度应足够防穷举: $t1", t1.length >= 20)
        assertNotEquals(t1, t2)
        assertTrue(t1.all { it.isLetterOrDigit() || it == '-' || it == '_' })
    }

    @Test
    fun navigatorNotifiesRemovedEntriesOnPopAndReplace() {
        val removed = mutableListOf<Long>()
        val nav = Navigator().apply { onEntryRemoved = { removed += it } }
        nav.push(Route.Detail(100))
        val detailId = nav.top.id
        nav.push(Route.Player(100, 0))
        val player1Id = nav.top.id
        nav.replace(Route.Player(100, 1))
        val player2Id = nav.top.id
        assertEquals(listOf(player1Id), removed)

        nav.popToRoot()
        assertEquals(listOf(player1Id, player2Id, detailId), removed)
        assertEquals(Route.Home, nav.top.route)
    }

    @Test
    fun nonPlayerWidgetsAreRecognized() {
        assertTrue(MediaUrls.isNonPlayerWidget("https://example.disqus.com/embed/comments/?base=default"))
        assertFalse(MediaUrls.isNonPlayerWidget("https://player.example.com/embed/?url=1.m3u8"))
    }
}
