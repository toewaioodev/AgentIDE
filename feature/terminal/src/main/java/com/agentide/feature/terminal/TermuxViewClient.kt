package com.agentide.feature.terminal

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

/** Terminal font size bounds (sp) — moved from the deleted TerminalCanvas (v0.23.5). */
internal const val TERMINAL_FONT_MIN_SP = 10
internal const val TERMINAL_FONT_MAX_SP = 28

/**
 * Walks ContextWrappers to the Activity, or null when there
 * is none (previews). Was in the deleted TerminalCanvas.kt;
 * v0.23.9 needs it again for the keyboard show.
 */
internal fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/**
 * The per-view Termux client (v0.23.8, Xed's terminal).
 *
 * One instance per TerminalView, created by the screen. It is
 * deliberately thin: typed input, selection, scrolling and
 * resizing are all the TerminalView's own behaviour — this
 * client only wires in AgentIDE's pieces:
 *
 * - Pinch zoom ([onScale]): the view hands us its accumulated
 *   scale factor (which starts at 1.0 and then holds whatever
 *   we last returned), so the new size is the current size
 *   times the factor's change since the last call, clamped to
 *   10–28sp and persisted in settings. (Xed clamped the
 *   factor itself to 11–45 and set it as the size — the first
 *   pinch always jumped to 11px.)
 * - Tap ([onSingleTapUp]): show the soft keyboard. The view
 *   itself requests focus first; the real `InputConnection`
 *   is what fixes the old "keyboard slow" complaint — no
 *   hidden text field any more. The show itself is posted
 *   by the screen's lambda (v0.23.9): showing in the same
 *   frame as the focus request is dropped by the system —
 *   the exact v0.23.5 lesson the v0.23.8 swap repeated.
 * - Modifier keys ([readControlKey] etc.): read live from the
 *   extra-keys bar state, so key-bar Ctrl + a typed letter
 *   works through the view's own code-point path.
 * - Soft-keyboard Ctrl+V ([onCodePoint]): paste, not the 0x16
 *   byte the view's default would write (readline swallows
 *   it — the old "can't paste"). The clipboard text goes
 *   through [onPasteText], i.e. the ViewModel's paste gate.
 *
 * Android services (keyboard, clipboard) arrive as lambdas so
 * this class stays unit-testable without Robolectric.
 */
class TermuxViewClient(
    /** Density for sp→px (LocalDensity in the composable). */
    private val scaledDensity: Float,
    /** Current key-bar modifiers (one-shot Ctrl/Alt/Shift). Read live on every key. */
    private val modifiers: () -> KeyModifiers,
    /** Persists a pinch-zoomed font size (sp) in settings. */
    private val onFontSizeChange: (Int) -> Unit,
    /** Soft-keyboard Ctrl+V: the pasted text goes through the ViewModel's gate. */
    private val onPasteText: (TerminalSession, String) -> Unit,
    /** Shows the soft keyboard for the view. */
    private val showKeyboard: (TerminalView) -> Unit,
    /** Current clipboard text, or null. */
    private val readClipboardText: () -> String?,
) : TerminalViewClient {

    /** The view this client serves — set by the AndroidView factory. */
    var terminalView: TerminalView? = null

    /** Font size in px currently applied to the view. */
    var currentPx: Float = 0f
        private set

    /** What the view's mScaleFactor holds (its initial value is 1.0). */
    private var lastScaleFactor: Float = 1f

    /** Call whenever the font size is set from outside (settings sync), so zoom stays relative. */
    fun setFontSizePx(px: Float) {
        currentPx = px
    }

    /** Call when a fresh view is created: its mScaleFactor starts at 1.0 again. */
    fun resetScaleState() {
        lastScaleFactor = 1f
        currentPx = 0f
    }

    override fun onScale(scale: Float): Float {
        val minPx = TERMINAL_FONT_MIN_SP * scaledDensity
        val maxPx = TERMINAL_FONT_MAX_SP * scaledDensity
        if (currentPx <= 0f) currentPx = 14f * scaledDensity
        val delta = if (lastScaleFactor != 0f) scale / lastScaleFactor else 1f
        val newPx = (currentPx * delta).coerceIn(minPx, maxPx)
        lastScaleFactor = newPx
        currentPx = newPx
        terminalView?.setTextSize(newPx.toInt())
        onFontSizeChange(
            (newPx / scaledDensity).toInt().coerceIn(TERMINAL_FONT_MIN_SP, TERMINAL_FONT_MAX_SP),
        )
        return newPx
    }

    override fun onSingleTapUp(e: MotionEvent) {
        val view = terminalView ?: return
        view.requestFocus()
        showKeyboard(view)
    }

    override fun shouldBackButtonBeMappedToEscape(): Boolean = false

    override fun shouldEnforceCharBasedInput(): Boolean = true

    override fun shouldUseCtrlSpaceWorkaround(): Boolean = true

    override fun isTerminalViewSelected(): Boolean = true

    override fun copyModeChanged(copyMode: Boolean) = Unit

    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean = false

    override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false

    override fun onLongPress(event: MotionEvent): Boolean = false

    override fun readControlKey(): Boolean = modifiers().ctrl

    override fun readAltKey(): Boolean = modifiers().alt

    override fun readShiftKey(): Boolean = modifiers().shift

    override fun readFnKey(): Boolean = false

    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean {
        if (ctrlDown && (codePoint == 'v'.code || codePoint == 'V'.code)) {
            val text = readClipboardText().orEmpty()
            if (text.isNotEmpty()) session?.let { onPasteText(it, text) }
            return true
        }
        return false
    }

    override fun onEmulatorSet() = Unit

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
