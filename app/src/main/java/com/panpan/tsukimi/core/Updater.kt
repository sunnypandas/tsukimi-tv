package com.panpan.tsukimi.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.panpan.tsukimi.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/** 更新清单：放在任意 HTTP 地址或 WebDAV 上。 */
@Serializable
data class UpdateManifest(
    val versionCode: Int = 0,
    val versionName: String = "",
    /** 安装包地址；相对路径按清单所在目录解析。 */
    val url: String = "",
    val notes: String = "",
)

/**
 * 侧载应用没有商店帮忙升级，这里提供两条路：
 * 1. 手机控制台上传安装包（手机下载好新版本，直接传到电视）；
 * 2. 设置里填一个更新清单地址，检查并下载新版本。
 * 两种方式最后都调起系统安装界面，由用户确认安装。
 */
object Updater {
    fun updatesDir(context: Context) = File(context.cacheDir, "updates").apply { mkdirs() }

    /** 校验是本应用的安装包（包名一致），返回其版本名。 */
    fun inspect(context: Context, apk: File): Result<String> = runCatching {
        val info = context.packageManager.getPackageArchiveInfo(apk.path, 0) ?: error("不是有效的安装包")
        require(info.packageName == context.packageName) { "这是其他应用的安装包（${info.packageName}）" }
        info.versionName ?: "?"
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /** 调起系统安装界面；没有"安装未知应用"权限时先打开授权页。 */
    fun install(context: Context, apk: File) {
        if (!canInstall(context)) {
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(i) }
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    suspend fun fetchManifest(http: OkHttpClient, url: String): UpdateManifest = withContext(Dispatchers.IO) {
        val text = http.fetchText(Request.Builder().url(url).header("Cache-Control", "no-cache").build())
        AppJson.decodeFromString(UpdateManifest.serializer(), text)
    }

    fun isNewer(m: UpdateManifest): Boolean = m.versionCode > BuildConfig.VERSION_CODE

    fun sanitizeVersionFileName(versionName: String, versionCode: Int): String {
        val raw = versionName.ifBlank { versionCode.toString() }
        val clean = raw.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_')
        return "tsukimi-${clean.ifBlank { versionCode.toString() }}.apk"
    }

    fun resolveApkUrl(manifestUrl: String, url: String): String {
        val trimmed = url.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        return manifestUrl.toHttpUrlOrNull()?.resolve(trimmed)?.toString()
            ?: (manifestUrl.substringBefore('#').substringBefore('?').substringBeforeLast('/') + "/" + trimmed.trimStart('/'))
    }

    /** 下载安装包到缓存目录，返回文件。 */
    suspend fun download(context: Context, http: OkHttpClient, manifestUrl: String, m: UpdateManifest, onProgress: (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            val apkUrl = resolveApkUrl(manifestUrl, m.url)
            val dir = updatesDir(context)
            val out = File(dir, sanitizeVersionFileName(m.versionName, m.versionCode))
            require(out.canonicalFile.parentFile == dir.canonicalFile) { "安装包路径非法" }
            http.newCall(Request.Builder().url(apkUrl).build()).await().use { r ->
                if (!r.isSuccessful) throw HttpException(r.code, "下载失败（HTTP ${r.code}）")
                val total = r.body.contentLength()
                out.outputStream().use { o ->
                    r.body.byteStream().use { i ->
                        val buf = ByteArray(64 * 1024)
                        var read = 0L
                        var last = -1
                        while (true) {
                            val n = i.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            read += n
                            if (total > 0) {
                                val pct = (read * 100 / total).toInt()
                                if (pct != last) {
                                    last = pct
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                }
            }
            inspect(context, out).getOrThrow()
            out
        }
}
