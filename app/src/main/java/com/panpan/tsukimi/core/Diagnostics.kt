package com.panpan.tsukimi.core

import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import com.panpan.tsukimi.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 日志与崩溃记录：崩溃时把堆栈写进文件，下次启动提示；手机控制台可以下载一份诊断日志
 * （设备信息 + 最近的崩溃 + 本进程的 logcat），出问题时方便发给开发者看。
 */
object Diagnostics {
    private const val CRASH_FILE = "last_crash.txt"
    private fun nowStamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())

    fun installCrashHandler(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val file = File(context.filesDir, CRASH_FILE)
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                file.writeText("时间：${nowStamp()}\n线程：${thread.name}\n版本：${BuildConfig.VERSION_NAME}\n\n$sw")
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** 上次运行是否崩溃过（读取后保留文件，诊断日志里还要用）。返回崩溃时间与摘要。 */
    fun lastCrashSummary(context: Context): String? {
        val f = File(context.filesDir, CRASH_FILE)
        if (!f.exists()) return null
        val marker = File(context.filesDir, "$CRASH_FILE.seen")
        if (marker.exists() && marker.lastModified() >= f.lastModified()) return null
        marker.writeText("1")
        return f.readLines().firstOrNull()?.removePrefix("时间：")
    }

    /** 本进程最近的 logcat（应用只能读到自己的日志，无需权限）。 */
    fun logcat(maxLines: Int = 3000): String = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-v", "time", "-t", maxLines.toString(), "--pid=${Process.myPid()}")
            .redirectErrorStream(true).start()
        try {
            p.inputStream.bufferedReader().use { it.readText() }
        } finally {
            runCatching { p.destroy() }
        }
    }.getOrElse { "读取 logcat 失败：${it.message}" }

    fun report(context: Context, extra: Map<String, String> = emptyMap()): String = buildString {
        appendLine("月见 Tsukimi TV 诊断日志")
        appendLine("导出时间：${nowStamp()}")
        appendLine("版本：${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})${if (BuildConfig.DEBUG) " debug" else ""}")
        appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        val webView = runCatching { android.webkit.WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } }.getOrNull()
        appendLine("WebView：${webView ?: "未知"}")
        extra.forEach { (k, v) -> appendLine("$k：$v") }
        val crash = File(context.filesDir, CRASH_FILE)
        if (crash.exists()) {
            appendLine()
            appendLine("==== 最近一次崩溃 ====")
            appendLine(crash.readText())
        }
        appendLine()
        appendLine("==== logcat ====")
        append(logcat())
    }.also { Log.i("Diagnostics", "已导出诊断日志 ${it.length} 字") }
}
