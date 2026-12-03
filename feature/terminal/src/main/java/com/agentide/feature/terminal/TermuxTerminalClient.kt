package com.agentide.feature.terminal

import android.util.Log
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView

/**
 * The per-session Termux client (v0.23.8, Xed-Editor's terminal).
 *
 * One instance per shell, created by the session holders
 * ([PanelTerminalSessionsImpl] / [TabTerminalSessionsImpl]) when
 * the session is forked. It bridges the session and the view:
 *
 * - `onTextChanged` redraws the view currently showing this
 *   session ([attachedView], set by the UI on attach — the
 *   TerminalView does NOT invalidate itself).
 * - `onSessionFinished` reports the exit to the holder (which
 *   marks the tab exited, records it in Room and releases the
 *   keep-alive) — this replaces the old pollExit watcher.
 * - `onCopyTextToClipboard` copies the selected text via the
 *   system clipboard.
 * - `onPasteTextFromClipboard` (Termux's long-press Paste menu
 *   and hardware Ctrl+V) is where the dangerous-paste gate
 *   lives: [pasteGate], registered by the UI, checks the text
 *   first; only when no gate is registered does the client
 *   paste directly through the emulator (which strips escapes
 *   and turns newlines into carriage returns).
 *
 * v0.23.10: the Android services arrive as lambdas (like
 * [TermuxViewClient]) so this class stays unit-testable
 * without Robolectric. The exit callback is deliberately
 * named `onSessionFinishedCallback`, NOT `onSessionFinished`:
 * v0.23.8 named the constructor property the same as the
 * [TerminalSessionClient.onSessionFinished] override, so the
 * call inside the override resolved to ITSELF — infinite
 * recursion, `StackOverflowError`, the first time a session
 * closed on Ko's phone.
 */
class TermuxTerminalClient(
    /** Called once when the session's process exits. */
    private val onSessionFinishedCallback: (TerminalSession) -> Unit,
    /** Copies text to the system clipboard (long-press Copy). */
    private val copyToClipboard: (String) -> Unit,
    /** Current clipboard text, or null. */
    private val readClipboardText: () -> String?,
) : TerminalSessionClient {

    /** The view currently showing this session, if any. */
    @Volatile
    var attachedView: TerminalView? = null

    /**
     * Paste gate, registered by the UI for the session's tab.
     * Returns true when the paste was handled (pasted, or held
     * for confirmation); the client pastes directly only when
     * no gate is registered.
     */
    @Volatile
    var pasteGate: ((TerminalSession, String) -> Boolean)? = null

    override fun onTextChanged(changedSession: TerminalSession) {
        attachedView?.onScreenUpdated()
    }

    override fun onTitleChanged(changedSession: TerminalSession) = Unit

    override fun onSessionFinished(finishedSession: TerminalSession) {
        onSessionFinishedCallback(finishedSession)
    }

    override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
        copyToClipboard(text)
    }

    override fun onPasteTextFromClipboard(session: TerminalSession?) {
        val target = session ?: return
        val text = readClipboardText().orEmpty()
        if (text.isEmpty()) return
        if (pasteGate?.invoke(target, text) == true) return
        target.emulator?.paste(text)
    }

    override fun onBell(session: TerminalSession) = Unit

    override fun onColorsChanged(session: TerminalSession) = Unit

    override fun onTerminalCursorStateChange(state: Boolean) = Unit

    override fun getTerminalCursorStyle(): Int = TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK

    override fun logError(tag: String, message: String) {
        Log.e(tag, message)
    }

    override fun logWarn(tag: String, message: String) {
        Log.w(tag, message)
    }

    override fun logInfo(tag: String, message: String) {
        Log.i(tag, message)
    }

    override fun logDebug(tag: String, message: String) {
        Log.d(tag, message)
    }

    override fun logVerbose(tag: String, message: String) {
        Log.v(tag, message)
    }

    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
        Log.e(tag, message, e)
    }

    override fun logStackTrace(tag: String, e: Exception) {
        Log.e(tag, "Termux", e)
    }
}
