package io.github.libreluoka.naruru.ui

import io.github.libreluoka.naruru.R
import io.github.libreluoka.naruru.scripts.ScriptTriggers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AddedTriggerLabelTest {
    @Test fun everyKnownTriggerHasItsOwnLabel() {
        assertEquals(R.string.script_start, addedTriggerLabel(ScriptTriggers.ON_START))
        assertEquals(R.string.script_unlock, addedTriggerLabel(ScriptTriggers.ON_UNLOCK))
        assertEquals(R.string.script_boot, addedTriggerLabel(ScriptTriggers.ON_BOOT))
        assertEquals(R.string.script_background, addedTriggerLabel(ScriptTriggers.BACKGROUND))
        assertNull(addedTriggerLabel("future"))
    }
}
