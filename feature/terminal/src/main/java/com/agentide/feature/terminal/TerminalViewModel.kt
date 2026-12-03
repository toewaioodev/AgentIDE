package com.agentide.feature.terminal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentide.core.common.Result
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.security.AuditLogger
import com.agentide.core.security.DangerousCommandChecker
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A pasted block held for dangerous-command confirmation (Phase 13). */
data class PendingPaste(val text: String, val danger: String, val tabId: String?)

/**
 * The Terminal tab as a Termux-style multi-tab terminal (v0.8.6).
 *
 * Before v0.8.6 the tab held ONE shared shell per project and a
 * header (status line + Ctrl+C / Ctrl+Z / Restart / Keyboard
 * buttons) above the canvas. Ko asked for Termux instead: the
 * whole top layout is gone — the canvas fills the screen with
 * only the extra-keys bar below it — and a left drawer (swipe
 * from the left edge) lists the tabs, where new ones are added.
 *
 * Each tab is its own shell process, created with "New session"
 * and closed with the row's ×, so the tab can run several
 * things at once. The tabs themselves live in the app-scoped
 * [TabTerminalSessions] — this ViewModel only owns the UI state
 * (which tab is active, the paste gate, the font size). A `cd`
 * in a tab never affects the Editor's panel, and vice versa —
 * the panel has its own [PanelTerminalSessions].
 *
 * The transcript lives in the emulator's memory only, so an
 * interrupted session's scrollback does not survive a killed app.
 */
@HiltViewModel
class TerminalViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val tabSessions: TabTerminalSessions,
    private val auditLogger: AuditLogger,
) : ViewModel() {

    /** Terminal font size (sp) from settings; the screen converts it to pixels. */
    val terminalFontSize: StateFlow<Int> = settingsRepository.settings
        .map { it.terminalFontSize }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 14)

    /** Pinch zoom (v0.23.5): persists the terminal font size, 10–28sp. */
    fun setTerminalFontSize(size: Int) {
        viewModelScope.launch {
            settingsRepository.setTerminalFontSize(
                size.coerceIn(TERMINAL_FONT_MIN_SP, TERMINAL_FONT_MAX_SP),
            )
        }
    }

    private val projectIdFlow = MutableStateFlow<String?>(null)

    /** Tabs for the current project, in creation order. */
    val tabs: StateFlow<List<TerminalTabInfo>> = projectIdFlow
        .flatMapLatest { tabSessions.tabs(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _activeTabId = MutableStateFlow<String?>(null)
    val activeTabId: StateFlow<String?> = _activeTabId.asStateFlow()

    /** The active tab's info, or null when there is no tab. */
    val activeTab: StateFlow<TerminalTabInfo?> = combine(tabs, _activeTabId) { list, id ->
        list.firstOrNull { it.id == id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The active tab's session (kept even after exit, so the frozen transcript stays readable). */
    val activeSession: StateFlow<TerminalSession?> = combine(tabs, _activeTabId) { _, id ->
        id?.let { tabSessions.session(it) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _pendingPaste = MutableStateFlow<PendingPaste?>(null)
    /** A pasted block that matched a dangerous-command rule, awaiting confirmation. */
    val pendingPaste: StateFlow<PendingPaste?> = _pendingPaste.asStateFlow()

    private val _tabError = MutableStateFlow<String?>(null)

    /** Extra-keys bar state (v0.8.3): one-shot Ctrl/Alt/Shift toggles, shared by all tabs. */
    private val extraKeys = ExtraKeysState()
    val keyModifiers: StateFlow<KeyModifiers> = extraKeys.modifiers

    /** Extra-keys bar chip order (v0.8.5): draggable, persisted in settings. */
    val keyOrder: StateFlow<List<ExtraKey>> = extraKeys.order

    /**
     * Moves a key-bar chip and persists the new order. The
     * settings collector below re-emits the same order, so the
     * panel's bar updates too.
     */
    fun moveKey(from: Int, to: Int) {
        if (!extraKeys.move(from, to)) return
        viewModelScope.launch {
            settingsRepository.setKeyBarOrder(extraKeys.order.value.map { it.name })
        }
    }

    /** Why the last tab creation failed, or null. */
    val tabError: StateFlow<String?> = _tabError.asStateFlow()

    private var currentProjectId: String? = null
    private var isCreating = false

    init {
        // Syncs the key-bar order from settings (v0.8.5): a drag
        // in either terminal persists the order, and both bars
        // follow it. setOrder is a no-op when nothing changed.
        viewModelScope.launch {
            settingsRepository.settings
                .map { ExtraKeysState.normalizeOrder(it.keyBarOrder) }
                .distinctUntilChanged()
                .collect { extraKeys.setOrder(it) }
        }
        viewModelScope.launch {
            val projectId = settingsRepository.settings.first().currentProjectId
            currentProjectId = projectId
            projectIdFlow.value = projectId
            if (tabSessions.tabs(projectId).value.isEmpty()) {
                createTabInternal()
            } else {
                _activeTabId.value = tabSessions.tabs(projectId).value.firstOrNull()?.id
            }
        }
    }

    /** Opens a new tab (no-op while one is already being created). */
    fun createTab() {
        viewModelScope.launch { createTabInternal() }
    }

    private suspend fun createTabInternal() {
        if (isCreating) return
        isCreating = true
        try {
            when (val result = tabSessions.createTab(currentProjectId)) {
                is Result.Failure -> {
                    _tabError.value = "Could not start a terminal: ${result.error.message}"
                }
                is Result.Success -> {
                    _activeTabId.value = result.value.id
                }
            }
        } finally {
            isCreating = false
        }
    }

    /** Closes a tab; if it was active, the first remaining tab becomes active. */
    fun closeTab(tabId: String) {
        viewModelScope.launch { closeTabInternal(tabId) }
    }

    private suspend fun closeTabInternal(tabId: String) {
        tabSessions.closeTab(tabId)
        if (_activeTabId.value == tabId) {
            _activeTabId.value = tabs.value.firstOrNull { it.id != tabId }?.id
        }
    }

    /** Switches to a tab. */
    fun selectTab(tabId: String) {
        _activeTabId.value = tabId
    }

    /** Kills a tab's shell and opens a fresh tab in its place (used for exited tabs). */
    fun restartTab(tabId: String) {
        viewModelScope.launch {
            closeTabInternal(tabId)
            createTabInternal()
        }
    }

    /**
     * Wires a Termux session to the view showing it (v0.23.8):
     * the session client redraws that view on output and routes
     * its pastes through the gate ([requestPasteForSession]).
     * Called by the screen when it attaches a session.
     */
    fun attachSession(tabId: String, view: TerminalView) {
        val client = tabSessions.sessionClient(tabId) ?: return
        client.attachedView = view
        client.pasteGate = { session, text -> requestPasteForSession(session, text) }
    }

    /** Detaches a session from its view (tab switched away / view released). */
    fun clearAttachment(session: TerminalSession) {
        tabSessions.clearAttachment(session)
    }

    /**
     * Pastes text into a tab — the ONLY path for multi-character
     * input now (v0.23.8): typed input goes straight through
     * the TerminalView's own InputConnection, so the old
     * single-character + modifier branch is gone. A chunk that
     * matches a dangerous-command rule is held for confirmation
     * instead of going to the shell (Phase 13 gate).
     */
    fun writeInput(text: String) {
        val id = _activeTabId.value ?: return
        requestPaste(id, text)
    }

    /**
     * Paste gate (v0.23.8): called by the session client
     * (long-press Paste menu, hardware Ctrl+V) and the view
     * client (soft-keyboard Ctrl+V). Returns true when the
     * paste was handled — pasted, or held for confirmation —
     * so the caller never pastes it a second time.
     */
    fun requestPaste(tabId: String?, text: String): Boolean {
        val danger = DangerousCommandChecker.checkBlock(text)
        if (danger != null) {
            _pendingPaste.value = PendingPaste(text, danger, tabId)
            return true
        }
        if (tabId != null) tabSessions.paste(tabId, text)
        return true
    }

    /** [requestPaste] for a paste that arrives with its session instead of a tab id. */
    fun requestPasteForSession(session: TerminalSession, text: String): Boolean =
        requestPaste(tabSessions.tabIdForSession(session), text)

    /**
     * Control-key input (arrow keys, reset, …): short escape
     * sequences that must NOT go through the paste gate.
     */
    fun sendControl(text: String) {
        val id = _activeTabId.value ?: return
        tabSessions.sendInput(id, text)
    }

    /**
     * One tap on the extra-keys bar (v0.8.3). Modifier keys
     * (Ctrl/Alt/Shift) only toggle — they light up and apply to
     * the next key or typed character; every other key sends its
     * escape sequence at once, with pending modifiers folded in.
     */
    fun pressExtraKey(key: ExtraKey) {
        if (extraKeys.toggleModifier(key)) return
        val sequence = extraKeys.sequenceFor(key)
        if (sequence.isNotEmpty()) sendControl(sequence)
    }

    /** Ctrl+C: ETX through the PTY line discipline → SIGINT to the foreground process group. */
    fun sendInterrupt() {
        val id = _activeTabId.value ?: return
        tabSessions.sendBytes(id, byteArrayOf(0x03))
    }

    /** Ctrl+Z: SUB → SIGTSTP. */
    fun sendSuspend() {
        val id = _activeTabId.value ?: return
        tabSessions.sendBytes(id, byteArrayOf(0x1A))
    }

    /** User confirmed a flagged paste — send it, and audit the decision. */
    fun confirmPendingPaste() {
        val pending = _pendingPaste.value ?: return
        _pendingPaste.value = null
        auditLogger.log("terminal.paste.dangerous.confirmed", detail = pending.danger)
        val id = pending.tabId ?: return
        tabSessions.paste(id, pending.text)
    }

    /** User cancelled a flagged paste — drop it, and audit the decision. */
    fun cancelPendingPaste() {
        val pending = _pendingPaste.value ?: return
        _pendingPaste.value = null
        auditLogger.log("terminal.paste.dangerous.cancelled", detail = pending.danger)
    }

    /** Dismisses the tab-creation error line. */
    fun clearTabError() {
        _tabError.value = null
    }
}
