package com.panpan.tsukimi.ui.settings

import com.panpan.tsukimi.ui.components.tryFocus
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.panpan.tsukimi.data.rule.InstalledRule
import com.panpan.tsukimi.data.store.RuleHealth
import com.panpan.tsukimi.ui.components.PillButton
import com.panpan.tsukimi.ui.components.StepperRow
import com.panpan.tsukimi.ui.components.TvCard
import com.panpan.tsukimi.ui.nav.LocalGraph
import com.panpan.tsukimi.ui.theme.Dimens
import com.panpan.tsukimi.ui.theme.Palette
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun RulesScreen() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val rules by graph.rules.rules.collectAsStateWithLifecycle()
    val syncing by graph.rules.syncing.collectAsStateWithLifecycle()
    val health by graph.local.ruleHealth.state.collectAsStateWithLifecycle()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val probe by graph.prober.progress.collectAsStateWithLifecycle()
    val pendingCaptcha by graph.captcha.pending.collectAsStateWithLifecycle()
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.tryFocus() }

    val sorted = remember(rules, health) {
        rules.sortedWith(compareByDescending<InstalledRule> { it.state.active }
            .thenByDescending { health[it.rule.name]?.probeOk != false }
            .thenByDescending { (health[it.rule.name] ?: RuleHealth()).successRate })
    }

    LazyColumn(
        Modifier.fillMaxSize().background(Palette.Bg),
        contentPadding = PaddingValues(horizontal = Dimens.SafeH, vertical = Dimens.SafeV),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("片源规则", style = MaterialTheme.typography.headlineMedium)
            Text(
                "确认键启用/停用。排序时会参考成功率、解析速度和每天的体检结果，失效的源会自动沉底。",
                style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                PillButton(
                    if (syncing) "同步中…" else "同步/更新规则", primary = true,
                    onClick = { scope.launch { graph.syncRules() } },
                    modifier = Modifier.focusRequester(first),
                )
                PillButton(
                    if (probe.running) "体检中 ${probe.done}/${probe.total} · ${probe.current}" else "立即体检",
                    onClick = { if (!probe.running) graph.probeNow() },
                )
                if (settings.ruleRepoUrl.isNotBlank()) {
                    PillButton("改回官方仓库", onClick = {
                        scope.launch {
                            graph.settings.update { it.copy(ruleRepoUrl = "") }
                            graph.syncRules()
                        }
                    })
                }
            }
        }
        if (settings.ruleRepoUrl.isBlank()) item {
            val mirrors = graph.rules.mirrors
            val idx = settings.preferredMirror.coerceIn(0, mirrors.lastIndex)
            StepperRow(
                "优先镜像", mirrors[idx].first,
                onDecrease = { scope.launch { graph.settings.update { it.copy(preferredMirror = (idx - 1 + mirrors.size) % mirrors.size) } } },
                onIncrease = { scope.launch { graph.settings.update { it.copy(preferredMirror = (idx + 1) % mirrors.size) } } },
                hint = "不可用时会自动尝试其他镜像",
            )
        }
        if (rules.isEmpty()) item {
            Text("还没有规则。按上方按钮从仓库同步。", color = Palette.TextDim, style = MaterialTheme.typography.titleMedium)
        }
        item {
            Text(
                "体检：空闲时每天用《葬送的芙莉莲》对每个源走一遍「搜索 → 选集 → 解析」，播放时自动暂停。",
                style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
            )
        }
        items(sorted, key = { it.rule.name }) { r ->
            RuleRow(
                r, health[r.rule.name],
                captchaPending = r.rule.name in pendingCaptcha,
                onVerify = { graph.captcha.begin(r.rule) },
            ) {
                if (r.state.retired) graph.toast("官方已下架，重新上架后会自动同步")
                else scope.launch { graph.rules.setEnabled(r.rule.name, !r.state.enabled); graph.finder.invalidate() }
            }
        }
    }
}

@Composable
private fun RuleRow(r: InstalledRule, h: RuleHealth?, captchaPending: Boolean, onVerify: () -> Unit, onToggle: () -> Unit) {
    val active = r.state.active
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TvCard(onClick = onToggle, modifier = Modifier.weight(1f), focusedScale = 1.02f) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(r.rule.name, style = MaterialTheme.typography.titleMedium, color = if (active) Palette.Text else Palette.TextDim)
                        Tag("v${r.rule.version}")
                        Tag(if (r.rule.usesApiSearch) "API" else "XPath")
                        if (r.state.custom) Tag("自定义")
                        if (r.rule.needsCaptcha) Tag(if (r.rule.antiCrawlerConfig?.needsUser == true) "验证码" else "自动验证", Palette.Moon)
                        probeTag(h)?.let { (text, color) -> Tag(text, color) }
                    }
                    Text(stats(h), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1)
                }
                Text(
                    if (r.state.retired) "官方已下架" else if (active) "已启用" else "已停用",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (active) Palette.Ok else Palette.TextDim,
                )
            }
        }
        if (captchaPending) PillButton("🔒 验证", onClick = onVerify)
    }
}

private fun probeTag(h: RuleHealth?): Pair<String, androidx.compose.ui.graphics.Color>? {
    val ok = h?.probeOk
    return when {
        h == null || h.probeAt == 0L -> null
        ok == true -> "体检可用 %.1fs".format(h.probeMs / 1000f) to Palette.Ok
        ok == false -> "体检失败" to Palette.Bad
        else -> "体检跳过" to Palette.TextDim
    }
}

private fun stats(h: RuleHealth?): String {
    if (h == null) return "暂无统计"
    val total = h.searchOk + h.searchFail + h.resolveOk + h.resolveFail
    val parts = mutableListOf<String>()
    if (total > 0) parts += "成功率 ${(h.successRate * 100).roundToInt()}%"
    if (h.avgResolveMs > 0) parts += "平均解析 %.1fs".format(h.avgResolveMs / 1000f)
    if (h.probeAt > 0 && h.probeOk != true && h.probeError.isNotBlank()) {
        parts += "体检：${h.probeError.take(40)}（${ago(h.probeAt)}）"
    } else if (h.lastError.isNotBlank()) {
        parts += "最近错误：${h.lastError.take(40)}"
    }
    return parts.joinToString(" · ").ifEmpty { "暂无统计" }
}

private fun ago(t: Long): String {
    val m = (System.currentTimeMillis() - t) / 60_000
    return when {
        m < 1 -> "刚刚"
        m < 60 -> "$m 分钟前"
        m < 48 * 60 -> "${m / 60} 小时前"
        else -> "${m / 1440} 天前"
    }
}

@Composable
private fun Tag(text: String, color: androidx.compose.ui.graphics.Color = Palette.TextDim) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier = Modifier.background(androidx.compose.ui.graphics.Color(0x22FFFFFF), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
