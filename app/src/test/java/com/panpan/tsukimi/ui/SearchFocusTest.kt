package com.panpan.tsukimi.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.panpan.tsukimi.AppRoot
import com.panpan.tsukimi.TsukimiApp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * 遥控器焦点回归测试：只用方向键/确认键操作真实界面，检查焦点落在哪里。
 * 不依赖网络（搜索结果回不回来都不影响焦点断言）。
 *
 * 覆盖真机上出过的问题：输入框吞方向键、快捷入口/重置后焦点跳到「题材」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi", sdk = [35])
class SearchFocusTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun waitMs(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            rule.mainClock.advanceTimeBy(100)
            Thread.sleep(50)
            ShadowLooper.idleMainLooper()
        }
    }

    private fun key(k: Key, times: Int = 1) = repeat(times) {
        rule.onRoot().performKeyInput { pressKey(k) }
        waitMs(250)
    }

    private fun focusedWithText(text: String): SemanticsNodeInteraction =
        rule.onNode(hasText(text, substring = true) and isFocused(), useUnmergedTree = false)

    /** 打开搜索 Tab，焦点停在输入框。 */
    private fun openSearch() {
        val graph = ApplicationProvider.getApplicationContext<TsukimiApp>().graph
        rule.setContent { AppRoot(graph) }
        waitMs(1500)
        key(Key.DirectionRight, 3)
        waitMs(500)
        focusedWithText("搜索").assertExists()
        key(Key.DirectionDown)
    }

    @Test
    fun dpadLeavesTextField() {
        openSearch()
        // 输入框不在编辑状态：上下键直接移走焦点，不会被当成光标移动吞掉
        key(Key.DirectionDown)
        focusedWithText("年份").assertExists()
        key(Key.DirectionUp)
        key(Key.DirectionUp)
        focusedWithText("搜索").assertExists()
    }

    @Test
    fun presetMovesFocusToYear() {
        openSearch()
        key(Key.DirectionDown, 2)
        focusedWithText("本季新番").assertExists()
        key(Key.DirectionCenter)
        waitMs(800)
        // 快捷入口那一行会被结果替换：焦点应该落在「年份 · 今年」，而不是跳到「题材」
        focusedWithText("年份 ·").assertExists()
    }

    @Test
    fun resetKeepsFocus() {
        openSearch()
        key(Key.DirectionDown, 2)
        key(Key.DirectionCenter)
        waitMs(800)
        // 年份 → 季度 → 地区 → 类型 → 来源 → 题材 → 评分 → 排序 → 重置
        key(Key.DirectionRight, 8)
        focusedWithText("重置").assertExists()
        key(Key.DirectionCenter)
        waitMs(800)
        focusedWithText("重置").assertExists()
        rule.onNode(hasText("本季新番")).assertExists()
    }

    @Test
    fun filterPanelReturnsFocusToChip() {
        openSearch()
        key(Key.DirectionDown)
        key(Key.DirectionCenter)
        waitMs(500)
        // 面板：不限 → 今年；选中后面板关闭，焦点回到「年份」
        key(Key.DirectionDown)
        key(Key.DirectionCenter)
        waitMs(800)
        focusedWithText("年份 ·").assertExists()
    }
}
