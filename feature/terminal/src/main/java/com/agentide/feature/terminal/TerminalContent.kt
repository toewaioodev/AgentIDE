package com.agentide.feature.terminal

import android.content.ClipboardManager
import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import com.termux.view.TerminalView
import kotlin.math.abs
import kotlinx.coroutines.launch

/**
 * The Terminal tab, Termux-style (v0.8.6).
 *
 * Before v0.8.6 there was a header above the canvas — a status
 * line plus Ctrl+C / Ctrl+Z / Restart / Keyboard buttons. Ko
 * asked for all of it gone ("terminal အပေါ် layout အကုန်ဖျက်လိုက်ပါ"): now the canvas fills
 * the whole screen, with only the extra-keys bar below it
 * (directly above the soft keyboard — the root Column carries
 * `imePadding`, and the bottom NavigationBar hides while the
 * keyboard is open, v0.8.5).
 *
 * Sessions live in a left drawer, like Termux: swipe from the
 * left edge (or the drawer opens on a left-edge drag) to see
 * the tabs, tap one to switch, × to close it, "New session"
 * to add one. An exited tab stays readable (frozen transcript)
 * with a Restart action in its drawer row. The tabs
 * themselves live in the app-scoped [TabTerminalSessions] —
 * they keep running while the user switches tabs or leaves
 * the screen.
 *
 * v0.23.10: the drawer's built-in swipe is OFF — its gesture
 * detector fired on two-finger drags too, so a pinch to zoom
 * opened the drawer instead of zooming (Ko's report). The
 * drawer now opens from a single-finger edge drag (see the
 * edge observer below, which never consumes anything, so the
 * terminal's pinch passes through untouched) or from the ☰
 * key in the extra-keys bar's empty slot. Closing is by
 * tapping the scrim or picking a session.
 *
 * v0.23.8: the canvas is Termux's [TerminalView] (Xed's
 * terminal), hosted via AndroidView — the old ported VT
 * emulator + Compose Canvas + hidden text field are gone.
 * Tapping the terminal focuses it and shows the keyboard
 * (the v0.4.1 fix, now via the view's real InputConnection);
 * Ctrl+C / Ctrl+Z are on the key bar (Ctrl then `c` / `z`).
 */
@Composable
fun TerminalContent(
    viewModel: TerminalViewModel = hiltViewModel(),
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
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    // Px value of 1sp at the current density/font scale
    // (Compose Density has no scaledDensity — that's
    // android.util.DisplayMetrics).
    val spPx = density.density * density.fontScale

    // One Termux view client for this tab (v0.23.8): modifiers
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
            // v0.23.9: the v0.23.8 swap called showSoftInput in
            // the same frame as requestFocus (onSingleTapUp) and
            // the system dropped it — the keyboard never opened
            // on Ko's phone, in this tab or the panel. The show
            // is posted so focus settles first, via the
            // WindowInsetsControllerCompat path that worked in
            // v0.23.5, with IMM as the fallback when there is no
            // Activity to take the controller from.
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

    // Edge observer (v0.23.10): opens the sessions drawer on a
    // SINGLE-finger drag that starts at the very left edge and
    // moves right. It never consumes anything — taps, the
    // terminal's scrolling and its two-finger pinch all pass
    // through to the view untouched. A second finger aborts
    // the observation immediately, so a pinch that happens to
    // start near the edge cannot open the drawer. This
    // replaces the drawer's built-in swipe (gesturesEnabled
    // below), which fired on two-finger drags and stole the
    // pinch — the terminal's pinch-zoom math itself was
    // verified against the real v0.118.3 view (its onScale
    // accumulates the factor, then stores the client's return
    // value as the new factor — exactly what TermuxViewClient
    // assumes), so the gesture never reaching the view was
    // the failure, not the math.
    val edgeSwipeModifier = Modifier.pointerInput(Unit) {
        val edgePx = with(density) { 32.dp.toPx() }
        val openThresholdPx = with(density) { 24.dp.toPx() }
        awaitPointerEventScope {
            while (true) {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (drawerState.currentValue != DrawerValue.Closed ||
                    down.position.x > edgePx
                ) {
                    continue
                }
                var totalDx = 0f
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.changes.size > 1) break
                    val change = event.changes.firstOrNull() ?: break
                    // pressed is false on lift AND on cancel, so
                    // a cancelled gesture cannot leak into the
                    // next gesture's movement (v0.23.10: the
                    // old changedToUpOrCanceled helper is gone
                    // in this Compose version).
                    if (!change.pressed) break
                    totalDx += change.position.x - change.previousPosition.x
                    if (totalDx >= openThresholdPx) {
                        scope.launch { drawerState.open() }
                        break
                    }
                }
            }
        }
    }

    // The drawer's built-in swipe is OFF (v0.23.10): it fired
    // on two-finger drags, so a pinch to zoom opened the
    // drawer instead of zooming. The edge observer above
    // replaces the open gesture; the ☰ key in the extra-keys
    // bar is the second way in. (v0.23.4 re-enabled the swipe
    // at Ko's request — this turns it off again for the same
    // reason v0.23.3 turned it off on the editor drawer: the
    // swipe fights the view's own gestures.)
    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = false,
        drawerContent = {
            ModalDrawerSheet {
                Text(
                    "Sessions",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
                tabError?.let { message ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { viewModel.clearTabError() }) {
                            Text("Dismiss")
                        }
                    }
                }
                LazyColumn(modifier = Modifier.weight(1f)) {
                    items(tabs, key = { it.id }) { tab ->
                        SessionDrawerRow(
                            tab = tab,
                            selected = tab.id == activeTabId,
                            onSelect = {
                                viewModel.selectTab(tab.id)
                                scope.launch { drawerState.close() }
                            },
                            onClose = { viewModel.closeTab(tab.id) },
                            onRestart = { viewModel.restartTab(tab.id) },
                        )
                    }
                }
                HorizontalDivider()
                Button(
                    onClick = {
                        viewModel.createTab()
                        scope.launch { drawerState.close() }
                    },
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Text("New session")
                }
            }
        },
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxSize().imePadding().then(edgeSwipeModifier)) {
            // Phase 13: a pasted block that matched a
            // dangerous-command rule is held here until the user
            // confirms it. Nothing is sent to the shell while
            // this dialog is open.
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
                            // the light surface showing through. The
                            // key bar is already always black; the
                            // canvas matches it in either theme.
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
                        // Detach the previous session's client
                        // refs when switching tabs, so a detached
                        // session's output doesn't redraw this view.
                        val prev = view.currentSession
                        if (prev != null && prev !== active) {
                            viewModel.clearAttachment(prev)
                        }
                        // Font size (sp → px): apply only when it
                        // actually moved, so a pinch gesture's
                        // float px isn't fought by the rounded sp
                        // value coming back from settings.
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
                // No session: either no tab exists yet, or the
                // active tab exited (its frozen transcript is
                // gone with it — the drawer row offers Restart).
                val tab = activeTab
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            if (tab != null) {
                                "${tab.label} exited."
                            } else {
                                "No terminal open."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (tab != null) {
                            Button(onClick = { viewModel.restartTab(tab.id) }) {
                                Text("Restart")
                            }
                        } else {
                            Button(onClick = { viewModel.createTab() }) {
                                Text("New session")
                            }
                        }
                    }
                }
            }

            // Extra-keys bar (v0.8.3, below the canvas since
            // v0.8.4): Ctrl/Alt/Shift toggles plus the keys a
            // soft keyboard does not have — Esc, Tab, Home/End,
            // PgUp/PgDn, arrows. It sits at the bottom, directly
            // above the soft keyboard when it is open.
            TerminalKeyBar(
                modifiers = keyModifiers,
                order = keyOrder,
                onKey = viewModel::pressExtraKey,
                onMove = viewModel::moveKey,
                onSessionsClick = { scope.launch { drawerState.open() } },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SessionDrawerRow(
    tab: TerminalTabInfo,
    selected: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    onRestart: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                tab.label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            if (!tab.isRunning) {
                Text(
                    "exited",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (!tab.isRunning) {
            TextButton(onClick = onRestart) { Text("Restart") }
        }
        IconButton(onClick = onClose) {
            Icon(Icons.Filled.Close, contentDescription = "Close ${tab.label}")
        }
    }
}
