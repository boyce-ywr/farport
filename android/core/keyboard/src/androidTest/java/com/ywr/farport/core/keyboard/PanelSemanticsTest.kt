package com.ywr.farport.core.keyboard

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.font.FontFamily
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ywr.farport.core.base.Texts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 读屏（TalkBack）看到的面板：每个键一个节点，有可读描述、按钮角色、「点按」动作；面板有区域标签。
 * 这里不经过触摸，直接触发语义动作——和 TalkBack 双击做的是同一件事。
 */
@RunWith(AndroidJUnit4::class)
class PanelSemanticsTest {
    @get:Rule val rule = createComposeRule()

    private val log = ArrayList<String>()
    private val sink = object : KeySink {
        override fun text(text: String, chord: Chord) { log += "text:$text" + if (chord.ctrl) ":C" else "" }
        override fun key(fn: Fn, chord: Chord) { log += "key:$fn" }
        override fun newline() { log += "newline" }
        override fun newlineMode(index: Int) { log += "mode:$index" }
        override fun paste() { log += "paste" }
        override fun ime() { log += "ime" }
        override fun hide() { log += "hide" }
    }
    private val state = KeyboardState()
    private var options by mutableStateOf(
        PanelOptions(pasteEnabled = false, newlineMenu = listOf("Auto", "AI CLI", "Shell", "Off"), newlineSpoken = "continues the command"),
    )

    @Before fun setUp() {
        val res = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.resources
        Texts.source = Texts.fromResources(res)
        rule.setContent {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                KeyboardPanel(state, sink, KbColors.Dark, FontFamily.Monospace, options = options)
            }
        }
    }

    private fun text(id: Int, vararg args: Any) = Texts.get(id, *args)
    private fun click(description: String) = rule.onNodeWithContentDescription(description).performSemanticsAction(SemanticsActions.OnClick)

    @Test fun everyKeyIsAButtonWithADescription() {
        val keys = PanelKeys.all(0, false)
        val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val nodes = rule.onAllNodes(isButton).fetchSemanticsNodes()
        // 当前层的每个键 + 页码点
        assertEquals(keys.size + 1, nodes.size)
        for (n in nodes) {
            val d = n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("").orEmpty()
            assertTrue("empty description at ${n.boundsInRoot}", d.isNotBlank())
        }
        // 面板有区域标签
        rule.onNodeWithContentDescription(text(R.string.kb_a11y_panel)).assertExists()
        // 图标键说人话
        for (id in listOf(R.string.kb_a11y_left, R.string.kb_a11y_backspace, R.string.kb_a11y_enter, R.string.kb_a11y_ime, R.string.kb_a11y_hide, R.string.kb_a11y_shift)) {
            rule.onNodeWithContentDescription(text(id)).assertExists()
        }
    }

    @Test fun activatingAKeyTypesIt() {
        click("q")
        click("~")
        click(text(R.string.kb_a11y_space))
        click(text(R.string.kb_a11y_enter))
        click(text(R.string.kb_a11y_left))
        rule.runOnIdle { assertEquals(listOf("text:q", "text:~", "text: ", "key:Enter", "key:Left"), log) }
    }

    @Test fun hideKeyAsksTheHostToCollapseAndKeepsModifiers() {
        val ctrl = text(R.string.kb_a11y_ctrl)
        click(ctrl)
        click(text(R.string.kb_a11y_hide))
        rule.onNodeWithContentDescription(ctrl).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.kb_a11y_mod_armed)))
        rule.runOnIdle { assertEquals(listOf("hide"), log) }
    }

    @Test fun modifierAnnouncesItsStateAndAppliesToTheNextKey() {
        val ctrl = text(R.string.kb_a11y_ctrl)
        rule.onNodeWithContentDescription(ctrl).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.kb_a11y_mod_off)))
        click(ctrl)
        rule.onNodeWithContentDescription(ctrl).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.kb_a11y_mod_armed)))
        click("c")
        rule.onNodeWithContentDescription(ctrl).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.kb_a11y_mod_off)))
        rule.runOnIdle { assertEquals(listOf("text:c:C"), log) }
        // Shift：字母读成大写
        click(text(R.string.kb_a11y_shift))
        rule.onNodeWithContentDescription(text(R.string.kb_a11y_capital, "Q")).assertExists()
    }

    @Test fun disabledPasteIsAnnouncedAndDoesNothingUntilTheClipboardHasContent() {
        val paste = text(R.string.kb_a11y_paste)
        rule.onNodeWithContentDescription(paste).assertIsNotEnabled()
        rule.runOnIdle { options = PanelOptions(pasteEnabled = true) }
        rule.onNodeWithContentDescription(paste).assertIsEnabled()
        click(paste)
        rule.runOnIdle { assertEquals(listOf("paste"), log) }
    }

    @Test fun longPressChoicesAreCustomActions() {
        fun actions(description: String) = rule.onNodeWithContentDescription(description, substring = true).fetchSemanticsNode()
            .config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        // 长按备选
        val slash = actions("/")
        assertEquals(listOf("./", "../", "~/", "//").map { text(R.string.kb_a11y_insert, it) }, slash.map { it.label })
        rule.runOnIdle { slash[1].action() }
        // Newline 菜单；描述里带着现在会做什么
        val newline = actions(text(R.string.kb_a11y_newline))
        assertEquals(4, newline.size)
        rule.runOnIdle { newline[1].action() }
        rule.onNode(hasContentDescription("continues the command", substring = true)).assertExists()
        rule.runOnIdle { assertEquals(listOf("text:../", "mode:1"), log) }
    }

    @Test fun pageDotsFlipTheSymbolRow() {
        click(text(R.string.kb_a11y_strip_page, 1, 3))
        rule.onNodeWithContentDescription("#").assertExists()
        click(text(R.string.kb_a11y_strip_page, 2, 3))
        rule.onNodeWithContentDescription(text(R.string.kb_a11y_home)).assertExists()
        click(text(R.string.kb_a11y_strip_page, 3, 3))
        rule.onNodeWithContentDescription("~").assertExists()
    }
}
