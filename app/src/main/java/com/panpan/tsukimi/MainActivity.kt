package com.panpan.tsukimi

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import com.panpan.tsukimi.server.DebugHooks
import com.panpan.tsukimi.ui.components.CaptchaDialog
import com.panpan.tsukimi.ui.components.MessageHost
import com.panpan.tsukimi.ui.detail.DetailScreen
import com.panpan.tsukimi.ui.home.HomeScreen
import com.panpan.tsukimi.ui.nav.LocalGraph
import com.panpan.tsukimi.ui.nav.LocalNavEntry
import com.panpan.tsukimi.ui.nav.LocalNavigator
import com.panpan.tsukimi.ui.nav.Navigator
import com.panpan.tsukimi.ui.nav.Route
import com.panpan.tsukimi.ui.player.PlayerScreen
import com.panpan.tsukimi.ui.settings.RulesScreen
import com.panpan.tsukimi.ui.theme.Palette
import com.panpan.tsukimi.ui.theme.TsukimiTheme

class MainActivity : ComponentActivity() {
    private val graph get() = (application as TsukimiApp).graph

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        graph.start()
        setContent { AppRoot(graph) }
        DebugHooks.attach(this)
    }

    override fun onDestroy() {
        DebugHooks.detach(this)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // 网络切换后局域网地址可能变化；若刚授予安装未知应用权限则自动继续安装
        graph.console.refreshAddress()
        graph.resumePendingInstall()
    }
}

@Composable
fun AppRoot(graph: AppGraph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val nav = remember { Navigator() }
    val holder = rememberSaveableStateHolder()
    SideEffect { nav.onEntryRemoved = { holder.removeState(it) } }

    TsukimiTheme(settings.uiScale) {
        CompositionLocalProvider(LocalGraph provides graph, LocalNavigator provides nav) {
            BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
            // 手机控制台发来搜索词：回到首页，由首页切到搜索 Tab
            LaunchedEffect(Unit) {
                graph.pendingSearch.collect { if (it != null) nav.popToRoot() }
            }
            Box(
                Modifier.fillMaxSize().background(Palette.Bg).onPreviewKeyEvent { e ->
                    // 遥控器的搜索键：回到首页搜索并直接开始语音输入
                    if (e.key != Key.Search) return@onPreviewKeyEvent false
                    if (e.type == KeyEventType.KeyDown && nav.top.route !is Route.Player) {
                        nav.popToRoot()
                        graph.openSearch.value = true
                        graph.pendingVoice.value = true
                    }
                    true
                },
            ) {
                val entry = nav.top
                key(entry.id) {
                    CompositionLocalProvider(LocalNavEntry provides entry) {
                        holder.SaveableStateProvider(entry.id) {
                            when (val r = entry.route) {
                                Route.Home -> HomeScreen()
                                is Route.Detail -> DetailScreen(r.subjectId)
                                is Route.Player -> PlayerScreen(r.subjectId, r.episodeIndex)
                                Route.Rules -> RulesScreen()
                            }
                        }
                    }
                }
                CaptchaDialog()
                MessageHost()
            }
        }
    }
}
