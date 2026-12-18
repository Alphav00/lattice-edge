package dev.lattice.edge.overlay

import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import dev.lattice.edge.screen.FormFill
import dev.lattice.edge.screen.SkipReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** HexCore acts: reading a form from the accessibility tree (Robolectric nodes, no real app). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FormFieldReadTest {
    private fun node(text: String? = null, editable: Boolean = false, hint: String? = null, password: Boolean = false, input: Int = 0) =
        AccessibilityNodeInfo.obtain().apply {
            isVisibleToUser = true
            this.text = text
            isEditable = editable
            hintText = hint
            isPassword = password
            inputType = input
        }

    @Test fun fields_are_labelled_from_the_tree_and_secret_fields_are_never_read_or_planned() {
        val root = node()
        val nameLabel = node(text = "Full name")
        val name = node(editable = true)
        val email = node(editable = true, hint = "Email", input = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val pass = node(text = "hunter2", editable = true, hint = "Password", password = true)
        val city = node(text = "Graz", editable = true, hint = "City")
        listOf(nameLabel, name, email, pass, city).forEach { shadowOf(root).addChild(it) }

        val (fields, nodes) = readFormFields(root)
        assertEquals(listOf("Full name", "Email", "Password", "City"), fields.map { it.label })
        assertEquals(4, nodes.size)
        // The password's text is never copied: it is only marked as filled.
        assertEquals("•", fields[2].current)
        assertTrue(FormFill.isProtected(fields[2]))
        assertEquals("Graz", fields[3].current)

        val plan = FormFill.plan(fields, mapOf(1 to "Chi", 2 to "chi@example.com", 3 to "x", 4 to "Wien"))
        assertEquals(listOf(1, 2), plan.steps.map { it.field.index })
        assertEquals(SkipReason.PROTECTED, plan.skipped.single { it.first.index == 3 }.second)
        assertEquals(SkipReason.ALREADY_FILLED, plan.skipped.single { it.first.index == 4 }.second)
    }
}
