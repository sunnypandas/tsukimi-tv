package com.panpan.tsukimi.server

import android.app.Activity
import android.content.Context
import com.panpan.tsukimi.source.SourceSession
import fi.iki.elonen.NanoHTTPD
import okhttp3.OkHttpClient

/** 调试能力门面（release 源集空实现：生产包不包含任何调试注入或截屏代码）。 */
object DebugHooks {
    fun attach(activity: Activity) = Unit
    fun detach(activity: Activity) = Unit
    suspend fun runSourceProbe(http: OkHttpClient, session: SourceSession, episodeNumber: Int, episodeIndex: Int) = Unit
    fun serve(context: Context, session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response? = null
}
