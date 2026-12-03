package com.agentide.feature.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.agentide.core.common.Result
import com.agentide.core.database.TerminalSessionDao
import com.agentide.core.database.TerminalSessionEntity
import com.agentide.runtime.manager.RuntimeServiceController
import com.termux.terminal.TerminalSession
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One tab in the Editor's right terminal panel. */
data class PanelTabInfo(
    val id: String,
    val label: String,
    val isRunning: Boolean,
)

/**
 * The Editor panel's own terminals (v0.8.2) — deliberately
 * INDEPENDENT of the Terminal tab's shared session.
 *
 * In v0.8.0 the panel and the tab showed the same shell (one
 * shell per project). Ko asked for the opposite: the panel is
 * its own terminal, and it should hold MORE than one tab, so he
 * can run something in the panel while the tab runs something
 * else. Each tab is its own shell process; tabs are created
 * with "+" and closed with the chip's ×, and they keep running
 * while the user switches tabs (the sessions live in this
 * app-scoped holder, not in any ViewModel).
 *
 * v0.23.8: the sessions are Termux [TerminalSession]s (Xed's
 * terminal) instead of the deleted AgentIDE PTY layer. The tab
 * id is a UUID — Termux sessions carry no id of their own.
 * Exit detection is the session client's `onSessionFinished`
 * callback (no more pollExit watcher), and closing a tab kills
 * the shell's whole process group (the forkpty child is a
 * session leader, so a negative-pid kill reaches the guest
 * processes too — `finishIfRunning` alone only SIGKILLs the
 * shell).
 *
 * The fake-friendly interface exists so [PanelTerminalViewModel]
 * can be unit-tested without forking a real shell.
 */
interface PanelTerminalSessions {
    /** Tabs for the project, in creation order. */
    fun tabs(projectId: String?): StateFlow<List<PanelTabInfo>>

    /** The live (or exited, still readable) session for a tab, or null. */
    fun session(tabId: String): TerminalSession?

    /** The per-session Termux client (view attach + paste gate). */
    fun sessionClient(tabId: String): TermuxTerminalClient?

    /** The tab a session belongs to, if any. */
    fun tabIdForSession(session: TerminalSession): String?

    /** Clears a session's view attachment (view switched away / released). */
    fun clearAttachment(session: TerminalSession)

    /** Forks a new shell for the project and appends it as a tab. */
    suspend fun createTab(projectId: String?): Result<PanelTabInfo>

    /** Kills the tab's shell and removes the tab. */
    suspend fun closeTab(tabId: String)

    /** Writes text to the tab's shell (control sequences; paste uses [paste]). */
    fun sendInput(tabId: String, text: String)

    /** Writes raw bytes (Ctrl+C / Ctrl+Z) to the tab's shell. */
    fun sendBytes(tabId: String, bytes: ByteArray)

    /** Pastes text through the emulator (newline + bracketed-paste handling). */
    fun paste(tabId: String, text: String)
}

@Singleton
class PanelTerminalSessionsImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val terminalSessionDao: TerminalSessionDao,
    private val keepAlive: RuntimeServiceController,
    private val shellSpec: ShellSpecResolver,
) : PanelTerminalSessions {

    private val mutex = Mutex()
    private data class Entry(val session: TerminalSession, val client: TermuxTerminalClient)
    private val sessions = mutableMapOf<String, Entry>()
    private val tabProjects = mutableMapOf<String, String?>()
    /** Tabs whose exit bookkeeping (Room + keep-alive) already ran — exactly once. */
    private val finishedIds = mutableSetOf<String>()
    private val counters = mutableMapOf<String?, Int>()
    private val tabsFlows = mutableMapOf<String?, MutableStateFlow<List<PanelTabInfo>>>()
    private val watcherScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun tabs(projectId: String?): StateFlow<List<PanelTabInfo>> =
        synchronized(tabsFlows) {
            tabsFlows.getOrPut(projectId) { MutableStateFlow(emptyList()) }
        }.asStateFlow()

    override fun session(tabId: String): TerminalSession? =
        synchronized(sessions) { sessions[tabId]?.session }

    override fun sessionClient(tabId: String): TermuxTerminalClient? =
        synchronized(sessions) { sessions[tabId]?.client }

    override fun tabIdForSession(session: TerminalSession): String? =
        synchronized(sessions) {
            sessions.entries.firstOrNull { it.value.session === session }?.key
        }

    override fun clearAttachment(session: TerminalSession) {
        val client = synchronized(sessions) {
            sessions.values.firstOrNull { it.session === session }?.client
        } ?: return
        client.attachedView = null
        client.pasteGate = null
    }

    override suspend fun createTab(projectId: String?): Result<PanelTabInfo> = mutex.withLock {
        val number = (counters[projectId] ?: 0) + 1
        counters[projectId] = number
        val label = "Shell $number"
        val spec = shellSpec.resolve(projectId)
        val tabId = UUID.randomUUID().toString()
        // The fork itself happens lazily, when a TerminalView
        // first sizes the session — construction cannot fail.
        val client = TermuxTerminalClient(
            onSessionFinishedCallback = { finished -> markFinished(tabId, finished) },
            copyToClipboard = { text ->
                val clipboard =
                    context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("Terminal", text))
            },
            readClipboardText = {
                val clipboard =
                    context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
            },
        )
        val session = TermuxSessionFactory.create(spec, client)
        synchronized(sessions) { sessions[tabId] = Entry(session, client) }
        synchronized(tabProjects) { tabProjects[tabId] = projectId }
        val info = PanelTabInfo(id = tabId, label = label, isRunning = true)
        updateTabs(projectId) { it + info }
        recordStarted(tabId, projectId, spec.workingDirectory, spec.shell, label)
        keepAlive.acquire()
        Result.Success(info)
    }

    override suspend fun closeTab(tabId: String) {
        val entry = mutex.withLock {
            val projectId = synchronized(tabProjects) { tabProjects[tabId] }
            updateTabs(projectId) { list -> list.filter { it.id != tabId } }
            synchronized(sessions) { sessions.remove(tabId) }
        }
        val session = entry?.session ?: return
        val pid = session.pid
        if (pid > 0) {
            // Kill the whole process group, not just the shell:
            // the forkpty child is a session leader, so a
            // negative-pid kill reaches the guest processes too.
            // finishIfRunning alone only SIGKILLs the shell
            // (proot), which would orphan its guests.
            runCatching {
                android.system.Os.kill(-pid, android.system.OsConstants.SIGKILL)
            }
            session.finishIfRunning()
            // The waiter's onSessionFinished runs markFinished.
        } else {
            // Never started (pid 0 — no view ever attached) or
            // already finished (pid -1): the waiter never fires
            // (again), so do the bookkeeping here. Guarded to
            // run exactly once.
            markFinished(tabId, session)
        }
    }

    override fun sendInput(tabId: String, text: String) {
        synchronized(sessions) { sessions[tabId]?.session }?.write(text)
    }

    override fun sendBytes(tabId: String, bytes: ByteArray) {
        synchronized(sessions) { sessions[tabId]?.session }?.write(bytes, 0, bytes.size)
    }

    override fun paste(tabId: String, text: String) {
        synchronized(sessions) { sessions[tabId]?.session }?.emulator?.paste(text)
    }

    private fun updateTabs(projectId: String?, transform: (List<PanelTabInfo>) -> List<PanelTabInfo>) {
        synchronized(tabsFlows) {
            val flow = tabsFlows.getOrPut(projectId) { MutableStateFlow(emptyList()) }
            flow.value = transform(flow.value)
        }
    }

    private fun recordStarted(
        tabId: String,
        projectId: String?,
        workingDirectory: String,
        shell: String,
        label: String,
    ) {
        val now = System.currentTimeMillis()
        watcherScope.launch {
            runCatching {
                terminalSessionDao.upsert(
                    TerminalSessionEntity(
                        id = tabId,
                        projectId = projectId,
                        title = label,
                        workingDirectory = workingDirectory,
                        shell = shell,
                        createdAtMs = now,
                        lastActivityAtMs = now,
                        state = "running",
                        scrollbackFile = null,
                    ),
                )
            }
        }
    }

    /**
     * Exit bookkeeping (v0.23.8): the tab stays in the list,
     * marked exited, so the user can still read the frozen
     * transcript and restart it — unless closeTab already
     * removed it. Runs exactly once per tab (the waiter and
     * closeTab can both reach here).
     */
    private fun markFinished(tabId: String, session: TerminalSession) {
        val first = synchronized(finishedIds) { finishedIds.add(tabId) }
        if (!first) return
        val projectId = synchronized(tabProjects) { tabProjects.remove(tabId) }
        updateTabs(projectId) { list ->
            list.map { if (it.id == tabId) it.copy(isRunning = false) else it }
        }
        watcherScope.launch {
            runCatching {
                terminalSessionDao.markExited(tabId, "exited", session.exitStatus)
            }
        }
        keepAlive.release()
    }
}
