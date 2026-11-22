package com.panpan.tsukimi.ui.settings

import com.panpan.tsukimi.ui.components.trapHorizontalExit
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.panpan.tsukimi.BuildConfig
import com.panpan.tsukimi.data.store.AppSettings
import com.panpan.tsukimi.ui.components.ActionRow
import com.panpan.tsukimi.ui.components.ConsoleQr
import com.panpan.tsukimi.ui.components.StepperRow
import com.panpan.tsukimi.ui.components.ToggleRow
import com.panpan.tsukimi.ui.components.focusMemory
import com.panpan.tsukimi.ui.nav.LocalGraph
import com.panpan.tsukimi.ui.nav.LocalNavigator
import com.panpan.tsukimi.ui.nav.Route
import com.panpan.tsukimi.ui.player.DanmakuSettingsList
import com.panpan.tsukimi.ui.theme.Dimens
import com.panpan.tsukimi.ui.theme.Palette
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsTab() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val s by graph.settings.settings.collectAsStateWithLifecycle()
    val rules by graph.rules.rules.collectAsStateWithLifecycle()
    val syncing by graph.rules.syncing.collectAsStateWithLifecycle()
    fun update(f: (AppSettings) -> AppSettings) = scope.launch { graph.settings.update(f) }

    Row(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f).widthIn(max = 760.dp).focusRestorer().trapHorizontalExit(),
            contentPadding = PaddingValues(start = Dimens.SafeH, end = 24.dp, top = 8.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Header("显示") }
            item {
                StepperRow(
                    "界面缩放", "${(s.uiScale * 100).roundToInt()}%",
                    onDecrease = { update { it.copy(uiScale = scaleStep(it.uiScale, -0.05f)) } },
                    onIncrease = { update { it.copy(uiScale = scaleStep(it.uiScale, 0.05f)) } },
                    hint = "离屏幕较远或屏幕较小时调大，所有文字与按钮同比放大",
                    modifier = Modifier.focusMemory("settings/scale"),
                )
            }

            item { Header("播放") }
            item { ToggleRow("自动播放下一集", s.player.autoNext, { v -> update { it.copy(player = it.player.copy(autoNext = v)) } }) }
            item {
                StepperRow(
                    "片头时长", "${s.player.introSeconds} 秒",
                    onDecrease = { update { it.copy(player = it.player.copy(introSeconds = (it.player.introSeconds - 5).coerceAtLeast(0))) } },
                    onIncrease = { update { it.copy(player = it.player.copy(introSeconds = (it.player.introSeconds + 5).coerceAtMost(240))) } },
                    hint = "播放器里「跳过片头」一次跳过的长度",
                )
            }
            item { ToggleRow("自动跳过片头", s.player.autoSkipIntro, { v -> update { it.copy(player = it.player.copy(autoSkipIntro = v)) } }, hint = "从头播放时直接跳过上面设置的时长") }
            item {
                val steps = listOf(5, 10, 15, 30)
                StepperRow(
                    "快进步长", "${s.player.seekStepSeconds} 秒",
                    onDecrease = { update { it.copy(player = it.player.copy(seekStepSeconds = steps[(steps.indexOf(it.player.seekStepSeconds) - 1).coerceIn(0, steps.lastIndex)])) } },
                    onIncrease = { update { it.copy(player = it.player.copy(seekStepSeconds = steps[(steps.indexOf(it.player.seekStepSeconds) + 1).coerceIn(0, steps.lastIndex)])) } },
                )
            }
            item { ToggleRow("同步进度到 Bangumi", s.syncProgressToBangumi, { v -> update { it.copy(syncProgressToBangumi = v) } }, hint = "看完 85% 时把这一集标记为看过") }

            item { Header("弹幕（默认设置）") }
            item {
                DanmakuSettingsList(s.danmaku, { d -> update { it.copy(danmaku = d) } })
            }

            item { Header("片源") }
            item {
                ActionRow(
                    "片源规则", "${rules.count { it.state.enabled }}/${rules.size} 启用",
                    onClick = { nav.push(Route.Rules) },
                    hint = "Kazumi 规则，可启用/停用并查看健康度",
                )
            }
            item {
                val last = if (s.lastRuleSyncAt > 0) SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(s.lastRuleSyncAt)) else "从未"
                ActionRow(
                    if (syncing) "正在同步规则…" else "立即同步规则", "上次：$last",
                    onClick = { scope.launch { graph.syncRules() } },
                    hint = if (s.ruleRepoUrl.isBlank()) "官方 KazumiRules，自动选择可用镜像" else "自定义仓库：${s.ruleRepoUrl}",
                )
            }

            item { Header("账号") }
            item {
                if (s.bangumiLoggedIn) {
                    ActionRow("退出 Bangumi", s.bangumiNickname.ifBlank { s.bangumiUsername }, onClick = { scope.launch { graph.logoutBangumi() } })
                } else {
                    ActionRow("Bangumi", "未登录", onClick = { graph.console.refreshAddress() }, hint = "用手机扫右侧二维码登录")
                }
            }
            item {
                ActionRow(
                    "弹弹play 弹幕", if (graph.dandan.configured) "已配置" else "未配置",
                    onClick = { graph.console.refreshAddress() },
                    hint = "AppId/AppSecret 可在手机控制台填写",
                )
            }
            item { Header("关于") }
            item { ActionRow("月见 Tsukimi TV", "v${BuildConfig.VERSION_NAME}", onClick = {}, hint = "片源规则来自 KazumiRules · 番剧数据来自 Bangumi · 弹幕来自弹弹play") }
        }
        Box(Modifier.padding(end = Dimens.SafeH, top = 24.dp).widthIn(max = 300.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("手机控制台", style = MaterialTheme.typography.titleLarge)
                Text("登录 Bangumi、填写弹幕凭证、输入搜索词、添加规则，都可以在手机上完成。", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
                ConsoleQr("扫码打开", size = 200.dp)
            }
        }
    }
}

private fun scaleStep(v: Float, d: Float) = (((v + d) * 100).roundToInt() / 100f).coerceIn(0.8f, 1.6f)

@Composable
private fun Header(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleLarge,
        color = Palette.Moon,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp, start = 4.dp),
    )
}
