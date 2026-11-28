package com.panpan.tsukimi.ui.components

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.panpan.tsukimi.ui.theme.Palette
import kotlinx.coroutines.delay

/**
 * 遥控器友好的单行输入框。
 *
 * - 焦点经过时只读（不建立输入连接，系统不会自动弹键盘），按确认键**松开后**才进入编辑并弹出输入法。
 *   电视输入法弹出后会接管遥控器按键，如果在按下时就弹，松开的那一下会落到输入法上，
 *   被当成点了它默认选中的那个键（表现为每次自动多出一个字母）。
 * - 自己维护光标：每次进入编辑光标都放到末尾，外部改了内容（语音、手机输入）也放到末尾。
 * - 有内容时右侧有「✕ 清空」按钮（遥控器按右键过去）；不在编辑状态时，遥控器的删除键删最后一个字。
 * - 方向键直接移动焦点，键盘型遥控器、空鼠也不会被困在输入框里。触屏点进来直接编辑。
 */
@Composable
fun TvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    /** 作用在输入框本身（焦点请求、焦点记忆等）。 */
    fieldModifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Done,
    keyboardType: KeyboardType = KeyboardType.Text,
    textStyle: TextStyle? = null,
    /** 有内容时显示「清空」按钮。 */
    clearable: Boolean = true,
    onSubmit: () -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var confirmDown by remember { mutableStateOf(false) }
    var showRequest by remember { mutableIntStateOf(0) }
    var shownAt by remember { mutableLongStateOf(0L) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val inputMode = LocalInputModeManager.current
    val selfFocus = remember { FocusRequester() }

    // 带光标位置的内容；外部内容变了（语音、手机输入、清空）就以外部为准，光标放末尾
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    LaunchedEffect(value) {
        if (field.text != value) field = TextFieldValue(value, TextRange(value.length))
    }
    val shown = if (field.text == value) field else TextFieldValue(value, TextRange(value.length))

    fun startEditing() {
        field = shown.copy(selection = TextRange(shown.text.length))
        editing = true
        showRequest++
    }
    LaunchedEffect(showRequest) {
        if (showRequest == 0) return@LaunchedEffect
        // 等输入连接建立、按键完全松开后再弹输入法
        withFrameNanos { }
        delay(KEYBOARD_DELAY_MS)
        shownAt = SystemClock.uptimeMillis()
        keyboard?.show()
    }
    val submit = {
        keyboard?.hide()
        editing = false
        onSubmit()
    }
    fun clear() {
        // 先把焦点放回输入框：清空后按钮会消失，焦点不能留在它上面
        runCatching { selfFocus.requestFocus() }
        field = TextFieldValue("")
        onValueChange("")
    }

    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier.weight(1f)
                .background(Palette.Surface, RoundedCornerShape(14.dp))
                .border(if (focused) 3.dp else 1.dp, if (focused) Palette.Moon else Palette.Line, RoundedCornerShape(14.dp)),
        ) {
            BasicTextField(
                value = shown,
                onValueChange = onChange@{ v ->
                    // 兜底：输入法刚弹出就冒出来的单个字符，多半是遥控器那一下按键被输入法当成了点击
                    val stray = SystemClock.uptimeMillis() - shownAt < STRAY_GUARD_MS &&
                        v.text.length == shown.text.length + 1 && v.text.startsWith(shown.text)
                    if (stray) return@onChange
                    field = v
                    if (v.text != value) onValueChange(v.text)
                },
                readOnly = !editing,
                singleLine = true,
                textStyle = (textStyle ?: MaterialTheme.typography.titleLarge).copy(color = Palette.Text),
                cursorBrush = SolidColor(Palette.Moon),
                keyboardOptions = KeyboardOptions(imeAction = imeAction, keyboardType = keyboardType, showKeyboardOnFocus = false),
                keyboardActions = KeyboardActions(onAny = { submit() }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)
                    .focusRequester(selfFocus)
                    .onFocusChanged {
                        focused = it.isFocused
                        if (!it.isFocused) {
                            editing = false
                            confirmDown = false
                        } else if (!editing && inputMode.inputMode == InputMode.Touch) {
                            // 触屏点进来：直接编辑（输入法由文本框自己弹出）
                            field = shown.copy(selection = TextRange(shown.text.length))
                            editing = true
                        }
                    }
                    .onPreviewKeyEvent { e ->
                        val confirm = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                        when {
                            // 按下只记一下（长按的重复按下也忽略），松开时才进入编辑、弹输入法
                            confirm && e.type == KeyEventType.KeyDown -> {
                                confirmDown = true
                                true
                            }
                            confirm && e.type == KeyEventType.KeyUp -> {
                                if (confirmDown) {
                                    confirmDown = false
                                    if (editing) showRequest++ else startEditing()
                                }
                                true
                            }
                            confirm -> true
                            // 不在编辑时：遥控器的删除键删最后一个字，清除键全部清空
                            !editing && e.type == KeyEventType.KeyDown && e.key == Key.Backspace && value.isNotEmpty() -> {
                                onValueChange(value.dropLast(1))
                                true
                            }
                            !editing && e.type == KeyEventType.KeyDown && e.key == Key.Clear && value.isNotEmpty() -> {
                                clear()
                                true
                            }
                            else -> {
                                val dir = when (e.key) {
                                    Key.DirectionUp -> FocusDirection.Up
                                    Key.DirectionDown -> FocusDirection.Down
                                    Key.DirectionLeft -> if (editing) null else FocusDirection.Left
                                    Key.DirectionRight -> if (editing) null else FocusDirection.Right
                                    else -> null
                                }
                                when {
                                    dir == null -> false
                                    e.type == KeyEventType.KeyDown -> {
                                        focusManager.moveFocus(dir)
                                        true
                                    }
                                    else -> true
                                }
                            }
                        }
                    }
                    .then(fieldModifier),
                decorationBox = { inner ->
                    if (value.isEmpty()) {
                        Text(placeholder, style = MaterialTheme.typography.titleMedium, color = Palette.TextDim, maxLines = 1)
                    }
                    inner()
                },
            )
        }
        if (clearable && value.isNotEmpty()) {
            PillButton("✕ 清空", onClick = { clear() })
        }
    }
}

/** 确认键松开到弹出输入法之间的间隔。 */
private const val KEYBOARD_DELAY_MS = 120L

/** 输入法弹出后这段时间内的单字输入视为误触，丢掉。 */
private const val STRAY_GUARD_MS = 300L
