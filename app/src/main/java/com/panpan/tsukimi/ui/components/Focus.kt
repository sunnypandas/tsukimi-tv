package com.panpan.tsukimi.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import com.panpan.tsukimi.ui.nav.LocalNavEntry

/** 当前页面里可恢复焦点的节点登记表。 */
class FocusRegistry {
    internal val requesters = HashMap<String, FocusRequester>()

    /** 尝试把焦点送到 key 对应的节点；节点尚未组合时返回 false。 */
    fun request(key: String): Boolean = requesters[key]?.tryFocus() ?: false
}

val LocalFocusRegistry = compositionLocalOf<FocusRegistry?> { null }

/**
 * 登记一个可恢复焦点的节点：获得焦点时记到当前导航条目上，返回此页时可以恢复到这里。
 */
@Composable
fun Modifier.focusMemory(key: String): Modifier {
    val entry = LocalNavEntry.current
    val registry = LocalFocusRegistry.current
    val requester = remember(key) { FocusRequester() }
    DisposableEffect(key, registry) {
        registry?.requesters?.put(key, requester)
        onDispose { if (registry?.requesters?.get(key) === requester) registry.requesters.remove(key) }
    }
    return this
        .focusRequester(requester)
        .onFocusChanged { if (it.isFocused) entry.focusKey = key }
}

/**
 * 页面数据就绪后送焦点：优先回到离开时的条目，否则用默认条目。
 * 最多等待若干帧让懒加载列表完成布局；用户在此期间按键移动焦点不受影响。
 */
@Composable
fun RestoreFocus(registry: FocusRegistry, defaultKey: String?, ready: Boolean) {
    val entry = LocalNavEntry.current
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        val wanted = listOfNotNull(entry.focusKey, defaultKey)
        if (wanted.isEmpty()) return@LaunchedEffect
        repeat(30) {
            if (wanted.any { registry.request(it) }) return@LaunchedEffect
            withFrameNanos { }
        }
    }
}

/** 请求焦点；节点未就绪时返回 false（而不是抛异常）。 */
fun FocusRequester.tryFocus(): Boolean = runCatching { requestFocus(FocusDirection.Enter) }.getOrDefault(false)

/**
 * 横向列表/网格：在两端按 ← → 时不让焦点“穿越”到别的区域（例如顶部 Tab），
 * 避免在行尾多按一下就切走了页面。上下方向不受影响。
 */
fun Modifier.trapHorizontalExit(): Modifier = focusProperties {
    onExit = {
        if (requestedFocusDirection == FocusDirection.Left || requestedFocusDirection == FocusDirection.Right) cancelFocusChange()
    }
}
