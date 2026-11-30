package dev.lattice.edge.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Test

/** :core mirrors Android constants (SensitivityGate); this pins them to android.jar values. */
class ImeConstantsTest {
    @Test fun constants_match_android() {
        assertEquals(InputType.TYPE_NULL, SensitivityGate.TYPE_NULL)
        assertEquals(InputType.TYPE_MASK_CLASS, SensitivityGate.TYPE_MASK_CLASS)
        assertEquals(InputType.TYPE_MASK_VARIATION, SensitivityGate.TYPE_MASK_VARIATION)
        assertEquals(InputType.TYPE_CLASS_TEXT, SensitivityGate.TYPE_CLASS_TEXT)
        assertEquals(InputType.TYPE_CLASS_NUMBER, SensitivityGate.TYPE_CLASS_NUMBER)
        assertEquals(InputType.TYPE_TEXT_VARIATION_PASSWORD, SensitivityGate.TYPE_TEXT_VARIATION_PASSWORD)
        assertEquals(InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, SensitivityGate.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        assertEquals(InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, SensitivityGate.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        assertEquals(InputType.TYPE_NUMBER_VARIATION_PASSWORD, SensitivityGate.TYPE_NUMBER_VARIATION_PASSWORD)
        assertEquals(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, SensitivityGate.IME_FLAG_NO_PERSONALIZED_LEARNING)
    }
}
