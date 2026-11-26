package com.panpan.tsukimi.server

import android.app.Activity
import android.content.Context
import com.panpan.tsukimi.source.SourceSession
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Response
import okhttp3.OkHttpClient

/** 调试能力门面（debug 源集实现）。 */
object DebugHooks {
    fun attach(activity: Activity) {
        DebugBridge.attach(activity)
        DebugDpad.install(activity)
    }

    fun detach(activity: Activity) {
        DebugBridge.detach(activity)
        DebugDpad.detach(activity)
    }

    suspend fun runSourceProbe(http: OkHttpClient, session: SourceSession, episodeNumber: Int, episodeIndex: Int) {
        SourceProbe.run(http, session, episodeNumber, episodeIndex)
    }

    fun serve(context: Context, session: NanoHTTPD.IHTTPSession): Response? {
        if (!session.uri.startsWith("/debug")) return null
        fun p(key: String) = session.parameters[key]?.firstOrNull()
        return when (session.uri) {
            "/debug" -> {
                val html = context.assets.open("debug.html").bufferedReader().use { it.readText() }
                NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html)
            }
            "/debug/screen.jpg" -> image(DebugBridge.screenshot(p("max")?.toIntOrNull() ?: 1280))
            "/debug/do" -> {
                p("tap")?.split(",")?.mapNotNull { it.trim().toFloatOrNull() }?.takeIf { it.size == 2 }
                    ?.let { DebugBridge.tap(it[0], it[1]) }
                p("text")?.let { DebugBridge.text(it) }
                p("long")?.split(":")?.let { DebugBridge.longPress(it[0], it.getOrNull(1)?.toLongOrNull() ?: 1000) }
                p("keys")?.let { DebugBridge.keys(it.split(","), p("gap")?.toLongOrNull() ?: 180) }
                Thread.sleep((p("wait")?.toLongOrNull() ?: 600).coerceIn(0, 30_000))
                if (p("img") == "0") NanoHTTPD.newFixedLengthResponse(Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "ok")
                else image(DebugBridge.screenshot(p("max")?.toIntOrNull() ?: 1280))
            }
            "/debug/logcat" -> NanoHTTPD.newFixedLengthResponse(
                Response.Status.OK, "text/plain; charset=utf-8",
                DebugBridge.logcat(p("n")?.toIntOrNull() ?: 300, p("grep")),
            )
            else -> NanoHTTPD.newFixedLengthResponse(Response.Status.NOT_FOUND, NanoHTTPD.MIME_PLAINTEXT, "not found")
        }.apply { addHeader("Cache-Control", "no-store") }
    }

    private fun image(bytes: ByteArray?): Response =
        if (bytes == null) NanoHTTPD.newFixedLengthResponse(Response.Status.SERVICE_UNAVAILABLE, NanoHTTPD.MIME_PLAINTEXT, "no activity")
        else NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "image/jpeg", bytes.inputStream(), bytes.size.toLong())
}
