package com.yhchat.canary.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollAwareNavigationTest {
    private val state = ScrollAwareNavigationState()
    private val connection = state.nestedScrollConnection()

    private fun scroll(delta: Float) {
        assertEquals(Offset.Zero, connection.onPreScroll(Offset(0f, delta), NestedScrollSource.UserInput))
    }

    @Test fun hidesAndReturnsOnlyAfterCrossingTheThreshold() {
        scroll(-50f)
        scroll(-30f)
        assertTrue(state.isVisible)
        scroll(-1f)
        assertFalse(state.isVisible)
        scroll(45f)
        scroll(-1f)
        scroll(45f)
        assertFalse(state.isVisible)
        scroll(36f)
        assertTrue(state.isVisible)
    }

    @Test fun disablingAutoHideRestoresTheBarAndClearsPreviousScroll() {
        scroll(-100f)
        assertFalse(state.isVisible)
        state.updateAutoHideEnabled(false)
        scroll(-200f)
        assertTrue(state.isVisible)
        state.updateAutoHideEnabled(true)
        scroll(-20f)
        assertTrue(state.isVisible)
    }
}
