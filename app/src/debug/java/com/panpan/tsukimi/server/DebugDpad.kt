package com.panpan.tsukimi.server

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.TextView
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/**
 * 调试包专用：屏幕角落的半透明遥控器。点按钮会向本应用注入真实的方向键事件，
 * 用于在手机/投屏上验证电视的焦点行为。按钮本身不可聚焦，不会抢走焦点。
 */
object DebugDpad {
    private val worker = Executors.newSingleThreadExecutor()
    private var logViewRef: WeakReference<TextView>? = null
    private val main = Handler(Looper.getMainLooper())
    private val TAGS = Regex("""[VDIWEF]/(SourceSession|VideoSniffer|PlayerModel|HomeModel|DetailModel|AppGraph|RuleRepository|RuleEngine|RemoteConsole|Dandan\w*|SourceProbe|SnifferNet|DebugBridge|AndroidRuntime|ExoPlayerImpl\w*)""")
    private val STACK = Regex(""":\s+(at [\w.$]+\(|\.\.\. \d+ more)""")

    fun install(activity: Activity) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val grid = GridLayout(activity).apply {
            columnCount = 4
            rowCount = 3
            alpha = 0.75f
        }
        val keys = listOf(
            "⟲" to KeyEvent.KEYCODE_BACK, "▲" to KeyEvent.KEYCODE_DPAD_UP, "☰" to KeyEvent.KEYCODE_MENU, "⏯" to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            "◀" to KeyEvent.KEYCODE_DPAD_LEFT, "OK" to KeyEvent.KEYCODE_DPAD_CENTER, "▶" to KeyEvent.KEYCODE_DPAD_RIGHT, "PRB" to -2,
            "" to 0, "▼" to KeyEvent.KEYCODE_DPAD_DOWN, "" to 0, "LOG" to -1,
        )
        for ((label, code) in keys) {
            val v = TextView(activity).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 15f
                setTextColor(Color.WHITE)
                isFocusable = false
                isFocusableInTouchMode = false
                if (code != 0) {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(0xCC333333.toInt())
                        setStroke(dp(1), 0x88FFFFFF.toInt())
                    }
                    setOnClickListener {
                        when (code) {
                            -1 -> toggleLog(activity)
                            -2 -> probe(activity)
                            KeyEvent.KEYCODE_BACK -> (activity as? androidx.activity.ComponentActivity)?.onBackPressedDispatcher?.onBackPressed()
                            else -> worker.execute { DebugBridge.keys(listOf(code.toString()), gapMs = 0) }
                        }
                    }
                }
            }
            grid.addView(v, GridLayout.LayoutParams().apply {
                width = dp(40)
                height = dp(36)
                setMargins(dp(2), dp(2), dp(2), dp(2))
            })
        }
        val toggle = TextView(activity).apply {
            text = "🎮"
            textSize = 16f
            gravity = Gravity.CENTER
            isFocusable = false
            isFocusableInTouchMode = false
            setOnClickListener { grid.visibility = if (grid.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        }
        val root = FrameLayout(activity).apply {
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                bottomMargin = dp(4)
                leftMargin = dp(36)
            })
            addView(toggle, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.BOTTOM or Gravity.START).apply {
                bottomMargin = dp(4)
                leftMargin = dp(2)
            })
        }
        activity.addContentView(
            root,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START),
        )
    }

    fun detach(activity: Activity) {
        val existing = logViewRef?.get()
        if (existing == null || existing.context === activity) {
            logViewRef = null
            main.removeCallbacksAndMessages(null)
        }
    }

    private fun probe(activity: Activity) {
        val graph = (activity.application as com.panpan.tsukimi.TsukimiApp).graph
        val job = graph.debugProbe
        if (job == null) {
            graph.toast("只能在播放页探测片源")
            return
        }
        graph.toast("开始探测全部片源，结果看 LOG")
        graph.appScope.launch { runCatching { job() }.onFailure { android.util.Log.w("SourceProbe", "探测出错", it) } }
    }

    private fun toggleLog(activity: Activity) {
        val existing = logViewRef?.get()?.takeIf { it.context === activity }
        if (existing != null) {
            existing.visibility = if (existing.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            if (existing.visibility == View.VISIBLE) refreshLog()
            return
        }
        val tv = TextView(activity).apply {
            setBackgroundColor(0xCC000000.toInt())
            setTextColor(0xFFB8F0B8.toInt())
            typeface = Typeface.MONOSPACE
            textSize = 8f
            gravity = Gravity.BOTTOM
            isFocusable = false
            isClickable = false
            val pad = (4 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        activity.addContentView(
            tv,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (activity.resources.displayMetrics.heightPixels * 0.55).toInt(), Gravity.TOP),
        )
        logViewRef = WeakReference(tv)
        refreshLog()
    }

    private fun refreshLog() {
        val tv = logViewRef?.get() ?: return
        if (tv.visibility != View.VISIBLE || !tv.isAttachedToWindow) return
        worker.execute {
            val lines = DebugBridge.logcat(1500, null).lineSequence()
                .filter { TAGS.containsMatchIn(it) && !STACK.containsMatchIn(it) }
                .map { it.replace(Regex("""^\d+-\d+ (\d+:\d+:\d+)\.\d+ """), "$1 ").replace(Regex("""\(\s*\d+\):"""), ":") }
                .toList()
            main.post {
                val currentTv = logViewRef?.get() ?: return@post
                if (currentTv.visibility != View.VISIBLE || !currentTv.isAttachedToWindow) return@post
                val fit = if (currentTv.height > 0 && currentTv.lineHeight > 0) {
                    (currentTv.height - currentTv.paddingTop - currentTv.paddingBottom) / currentTv.lineHeight
                } else 18
                currentTv.text = lines.takeLast(fit.coerceAtLeast(4)).joinToString("\n")
                currentTv.post {
                    val layout = currentTv.layout ?: return@post
                    val avail = currentTv.height - currentTv.paddingTop - currentTv.paddingBottom
                    if (layout.height > avail) {
                        val cut = (0 until layout.lineCount).firstOrNull { layout.getLineTop(it) >= layout.height - avail } ?: return@post
                        currentTv.text = currentTv.text.subSequence(layout.getLineStart(cut), currentTv.text.length)
                    }
                }
                main.postDelayed({ refreshLog() }, 1500)
            }
        }
    }
}
