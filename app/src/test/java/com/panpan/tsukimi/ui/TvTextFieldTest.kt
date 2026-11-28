package com.panpan.tsukimi.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextRange
import com.panpan.tsukimi.ui.components.PillButton
import com.panpan.tsukimi.ui.components.TvTextField
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 电视输入框：光标在末尾、松开确认键才进入编辑、清空后焦点回到输入框。 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi", sdk = [35])
class TvTextFieldTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var text by mutableStateOf("葬送的芙莉莲")
    private val fieldFocus = FocusRequester()

    private fun setUp() {
        rule.setContent {
            Column {
                TvTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = "番剧名",
                    fieldModifier = Modifier.testTag("field").focusRequester(fieldFocus),
                )
                PillButton("下面的按钮", onClick = {})
            }
        }
        rule.runOnIdle { fieldFocus.requestFocus() }
        rule.waitForIdle()
    }

    private val field get() = rule.onNodeWithTag("field")

    private fun selection(): TextRange =
        field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]

    @Test
    fun cursorGoesToEndWhenEditing() {
        setUp()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
        assertEquals(TextRange(text.length), selection())
        // 外部改了内容（比如手机输入）：光标仍在末尾
        rule.runOnIdle { text = "青之箱" }
        rule.waitForIdle()
        assertEquals(TextRange(3), selection())
    }

    @Test
    fun editingStartsOnlyAfterRelease() {
        setUp()
        // 只按下不松开：还没进入编辑（不弹输入法，避免松开的那一下落到输入法上）
        rule.onRoot().performKeyInput { keyDown(Key.DirectionCenter) }
        rule.waitForIdle()
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.IsEditable, false))
        rule.onRoot().performKeyInput { keyUp(Key.DirectionCenter) }
        rule.waitForIdle()
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.IsEditable, true))
    }

    @Test
    fun clearButtonEmptiesAndKeepsFocus() {
        setUp()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        rule.waitForIdle()
        rule.onNode(hasText("✕ 清空") and isFocused()).assertExists()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
        assertEquals("", text)
        field.assertIsFocused()
        rule.onNode(hasText("✕ 清空")).assertDoesNotExist()
    }
}
