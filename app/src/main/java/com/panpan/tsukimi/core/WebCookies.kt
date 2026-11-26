package com.panpan.tsukimi.core

import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * 让 OkHttp 与 WebView 共用同一份 Cookie。
 *
 * 片源站点的验证码、登录都在 WebView 里完成，Cookie 留在系统 CookieManager 中；
 * 规则搜索走 OkHttp，借这个 CookieJar 带上同样的 Cookie，验证一次后两边都能用。
 */
object WebViewCookieJar : CookieJar {
    private val manager: CookieManager? by lazy { runCatching { CookieManager.getInstance() }.getOrNull() }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val m = manager ?: return
        val target = url.toString()
        cookies.forEach { runCatching { m.setCookie(target, it.toString()) } }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val m = manager ?: return emptyList()
        val header = runCatching { m.getCookie(url.toString()) }.getOrNull() ?: return emptyList()
        return header.split(';').mapNotNull { part ->
            val p = part.trim()
            if (p.isEmpty()) null else Cookie.parse(url, p)
        }
    }

    fun flush() {
        runCatching { manager?.flush() }
    }
}
