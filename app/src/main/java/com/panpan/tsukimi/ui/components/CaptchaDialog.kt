package com.panpan.tsukimi.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.panpan.tsukimi.data.resolve.CaptchaSolver.State
import com.panpan.tsukimi.ui.nav.LocalGraph
import com.panpan.tsukimi.ui.theme.Palette

/**
 * 片源验证码弹窗（全局）：显示站点的验证码图片，用遥控器输入或手机扫码输入。
 * 验证通过后片源会话会自动重新搜索这个站点。
 */
@Composable
fun CaptchaDialog() {
    val graph = LocalGraph.current
    val state by graph.captcha.state.collectAsStateWithLifecycle()
    val s = state
    if (s is State.Idle) return
    val rule = when (s) {
        is State.Working -> s.rule
        is State.NeedInput -> s.rule
        is State.Failed -> s.rule
        State.Idle -> ""
    }
    var code by remember(rule) { mutableStateOf("") }
    val fieldFocus = remember { FocusRequester() }
    val actionFocus = remember { FocusRequester() }
    BackHandler { graph.captcha.cancel() }

    // 出现验证码时焦点放到输入框；出错时放到「重试」
    LaunchedEffect(s.javaClass, (s as? State.NeedInput)?.dataUrl) {
        if (s is State.NeedInput) code = ""
        repeat(10) {
            val ok = when (s) {
                is State.NeedInput -> fieldFocus.tryFocus()
                else -> actionFocus.tryFocus()
            }
            if (ok) return@LaunchedEffect
            withFrameNanos { }
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 720.dp).background(Palette.Surface, RoundedCornerShape(20.dp)).padding(32.dp)
                .focusProperties { onExit = { cancelFocusChange() } }.focusGroup(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("「$rule」需要验证", style = MaterialTheme.typography.headlineSmall, color = Palette.Moon)
            Text(
                "这个片源站点要求输入验证码。验证一次后一段时间内不用再输，通过后会自动重新搜索。",
                style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
            )
            when (s) {
                is State.Working -> {
                    Text(s.message, style = MaterialTheme.typography.titleLarge)
                    PillButton("取消", onClick = { graph.captcha.cancel() }, modifier = Modifier.focusRequester(actionFocus))
                }
                is State.Failed -> {
                    Text(s.message, style = MaterialTheme.typography.titleMedium, color = Palette.Bad)
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        PillButton("重试", primary = true, onClick = {
                            graph.rules.find(rule)?.let { graph.captcha.begin(it) }
                        }, modifier = Modifier.focusRequester(actionFocus))
                        PillButton("关闭", onClick = { graph.captcha.cancel() })
                    }
                }
                is State.NeedInput -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        Box(Modifier.background(Color.White, RoundedCornerShape(8.dp)).padding(8.dp)) {
                            Image(
                                bitmap = s.image.asImageBitmap(),
                                contentDescription = "验证码",
                                contentScale = ContentScale.Fit,
                                filterQuality = FilterQuality.None,
                                modifier = Modifier.height(96.dp).width((96f * s.image.width / s.image.height.coerceAtLeast(1)).dp.coerceAtMost(360.dp)),
                            )
                        }
                        ConsoleQr("也可以用手机输入", size = 96.dp)
                    }
                    if (s.wrong) Text("验证码不对，请再试一次", style = MaterialTheme.typography.titleMedium, color = Palette.Bad)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        TvTextField(
                            value = code,
                            onValueChange = { code = it.take(16) },
                            placeholder = "按确认键输入验证码",
                            modifier = Modifier.width(300.dp),
                            fieldModifier = Modifier.focusRequester(fieldFocus),
                            imeAction = ImeAction.Done,
                            onSubmit = { graph.captcha.submit(code) },
                        )
                        PillButton("提交", primary = true, enabled = code.isNotBlank(), onClick = { graph.captcha.submit(code) })
                        PillButton("换一张", onClick = { graph.captcha.refresh() })
                        PillButton("取消", onClick = { graph.captcha.cancel() }, modifier = Modifier.focusRequester(actionFocus))
                    }
                }
                State.Idle -> {}
            }
        }
    }
}

/**
 * 验证码弹窗关闭后把焦点送回页面：按顺序尝试 [targets]（第一个通常是打开弹窗的那个按钮；
 * 验证通过后它会消失，就落到后面的备选上）。不处理的话焦点会留在已经移除的弹窗里。
 */
@Composable
fun RefocusAfterCaptcha(vararg targets: FocusRequester) {
    val graph = LocalGraph.current
    val state by graph.captcha.state.collectAsStateWithLifecycle()
    var wasOpen by remember { mutableStateOf(false) }
    val idle = state is State.Idle
    LaunchedEffect(idle) {
        if (!idle) {
            wasOpen = true
            return@LaunchedEffect
        }
        if (!wasOpen) return@LaunchedEffect
        wasOpen = false
        repeat(10) {
            if (targets.any { it.tryFocus() }) return@LaunchedEffect
            withFrameNanos { }
        }
    }
}
