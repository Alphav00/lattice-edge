package dev.lattice.edge.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.ime.ChipSettings
import dev.lattice.edge.ime.KeyboardSettings
import dev.lattice.edge.ime.PromptResultMode
import dev.lattice.edge.ime.PromptSettings
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #476: Prompt and Chip editors seed from stored settings and Save only real edits. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1000dp-h4000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyboardDraftSaveTest {
    @get:Rule val rule = createComposeRule()

    @Test fun prompt_screen_renders_saved_settings_and_unchanged_save_is_a_noop() {
        val stored = PromptSettings(
            systemPrompt = "Stored prompt for tests.",
            includeField = false,
            pageContext = true,
            chatContext = true,
            useKeyboardDefaults = true,
            thinking = true,
            result = PromptResultMode.REPLACE,
        )
        val flow = MutableStateFlow<AppSettings?>(null)
        var saved: PromptSettings? = null
        var closed = 0
        rule.setContent {
            MaterialTheme {
                KeyboardPromptScreen(
                    settings = flow,
                    onSave = { saved = it },
                    onClose = { closed++ },
                )
            }
        }
        rule.onNodeWithText("Loading keyboard settings…").assertExists()
        rule.runOnIdle {
            flow.value = AppSettings(keyboardSettings = KeyboardSettings(prompt = stored))
        }
        rule.waitForIdle()
        rule.onNodeWithText("Loading keyboard settings…").assertDoesNotExist()
        rule.onNodeWithText(stored.systemPrompt).assertExists()
        rule.onNodeWithText(PROMPT_RUN_SCOPE).assertExists()
        rule.onNodeWithText("Save").performScrollTo().performClick()
        rule.waitForIdle()
        assertNull(saved)
        assertEquals(1, closed)
    }

    @Test fun prompt_screen_save_persists_an_edit() {
        val stored = PromptSettings(systemPrompt = "Old prompt for tests.")
        val flow = MutableStateFlow<AppSettings?>(null)
        var saved: PromptSettings? = null
        var closed = 0
        rule.setContent {
            MaterialTheme {
                KeyboardPromptScreen(
                    settings = flow,
                    onSave = { saved = it },
                    onClose = { closed++ },
                )
            }
        }
        rule.runOnIdle {
            flow.value = AppSettings(keyboardSettings = KeyboardSettings(prompt = stored))
        }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).performTextReplacement("Edited prompt for tests.")
        rule.onNodeWithText("Save").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("Edited prompt for tests.", saved?.systemPrompt)
        assertEquals(0, closed)
    }

    @Test fun chip_screen_renders_saved_settings_and_unchanged_save_is_a_noop() {
        val stored = ChipSettings(
            instruction = "Stored chip instruction for tests.",
            pageContext = true,
            chatContext = true,
        )
        val flow = MutableStateFlow<AppSettings?>(null)
        var saved: ChipSettings? = null
        var closed = 0
        rule.setContent {
            MaterialTheme {
                KeyboardChipScreen(
                    name = "Tighten",
                    settings = flow,
                    onSave = { saved = it },
                    onClose = { closed++ },
                )
            }
        }
        rule.onNodeWithText("Loading keyboard settings…").assertExists()
        rule.runOnIdle {
            flow.value = AppSettings(keyboardSettings = KeyboardSettings(chips = mapOf("Tighten" to stored)))
        }
        rule.waitForIdle()
        rule.onNodeWithText("Loading keyboard settings…").assertDoesNotExist()
        rule.onNodeWithText(stored.instruction).assertExists()
        rule.onNodeWithText("Save").performScrollTo().performClick()
        rule.waitForIdle()
        assertNull(saved)
        assertEquals(1, closed)
    }

    @Test fun chip_screen_save_persists_an_edit() {
        val stored = ChipSettings(instruction = "Old chip instruction for tests.")
        val flow = MutableStateFlow<AppSettings?>(null)
        var saved: ChipSettings? = null
        var closed = 0
        rule.setContent {
            MaterialTheme {
                KeyboardChipScreen(
                    name = "Tighten",
                    settings = flow,
                    onSave = { saved = it },
                    onClose = { closed++ },
                )
            }
        }
        rule.runOnIdle {
            flow.value = AppSettings(keyboardSettings = KeyboardSettings(chips = mapOf("Tighten" to stored)))
        }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).performTextReplacement("Edited chip instruction for tests.")
        rule.onNodeWithText("Save").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("Edited chip instruction for tests.", saved?.instruction)
        assertEquals(0, closed)
    }
}
