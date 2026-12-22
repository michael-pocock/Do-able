package com.michaelp.doable

import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.michaelp.doable.ui.detail.AddStepField
import com.michaelp.doable.ui.tasks.AddTaskBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The add fields stay empty after Done, even when the keyboard edits the word it just sent. */
@RunWith(AndroidJUnit4::class)
class AddFieldClearsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun taskBarStaysEmptyAfterLateKeyboardEdit() {
        val added = mutableListOf<String>()
        staysEmpty(added) { AddTaskBar(Color.Gray) { text, _ -> added += text } }
    }

    @Test
    fun stepFieldStaysEmptyAfterLateKeyboardEdit() {
        val added = mutableListOf<String>()
        staysEmpty(added) { AddStepField { added += it } }
    }

    private fun staysEmpty(added: List<String>, field: @Composable () -> Unit) {
        compose.setContent { field() }
        compose.onNode(hasSetTextAction()).performClick()
        compose.waitForIdle()

        val root: RootForTest? = compose.onNode(hasSetTextAction()).fetchSemanticsNode().root
        val view: View = (root as ViewRootForTest).view
        val keyboard = compose.runOnUiThread { view.onCreateInputConnection(EditorInfo()) }
        assertNotNull("The field has no keyboard connection", keyboard)

        compose.runOnUiThread { keyboard!!.commitText("milk ", 1) }
        compose.waitForIdle()
        assertEquals("milk ", fieldText())

        // Done, then the keyboard drops its trailing space before the next frame is drawn.
        compose.runOnUiThread {
            keyboard!!.performEditorAction(EditorInfo.IME_ACTION_DONE)
            keyboard.deleteSurroundingText(1, 0)
        }
        compose.waitForIdle()
        assertEquals(listOf("milk"), added)
        assertEquals("", fieldText())
    }

    private fun fieldText(): String? = compose.onNode(hasSetTextAction()).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.EditableText)?.text
}
