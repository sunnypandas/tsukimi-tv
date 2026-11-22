package com.panpan.tsukimi.server

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import androidx.core.graphics.scale
import androidx.core.view.drawToBitmap
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 仅调试包启用的远程调试通道：截屏、模拟遥控器按键、读取本进程日志。
 * 通过局域网控制台（带口令）访问，方便在没有电视/投屏的情况下验证焦点与播放流程。
 */
object DebugBridge {
    private const val TAG = "DebugBridge"
    private var activityRef: WeakReference<Activity>? = null
    private val main = Handler(Looper.getMainLooper())
    private val instrumentation by lazy { Instrumentation() }

    fun attach(activity: Activity) {
        activityRef = WeakReference(activity)
    }

    fun detach(activity: Activity) {
        if (activityRef?.get() === activity) activityRef = null
    }

    private val activity: Activity? get() = activityRef?.get()

    /** 当前窗口截图（JPEG），最长边缩到 [maxSide]。 */
    fun screenshot(maxSide: Int = 1280, quality: Int = 70): ByteArray? {
        val act = activity ?: return null
        val bmp = capture(act) ?: return null
        val ratio = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
        val scaled = if (ratio < 1f) bmp.scale((bmp.width * ratio).toInt(), (bmp.height * ratio).toInt()) else bmp
        return ByteArrayOutputStream().use {
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, it)
            it.toByteArray()
        }
    }

    private fun capture(act: Activity): Bitmap? {
        val decor = act.window?.decorView ?: return null
        if (decor.width <= 0 || decor.height <= 0) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val bmp = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
            val latch = CountDownLatch(1)
            var ok = false
            main.post {
                runCatching {
                    PixelCopy.request(act.window, bmp, { r -> ok = r == PixelCopy.SUCCESS; latch.countDown() }, main)
                }.onFailure { latch.countDown() }
            }
            latch.await(3, TimeUnit.SECONDS)
            if (ok) return bmp
        }
        val latch = CountDownLatch(1)
        var out: Bitmap? = null
        main.post {
            out = runCatching { decor.drawToBitmap() }.getOrNull()
            latch.countDown()
        }
        latch.await(3, TimeUnit.SECONDS)
        return out
    }

    /** 依次发送按键（名称如 DPAD_DOWN / KEYCODE_BACK / 数字键值）。必须在后台线程调用。 */
    fun keys(names: List<String>, gapMs: Long = 180) {
        for (name in names) {
            val n = name.trim().uppercase()
            if (n.isEmpty()) continue
            // 支持 "DPAD_RIGHT*5" 这样的重复写法，以及 "WAIT500" 等待
            if (n.startsWith("WAIT")) {
                Thread.sleep(n.removePrefix("WAIT").toLongOrNull() ?: 500)
                continue
            }
            val (keyName, times) = n.split("*").let { it[0] to (it.getOrNull(1)?.toIntOrNull() ?: 1) }
            val code = keyName.toIntOrNull()
                ?: KeyEvent.keyCodeFromString(if (keyName.startsWith("KEYCODE_")) keyName else "KEYCODE_$keyName")
            if (code == KeyEvent.KEYCODE_UNKNOWN) {
                Log.w(TAG, "未知按键 $name")
                continue
            }
            repeat(times) {
                sendKey(code)
                Thread.sleep(gapMs)
            }
        }
    }

    @Volatile
    private var injectDenied = false
    private var touchModeWarned = false
    private var touchModeLogged = false

    private fun sendKey(code: Int) {
        try {
            if (injectDenied) throw SecurityException("denied")
            instrumentation.sendKeyDownUpSync(code)
        } catch (e: Exception) {
            // 新系统不允许应用给自己注入事件：退回到直接分发给 Activity（只提示一次）
            if (!injectDenied) Log.w(TAG, "注入按键失败，改为直接分发: ${e.message}")
            injectDenied = true
            // 点调试按钮本身会进入触屏模式；真实遥控器是非触屏模式，这里尽量切回去
            runCatching { instrumentation.setInTouchMode(false); Thread.sleep(150) }
                .onSuccess { if (!touchModeLogged) { touchModeLogged = true; Log.i(TAG, "已切到非触屏模式（模拟遥控器）") } }
                .onFailure { if (!touchModeWarned) { touchModeWarned = true; Log.w(TAG, "无法退出触屏模式: ${it.message}") } }
            val act = activity ?: return
            val latch = CountDownLatch(1)
            main.post {
                val now = SystemClock.uptimeMillis()
                // 标成遥控器（SOURCE_DPAD）发出的事件：Compose 文本框等会按遥控器而不是键盘方向键处理
                act.dispatchKeyEvent(dpadEvent(now, now, KeyEvent.ACTION_DOWN, code))
                act.dispatchKeyEvent(dpadEvent(now, now + 50, KeyEvent.ACTION_UP, code))
                latch.countDown()
            }
            latch.await(2, TimeUnit.SECONDS)
        }
    }

    private fun dpadEvent(down: Long, time: Long, action: Int, code: Int, repeat: Int = 0) = KeyEvent(
        down, time, action, code, repeat, 0, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
        android.view.InputDevice.SOURCE_DPAD,
    )

    /** 长按某个键（用于测试长按快进等）。 */
    fun longPress(name: String, holdMs: Long) {
        val code = KeyEvent.keyCodeFromString("KEYCODE_" + name.uppercase().removePrefix("KEYCODE_"))
        if (code == KeyEvent.KEYCODE_UNKNOWN) return
        val down = SystemClock.uptimeMillis()
        runCatching {
            instrumentation.sendKeySync(KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0))
            var t = 0L
            var repeat = 1
            while (t < holdMs) {
                Thread.sleep(50)
                t += 50
                val now = SystemClock.uptimeMillis()
                instrumentation.sendKeySync(KeyEvent(down, now, KeyEvent.ACTION_DOWN, code, repeat++))
            }
            instrumentation.sendKeySync(KeyEvent(down, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
        }.onFailure { Log.w(TAG, "长按失败: ${it.message}") }
    }

    /** 点击屏幕坐标（按截图比例 0..1 给出）。 */
    fun tap(fx: Float, fy: Float) {
        val act = activity ?: return
        val decor = act.window?.decorView ?: return
        val loc = IntArray(2)
        decor.getLocationOnScreen(loc)
        val x = loc[0] + fx * decor.width
        val y = loc[1] + fy * decor.height
        val t = SystemClock.uptimeMillis()
        runCatching {
            instrumentation.sendPointerSync(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
            instrumentation.sendPointerSync(MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y, 0))
        }.onFailure { Log.w(TAG, "点击失败: ${it.message}") }
    }

    /** 输入 ASCII 文本（中文请走控制台搜索接口）。 */
    fun text(s: String) {
        runCatching { instrumentation.sendStringSync(s) }.onFailure { Log.w(TAG, "输入失败: ${it.message}") }
    }

    /** 读取本进程最近的日志。应用读取自己进程的日志不需要额外权限。 */
    fun logcat(lines: Int, grep: String?): String {
        val cmd = arrayOf("logcat", "-d", "-v", "time", "-t", lines.toString(), "--pid=${android.os.Process.myPid()}")
        val text = runCatching {
            val p = Runtime.getRuntime().exec(cmd)
            p.inputStream.bufferedReader().use { it.readText() }
        }.getOrElse { "logcat 失败: ${it.message}" }
        if (grep.isNullOrBlank()) return text
        val re = runCatching { Regex(grep, RegexOption.IGNORE_CASE) }.getOrNull()
        return text.lineSequence().filter { if (re != null) re.containsMatchIn(it) else it.contains(grep, true) }.joinToString("\n")
    }
}
