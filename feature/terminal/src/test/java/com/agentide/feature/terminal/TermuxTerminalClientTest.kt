package com.agentide.feature.terminal

import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import org.junit.Assert.assertEquals
import org.junit.Test
import sun.misc.Unsafe

/**
 * Regression test for the v0.23.9 crash: closing a terminal
 * session threw `StackOverflowError`. The constructor
 * parameter was named `onSessionFinished`, the same as the
 * [TerminalSessionClient.onSessionFinished] override, so the
 * call inside the override resolved to itself and recursed
 * forever. The parameter is now `onSessionFinishedCallback`;
 * this test fails with a stack overflow on the old code.
 *
 * A real TerminalSession cannot exist in JVM unit tests (its
 * constructor builds an android.os.Handler), so the tests
 * use a blank instance allocated without a constructor —
 * the client only forwards the session, it never reads it.
 */
class TermuxTerminalClientTest {

    /** A blank TerminalSession: no constructor, no Handler. */
    private fun blankSession(): TerminalSession {
        val field = Unsafe::class.java.getDeclaredField("theUnsafe")
            .apply { isAccessible = true }
        val unsafe = field.get(null) as Unsafe
        return unsafe.allocateInstance(TerminalSession::class.java) as TerminalSession
    }

    @Test
    fun `onSessionFinished forwards to the callback exactly once`() {
        var calls = 0
        val client: TerminalSessionClient = TermuxTerminalClient(
            onSessionFinishedCallback = { calls++ },
            copyToClipboard = {},
            readClipboardText = { null },
        )
        client.onSessionFinished(blankSession())
        assertEquals(1, calls)
    }

    @Test
    fun `onCopyTextToClipboard forwards the text`() {
        val copied = mutableListOf<String>()
        val client: TerminalSessionClient = TermuxTerminalClient(
            onSessionFinishedCallback = {},
            copyToClipboard = { copied += it },
            readClipboardText = { null },
        )
        client.onCopyTextToClipboard(blankSession(), "hello")
        assertEquals(listOf("hello"), copied)
    }

    @Test
    fun `onPasteTextFromClipboard with no session does nothing`() {
        var reads = 0
        val client: TerminalSessionClient = TermuxTerminalClient(
            onSessionFinishedCallback = {},
            copyToClipboard = {},
            readClipboardText = { reads++; "x" },
        )
        client.onPasteTextFromClipboard(null)
        assertEquals(0, reads)
    }
}
