package dev.lattice.edge.screen

import dev.lattice.edge.ime.ImeAction
import dev.lattice.edge.ime.PromptBuilder
import dev.lattice.edge.ime.RefineRequest
import dev.lattice.edge.ime.RefineScope
import dev.lattice.edge.ime.Sensitivity
import dev.lattice.edge.router.RouteRequest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two pure rules that decide when a run gets the field block, and when it must not. */
class FieldContextRouteTest {
    private fun request(private: Boolean) = RouteRequest(history = emptyList(), private = private)

    private fun blocks(cloudAllowed: Boolean) = ScreenContextBlocks(
        nano = ScreenContextBlock.EMPTY,
        local = ScreenContextBlock("In the field now", 1),
        cloud = if (cloudAllowed) ScreenContextBlock("In the field now", 1) else ScreenContextBlock.EMPTY,
        cloudAllowed = cloudAllowed,
        source = ScreenSource.IME,
    )

    @Test fun a_cloud_run_takes_the_block_only_when_the_cloud_may_see_it() {
        assertNull(request(private = false).withFieldContext(blocks(cloudAllowed = false)).screen)
        assertNotNull(request(private = false).withFieldContext(blocks(cloudAllowed = true)).screen)
    }

    @Test fun an_on_device_run_takes_the_block_even_when_the_cloud_may_not() {
        assertNotNull(request(private = true).withFieldContext(blocks(cloudAllowed = false)).screen)
    }

    @Test fun no_block_leaves_the_request_alone() {
        assertNull(request(private = false).withFieldContext(null).screen)
    }

    private fun refine(
        input: String? = null,
        start: Int = -1,
        end: Int = -1,
        scope: RefineScope = RefineScope.AUTO,
    ) = RefineRequest(
        sensitivity = Sensitivity.NORMAL,
        spec = PromptBuilder.Spec(),
        action = ImeAction.MacroRun,
        selectionStart = start,
        selectionEnd = end,
        input = input,
        scope = scope,
    )

    @Test fun a_run_with_no_selection_and_the_auto_scope_rewrites_the_whole_field() {
        assertTrue(refine().rewritesWholeField())
        assertFalse(refine(start = 2, end = 5).rewritesWholeField())
        assertFalse(refine(input = "hi").rewritesWholeField())
        assertFalse(refine(scope = RefineScope.SENTENCE).rewritesWholeField())
    }
}
