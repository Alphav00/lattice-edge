package dev.lattice.edge.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistNodesTest {
    private data class V(
        override val text: String? = null,
        override val contentDescription: String? = null,
        override val className: String? = null,
        override val idEntry: String? = null,
        override val inputType: Int = 0,
        override val visible: Boolean = true,
        override val focused: Boolean = false,
        override val sensitive: Boolean = false,
        override val children: List<AssistView> = emptyList(),
    ) : AssistView

    @Test fun flattensInOrderAndUsesDescriptionWhenNoText() {
        val tree = V(children = listOf(V(text = "Title"), V(contentDescription = "Send"), V(text = "  ")))
        assertEquals(listOf("Title", "Send"), AssistNodes.flatten(listOf(tree)).map { it.text })
    }

    @Test fun skipsHiddenSubtrees() {
        val tree = V(children = listOf(V(visible = false, children = listOf(V(text = "secret"))), V(text = "shown")))
        assertEquals(listOf("shown"), AssistNodes.flatten(listOf(tree)).map { it.text })
    }

    @Test fun marksPasswordAndSensitiveFields() {
        val nodes = AssistNodes.flatten(listOf(V(children = listOf(
            V(text = "hunter2", inputType = 0x81),
            V(text = "1234", inputType = 0x12),
            V(text = "note", inputType = 0x01, sensitive = true),
            V(text = "hello", inputType = 0x01),
        ))))
        assertTrue(nodes[0].password)
        assertTrue(nodes[1].password)
        assertTrue(nodes[2].sensitive)
        assertFalse(nodes[3].password || nodes[3].sensitive)
        assertTrue(nodes[3].editable)
    }

    @Test fun stopsAtNodeCap() {
        val tree = V(children = List(AssistNodes.MAX_NODES + 50) { V(text = "n$it") })
        assertEquals(AssistNodes.MAX_NODES, AssistNodes.flatten(listOf(tree)).size)
    }

    @Test fun stopsAtDepthCap() {
        var v: AssistView = V(text = "deep")
        repeat(AssistNodes.MAX_DEPTH + 5) { v = V(children = listOf(v)) }
        assertTrue(AssistNodes.flatten(listOf(v)).isEmpty())
    }

    @Test fun focusedPasswordFieldIsReported() {
        val tree = V(children = listOf(V(text = "x", inputType = 0xe1, focused = true)))
        assertTrue(AssistNodes.focusedField(listOf(tree))!!.password)
        assertNull(AssistNodes.focusedField(listOf(V(text = "plain"))))
    }

    @Test fun focusedSensitiveWebFieldIsReported() {
        val tree = V(children = listOf(V(text = "pw", inputType = 0, focused = true, sensitive = true)))
        assertTrue(AssistNodes.focusedField(listOf(tree))!!.password)
    }

    @Test fun focusWalkIsCapped() {
        val tree = V(children = List(AssistNodes.MAX_NODES * 5) { V(text = "n$it") } + V(text = "f", inputType = 1, focused = true))
        assertNull(AssistNodes.focusedField(listOf(tree)))
    }
}
