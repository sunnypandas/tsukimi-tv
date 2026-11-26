package com.panpan.tsukimi.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.panpan.tsukimi.ui.theme.Palette

/**
 * 遥控器友好的单行输入框。
 *
 * 焦点经过时只读（不建立输入连接，系统不会自动弹键盘），按确认键才进入编辑并弹出输入法；
 * 方向键直接移动焦点，键盘型遥控器、空鼠也不会被困在输入框里。触屏点进来直接编辑。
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
    onSubmit: () -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val inputMode = LocalInputModeManager.current
    LaunchedEffect(editing) {
        if (editing) {
            withFrameNanos { }
            keyboard?.show()
        }
    }
    val submit = {
        keyboard?.hide()
        editing = false
        onSubmit()
    }
    Box(
        modifier.background(Palette.Surface, RoundedCornerShape(14.dp))
            .border(if (focused) 3.dp else 1.dp, if (focused) Palette.Moon else Palette.Line, RoundedCornerShape(14.dp)),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            readOnly = !editing,
            singleLine = true,
            textStyle = (textStyle ?: MaterialTheme.typography.titleLarge).copy(color = Palette.Text),
            cursorBrush = SolidColor(Palette.Moon),
            keyboardOptions = KeyboardOptions(imeAction = imeAction, keyboardType = keyboardType, showKeyboardOnFocus = false),
            keyboardActions = KeyboardActions(onAny = { submit() }),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)
                .onFocusChanged {
                    focused = it.isFocused
                    editing = it.isFocused && (editing || inputMode.inputMode == InputMode.Touch)
                }
                .onPreviewKeyEvent { e ->
                    val confirm = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                    when {
                        confirm && e.type == KeyEventType.KeyDown -> {
                            if (editing) keyboard?.show() else editing = true
                            true
                        }
                        confirm -> true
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
}
