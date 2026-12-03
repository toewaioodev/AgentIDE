package com.agentide.feature.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the pinch-zoom math and the Ctrl+V intercept in
 * [TermuxViewClient] (v0.23.8). No Android view is involved: the
 * keyboard/clipboard are lambdas, and the session parameter is
 * null (a real TerminalSession cannot exist in JVM unit tests —
 * its constructor builds an android.os.Handler).
 */
class TermuxViewClientTest {

    private var modifiers = KeyModifiers()
    private var clipboardText: String? = null
    private val fontSizes = mutableListOf<Int>()
    private val pasted = mutableListOf<String>()

    private fun createClient() = TermuxViewClient(
        scaledDensity = 2.0f,
        modifiers = { modifiers },
        onFontSizeChange = { fontSizes += it },
        onPasteText = { _, text -> pasted += text },
        showKeyboard = {},
        readClipboardText = { clipboardText },
    )

    @Test
    fun `onScale grows the size by the gesture delta and persists sp`() {
        val client = createClient()
        client.setFontSizePx(28f) // 14sp at density 2
        assertEquals(42f, client.onScale(1.5f), 0.001f)
        assertEquals(listOf(21), fontSizes)
        // The view stores the returned px as its factor, so the
        // next factor is prevPx * gestureScale: 42 * 1.1 = 46.2.
        assertEquals(46.2f, client.onScale(46.2f), 0.001f)
        assertEquals(listOf(21, 23), fontSizes)
    }

    @Test
    fun `onScale clamps to 10-28sp`() {
        val client = createClient()
        client.setFontSizePx(28f)
        assertEquals(56f, client.onScale(10f), 0.001f)
        assertEquals(listOf(28), fontSizes)

        val small = createClient()
        small.setFontSizePx(28f)
        assertEquals(20f, small.onScale(0.01f), 0.001f)
        // Both clients share this test's fontSizes list: 28 from
        // the first client, 10 from the second.
        assertEquals(listOf(28, 10), fontSizes)
    }

    @Test
    fun `onScale with no prior size defaults to 14sp`() {
        val client = createClient()
        assertEquals(56f, client.onScale(2f), 0.001f)
        assertEquals(listOf(28), fontSizes)
    }

    @Test
    fun `resetScaleState makes the next gesture relative again`() {
        val client = createClient()
        client.setFontSizePx(28f)
        client.onScale(1.5f)
        client.resetScaleState()
        client.setFontSizePx(28f)
        // Without the reset the stored factor (42) would make a
        // 1.5 factor a shrink: 1.5 / 42 ≈ 0.036 → clamped to 10sp.
        assertEquals(42f, client.onScale(1.5f), 0.001f)
    }

    @Test
    fun `onCodePoint intercepts ctrl-v and returns true`() {
        val client = createClient()
        clipboardText = "echo hi"
        assertTrue(client.onCodePoint('v'.code, ctrlDown = true, session = null))
        assertTrue(client.onCodePoint('V'.code, ctrlDown = true, session = null))
        // No session in unit tests, so the paste callback (which
        // needs the session for the tab lookup) is skipped — the
        // intercept itself is what this test pins down.
        assertTrue(pasted.isEmpty())
    }

    @Test
    fun `onCodePoint ctrl-v with an empty clipboard still consumes the key`() {
        val client = createClient()
        clipboardText = ""
        assertTrue(client.onCodePoint('v'.code, ctrlDown = true, session = null))
        assertTrue(pasted.isEmpty())
    }

    @Test
    fun `onCodePoint passes other keys through to the view`() {
        val client = createClient()
        clipboardText = "echo hi"
        assertFalse(client.onCodePoint('c'.code, ctrlDown = true, session = null))
        assertFalse(client.onCodePoint('v'.code, ctrlDown = false, session = null))
        assertTrue(pasted.isEmpty())
    }

    @Test
    fun `readControlKey reflects the key-bar state`() {
        val client = createClient()
        assertFalse(client.readControlKey())
        modifiers = KeyModifiers(ctrl = true)
        assertTrue(client.readControlKey())
        assertFalse(client.readAltKey())
        modifiers = KeyModifiers(alt = true, shift = true)
        assertTrue(client.readAltKey())
        assertTrue(client.readShiftKey())
    }
}
