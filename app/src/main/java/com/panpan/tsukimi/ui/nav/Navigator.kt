package com.panpan.tsukimi.ui.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import com.panpan.tsukimi.AppGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.util.concurrent.atomic.AtomicLong

sealed interface Route {
    data object Home : Route
    data class Detail(val subjectId: Int) : Route
    /** episodeIndex 为 Bangumi 正片列表中的下标；-1 表示接着上次看。 */
    data class Player(val subjectId: Int, val episodeIndex: Int = -1) : Route
    data object Rules : Route
}

/** 页面状态持有者：跟随导航条目存活，出栈时取消协程。 */
abstract class ScreenModel {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    open fun onCleared() {}
    internal fun clear() {
        onCleared()
        scope.cancel()
    }
}

class NavEntry(val route: Route) {
    val id: Long = nextId.incrementAndGet()
    val models = HashMap<String, ScreenModel>()
    /** 离开页面时最后获得焦点的条目，返回时恢复。 */
    var focusKey: String? = null

    companion object {
        private val nextId = AtomicLong(0)
    }
}

class Navigator {
    val stack = mutableStateListOf(NavEntry(Route.Home))
    val top: NavEntry get() = stack.last()
    var onEntryRemoved: ((Long) -> Unit)? = null

    fun push(route: Route) {
        // 同一个播放页不重复入栈
        if (top.route == route) return
        stack.add(NavEntry(route))
    }

    /** 播放页之间切换（例如下一集）时替换栈顶，避免返回时层层回退。 */
    fun replace(route: Route) {
        val old = stack.removeAt(stack.lastIndex)
        dispose(old)
        stack.add(NavEntry(route))
    }

    fun popToRoot() {
        while (stack.size > 1) pop()
    }

    fun pop(): Boolean {
        if (stack.size <= 1) return false
        val old = stack.removeAt(stack.lastIndex)
        dispose(old)
        return true
    }

    private fun dispose(entry: NavEntry) {
        entry.models.values.forEach { it.clear() }
        onEntryRemoved?.invoke(entry.id)
    }
}

val LocalNavigator = staticCompositionLocalOf<Navigator> { error("no navigator") }
val LocalNavEntry = staticCompositionLocalOf<NavEntry> { error("no entry") }
val LocalGraph = staticCompositionLocalOf<AppGraph> { error("no graph") }

@Composable
inline fun <reified T : ScreenModel> rememberScreenModel(key: String = T::class.java.name, crossinline factory: () -> T): T {
    val entry = LocalNavEntry.current
    return remember(entry, key) {
        @Suppress("UNCHECKED_CAST")
        entry.models.getOrPut(key) { factory() } as T
    }
}
