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
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.tryFocus() }

    val sorted = remember(rules, health) {
        rules.sortedWith(compareByDescending<InstalledRule> { it.state.enabled && !it.rule.needsCaptcha }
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
                "确认键启用/停用。排序时会参考成功率与解析速度，失效的源会自动沉底。",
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
        items(sorted, key = { it.rule.name }) { r ->
            RuleRow(r, health[r.rule.name]) { scope.launch { graph.rules.setEnabled(r.rule.name, !r.state.enabled); graph.finder.invalidate() } }
        }
    }
}

@Composable
private fun RuleRow(r: InstalledRule, h: RuleHealth?, onToggle: () -> Unit) {
    val active = r.state.enabled && !r.rule.needsCaptcha
    TvCard(onClick = onToggle, modifier = Modifier.fillMaxWidth(), focusedScale = 1.02f) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(r.rule.name, style = MaterialTheme.typography.titleMedium, color = if (active) Palette.Text else Palette.TextDim)
                    Tag("v${r.rule.version}")
                    Tag(if (r.rule.usesApiSearch) "API" else "XPath")
                    if (r.state.custom) Tag("自定义")
                    if (r.rule.needsCaptcha) Tag("需验证码", Palette.Bad)
                }
                val stats = h?.let {
                    val total = it.searchOk + it.searchFail + it.resolveOk + it.resolveFail
                    if (total == 0) "暂无统计" else buildString {
                        append("成功率 ${(it.successRate * 100).roundToInt()}%")
                        if (it.avgResolveMs > 0) append(" · 平均解析 %.1fs".format(it.avgResolveMs / 1000f))
                        if (it.lastError.isNotBlank()) append(" · 最近错误：${it.lastError.take(40)}")
                    }
                } ?: "暂无统计"
                Text(stats, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1)
            }
            Text(
                when {
                    r.rule.needsCaptcha -> "不可用"
                    r.state.enabled -> "已启用"
                    else -> "已停用"
                },
                style = MaterialTheme.typography.titleMedium,
                color = if (active) Palette.Ok else Palette.TextDim,
            )
        }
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
