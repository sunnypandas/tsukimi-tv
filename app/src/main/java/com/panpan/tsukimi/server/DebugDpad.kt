package com.panpan.tsukimi.server

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.TextView
import java.util.concurrent.Executors
import kotlinx.coroutines.launch

/**
 * 调试包专用：屏幕角落的半透明遥控器。点按钮会向本应用注入真实的方向键事件，
 * 用于在手机/投屏上验证电视的焦点行为。按钮本身不可聚焦，不会抢走焦点。
 */
object DebugDpad {
    private val worker = Executors.newSingleThreadExecutor()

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
                            // 直接分发的返回键不会走系统的预测性返回，这里改调 OnBackPressedDispatcher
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

    private var logView: TextView? = null
    private val main = Handler(Looper.getMainLooper())
    private val TAGS = Regex("""[VDIWEF]/(SourceSession|VideoSniffer|PlayerModel|HomeModel|DetailModel|AppGraph|RuleRepository|RuleEngine|RemoteConsole|Dandan\w*|SourceProbe|SnifferNet|DebugBridge|AndroidRuntime|ExoPlayerImpl\w*)""")

    private val STACK = Regex(""":\s+(at [\w.$]+\(|\.\.\. \d+ more)""")

    private fun toggleLog(activity: Activity) {
        val existing = logView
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
        logView = tv
        refreshLog()
    }

    private fun refreshLog() {
        val tv = logView ?: return
        if (tv.visibility != View.VISIBLE) return
        worker.execute {
            val lines = DebugBridge.logcat(1500, null).lineSequence()
                .filter { TAGS.containsMatchIn(it) && !STACK.containsMatchIn(it) }
                .map { it.replace(Regex("""^\d+-\d+ (\d+:\d+:\d+)\.\d+ """), "$1 ").replace(Regex("""\(\s*\d+\):"""), ":") }
                .toList()
            main.post {
                // TextView 超高时只显示顶部，这里按可容纳的行数截取最新的几行
                val fit = if (tv.height > 0 && tv.lineHeight > 0) (tv.height - tv.paddingTop - tv.paddingBottom) / tv.lineHeight else 18
                tv.text = lines.takeLast(fit.coerceAtLeast(4)).joinToString("\n")
                // 长行会折行：布局后若仍超高，裁掉顶部多出来的部分
                tv.post {
                    val layout = tv.layout ?: return@post
                    val avail = tv.height - tv.paddingTop - tv.paddingBottom
                    if (layout.height > avail) {
                        val cut = (0 until layout.lineCount).firstOrNull { layout.getLineTop(it) >= layout.height - avail } ?: return@post
                        tv.text = tv.text.subSequence(layout.getLineStart(cut), tv.text.length)
                    }
                }
                main.postDelayed({ refreshLog() }, 1500)
            }
        }
    }
}
