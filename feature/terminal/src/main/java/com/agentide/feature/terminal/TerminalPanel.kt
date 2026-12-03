package com.agentide.feature.terminal

import android.content.ClipboardManager
import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import com.termux.view.TerminalView
import kotlin.math.abs

/**
 * The Editor's right terminal panel (v0.8.2): its OWN multi-tab
 * terminal, independent of the Terminal tab.
 *
 * A strip of tabs across the top (tap to switch, × to close,
 * + for a new shell); each tab is its own shell process, so the
 * panel can run something while the Terminal tab runs something
 * else. Tapping the terminal itself focuses it and opens the
 * keyboard. The root Column carries imePadding() (edge-to-edge
 * app — see [TerminalContent]).
 *
 * v0.23.8: the canvas is Termux's [TerminalView] (Xed's
 * terminal), hosted via AndroidView — the old ported VT
 * emulator + Compose Canvas + hidden text field are gone.
 * Typing, selection, scrolling and pinch zoom are the view's
 * own behaviour now; the extra-keys bar and the paste gate
 * still live in the ViewModel.
 */
@Composable
fun TerminalPanel(
    viewModel: PanelTerminalViewModel = hiltViewModel(),
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val tabs by viewModel.tabs.collectAsState()
    val activeTabId by viewModel.activeTabId.collectAsState()
    val activeTab by viewModel.activeTab.collectAsState()
    val activeSession by viewModel.activeSession.collectAsState()
    val fontSizeSp by viewModel.terminalFontSize.collectAsState()
    val pendingPaste by viewModel.pendingPaste.collectAsState()
    val tabError by viewModel.tabError.collectAsState()
    val keyModifiers by viewModel.keyModifiers.collectAsState()
    val keyOrder by viewModel.keyOrder.collectAsState()
    val context = LocalContext.current
    val density = LocalDensity.current

    // Px value of 1sp at the current density/font scale
    // (Compose Density has no scaledDensity — that's
    // android.util.DisplayMetrics).
    val spPx = density.density * density.fontScale

    // One Termux view client for this panel (v0.23.8): modifiers
    // come from the VM's key-bar state, pinch zoom persists the
    // font size, soft-keyboard Ctrl+V pastes through the gate.
    // Keyboard/clipboard go through lambdas so the client stays
    // unit-testable without Robolectric.
    val viewClient = remember {
        TermuxViewClient(
            scaledDensity = spPx,
            modifiers = { keyModifiers },
            onFontSizeChange = viewModel::setTerminalFontSize,
            onPasteText = { session, text -> viewModel.requestPasteForSession(session, text) },
            // v0.23.9: same fix as TerminalContent — the v0.23.8
            // same-frame showSoftInput was dropped by the
            // system, so the keyboard never opened in the
            // panel either. Posted, via the v0.23.5-proven
            // WindowInsetsControllerCompat path, IMM fallback.
            showKeyboard = { view ->
                view.post {
                    val activity = view.context.findActivity()
                    if (activity != null) {
                        WindowInsetsControllerCompat(activity.window, view)
                            .show(WindowInsetsCompat.Type.ime())
                    } else {
                        val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                        imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
                    }
                }
            },
            readClipboardText = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
            },
        )
    }

    Column(modifier = modifier.fillMaxSize().imePadding()) {
        // Tab strip: chips + new-tab button + panel close.
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(tabs, key = { it.id }) { tab ->
                    PanelTabChip(
                        tab = tab,
                        selected = tab.id == activeTabId,
                        onSelect = { viewModel.selectTab(tab.id) },
                        onClose = { viewModel.closeTab(tab.id) },
                    )
                }
            }
            IconButton(onClick = { viewModel.createTab() }) {
                Icon(Icons.Filled.Add, contentDescription = "New terminal")
            }
            if (onClose != null) {
                TextButton(onClick = onClose) { Text("✕") }
            }
        }
        tabError?.let { message ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { viewModel.clearTabError() }) { Text("Dismiss") }
            }
        }
        // An exited shell stays readable (frozen transcript) with
        // a Restart action — the tab is only removed with its ×.
        val tab = activeTab
        if (tab != null && !tab.isRunning) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${tab.label} exited.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { viewModel.restartActive() }) { Text("Restart") }
            }
        }
        // Phase 13: a pasted block that matched a dangerous-command
        // rule is held here until the user confirms it. Nothing is
        // sent to the shell while this dialog is open.
        pendingPaste?.let { pending ->
            AlertDialog(
                onDismissRequest = { viewModel.cancelPendingPaste() },
                title = { Text("Dangerous command pasted") },
                text = {
                    Text(
                        "This paste looks dangerous: ${pending.danger}.\n\n" +
                            pending.text.take(300) +
                            "\n\nSend it to the shell anyway?",
                    )
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.confirmPendingPaste() }) {
                        Text("Send anyway")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.cancelPendingPaste() }) {
                        Text("Cancel")
                    }
                },
            )
        }

        val active = activeSession
        if (active != null) {
            AndroidView(
                factory = { ctx ->
                    TerminalView(ctx, null).also { view ->
                        viewClient.terminalView = view
                        viewClient.resetScaleState()
                        view.setTerminalViewClient(viewClient)
                        val px = fontSizeSp * ctx.resources.displayMetrics.scaledDensity
                        view.setTextSize(px.toInt())
                        viewClient.setFontSizePx(px)
                        // The canvas is always black (v0.23.11):
                        // the view's background is transparent and
                        // the emulator's text is white, so in a
                        // light app theme the text vanished against
                        // the light surface showing through.
                        view.setBackgroundColor(android.graphics.Color.BLACK)
                        // Xed's pattern: focus once laid out,
                        // so a tap's keyboard show has a
                        // focused view to work with.
                        view.isFocusable = true
                        view.isFocusableInTouchMode = true
                        view.post { view.requestFocus() }
                    }
                },
                update = { view ->
                    // Detach the previous session's client refs
                    // when switching tabs, so a detached session's
                    // output doesn't redraw this view.
                    val prev = view.currentSession
                    if (prev != null && prev !== active) {
                        viewModel.clearAttachment(prev)
                    }
                    // Font size (sp → px): apply only when it
                    // actually moved, so a pinch gesture's float
                    // px isn't fought by the rounded sp value
                    // coming back from settings.
                    val targetPx = fontSizeSp * spPx
                    if (abs(targetPx - viewClient.currentPx) > 1f) {
                        view.setTextSize(targetPx.toInt())
                        viewClient.setFontSizePx(targetPx)
                    }
                    if (view.currentSession !== active) {
                        view.attachSession(active)
                    }
                    activeTabId?.let { viewModel.attachSession(it, view) }
                },
                onRelease = { view ->
                    view.currentSession?.let { viewModel.clearAttachment(it) }
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "No terminal open.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = { viewModel.createTab() }) { Text("New terminal") }
                }
            }
        }

        // Extra-keys bar (v0.8.3, moved below the canvas in
        // v0.8.4): same keys as the Terminal tab — Ctrl/Alt/Shift
        // toggles, Esc, Tab, Home/End, PgUp/PgDn, arrows — acting
        // on the active tab. It sits at the bottom, directly above
        // the soft keyboard when it is open (the root Column
        // carries imePadding).
        TerminalKeyBar(
            modifiers = keyModifiers,
            order = keyOrder,
            onKey = viewModel::pressExtraKey,
            onMove = viewModel::moveKey,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** One tab chip: label + close ×; selected chip uses the primary container. */
@Composable
private fun PanelTabChip(
    tab: PanelTabInfo,
    selected: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.clickable { onSelect() },
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                tab.label + if (!tab.isRunning) " (exited)" else "",
                style = MaterialTheme.typography.bodyMedium,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurface,
            )
            IconButton(onClick = onClose, modifier = Modifier.size(24.dp)) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Close ${tab.label}",
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}
