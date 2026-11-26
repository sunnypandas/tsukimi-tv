package com.panpan.tsukimi.ui.components

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.panpan.tsukimi.ui.nav.LocalGraph

/** 系统里有没有能处理语音输入的应用（很多国内盒子没有，或被厂商语音助手接管）。 */
fun voiceAvailable(context: Context): Boolean = runCatching {
    context.packageManager.queryIntentActivities(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0).isNotEmpty()
}.getOrDefault(false)

private fun voiceIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
    putExtra(RecognizerIntent.EXTRA_PROMPT, "说出番剧名")
    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
}

/**
 * 语音搜索按钮：调用系统语音识别，识别结果直接拿去搜索。
 * 设备没有语音识别时不显示。遥控器上的搜索键也会触发它（见 AppGraph.pendingVoice）。
 */
@Composable
fun VoiceSearchButton(onResult: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val graph = LocalGraph.current
    val available = remember { voiceAvailable(context) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
            ?.trimEnd('。', '.', '！', '!', '？', '?')
        if (!text.isNullOrBlank()) onResult(text)
    }
    fun start() {
        runCatching { launcher.launch(voiceIntent()) }.onFailure { graph.toast("无法启动语音识别：${it.message}") }
    }
    LaunchedEffect(available) {
        graph.pendingVoice.collect { requested ->
            if (!requested) return@collect
            graph.pendingVoice.value = false
            if (available) start() else graph.toast("这台设备没有语音识别服务，可以用手机扫码输入")
        }
    }
    if (available) PillButton("🎤 语音", onClick = { start() }, modifier = modifier)
}
