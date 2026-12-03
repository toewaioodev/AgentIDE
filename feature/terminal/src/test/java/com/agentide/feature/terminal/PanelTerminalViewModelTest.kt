package com.agentide.feature.terminal

import com.agentide.core.common.settings.AppSettings
import com.agentide.core.common.settings.AppTheme
import com.agentide.core.common.settings.PerformanceProfile
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.security.AuditLogger
import com.termux.terminal.TerminalSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FakePanelTerminalSessions : PanelTerminalSessions {
    val tabsFlow = MutableStateFlow<List<PanelTabInfo>>(emptyList())
    private var nextId = 0
    val createCalls = mutableListOf<String?>()
    val closeCalls = mutableListOf<String>()
    val sendInputCalls = mutableListOf<Pair<String, String>>()
    val sendBytesCalls = mutableListOf<Pair<String, ByteArray>>()
    val pasteCalls = mutableListOf<Pair<String, String>>()

    fun seed(vararg infos: PanelTabInfo) {
        tabsFlow.value = infos.toList()
        nextId = infos.size
    }

    override fun tabs(projectId: String?): StateFlow<List<PanelTabInfo>> = tabsFlow
    override fun session(tabId: String): TerminalSession? = null
    override fun sessionClient(tabId: String): TermuxTerminalClient? = null
    override fun tabIdForSession(session: TerminalSession): String? = null
    override fun clearAttachment(session: TerminalSession) = Unit

    override suspend fun createTab(projectId: String?): com.agentide.core.common.Result<PanelTabInfo> {
        createCalls += projectId
        nextId++
        val info = PanelTabInfo(id = "tab-$nextId", label = "Shell $nextId", isRunning = true)
        tabsFlow.value = tabsFlow.value + info
        return com.agentide.core.common.Result.Success(info)
    }

    override suspend fun closeTab(tabId: String) {
        closeCalls += tabId
        tabsFlow.value = tabsFlow.value.filter { it.id != tabId }
    }

    override fun sendInput(tabId: String, text: String) {
        sendInputCalls += tabId to text
    }

    override fun sendBytes(tabId: String, bytes: ByteArray) {
        sendBytesCalls += tabId to bytes
    }

    override fun paste(tabId: String, text: String) {
        pasteCalls += tabId to text
    }
}

class FakePanelSettingsRepository(initial: AppSettings = AppSettings()) : SettingsRepository {
    private val _settings = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = _settings
    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        _settings.value = transform(_settings.value)
    }
    override suspend fun setTheme(theme: AppTheme) = update { it.copy(theme = theme) }
    override suspend fun setAutoSave(enabled: Boolean) = update { it.copy(autoSave = enabled) }
    override suspend fun setAutoSaveDelayMs(delayMs: Long) = update { it.copy(autoSaveDelayMs = delayMs) }
    override suspend fun setTerminalFontSize(size: Int) = update { it.copy(terminalFontSize = size) }
    override suspend fun setEditorFontSize(size: Int) = update { it.copy(editorFontSize = size) }
    override suspend fun setShowHiddenFiles(show: Boolean) = update { it.copy(showHiddenFiles = show) }
    override suspend fun setPerformanceProfile(profile: PerformanceProfile) =
        update { it.copy(performanceProfile = profile) }
    override suspend fun setCurrentProjectId(id: String?) = update { it.copy(currentProjectId = id) }
    override suspend fun setKeyBarOrder(order: List<String>) = update { it.copy(keyBarOrder = order) }

    override suspend fun setLinuxDistro(id: String) = update { it.copy(linuxDistro = id) }
    override suspend fun setGitHubUsername(username: String) = update { it.copy(githubUsername = username) }
    override suspend fun setGitUserName(name: String) = update { it.copy(gitUserName = name) }
    override suspend fun setGitUserEmail(email: String) = update { it.copy(gitUserEmail = email) }
}

class FakePanelAuditLogger : AuditLogger {
    override fun log(action: String, target: String?, result: String?, detail: String?) = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
class PanelTerminalViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var sessions: FakePanelTerminalSessions
    private lateinit var settings: FakePanelSettingsRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        sessions = FakePanelTerminalSessions()
        settings = FakePanelSettingsRepository(AppSettings(currentProjectId = "p1"))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createVm() = PanelTerminalViewModel(settings, sessions, FakePanelAuditLogger())

    @Test
    fun `init creates a first tab when none exists`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        assertEquals(listOf("tab-1"), vm.tabs.value.map { it.id })
        assertEquals("tab-1", vm.activeTabId.value)
        assertEquals(listOf("p1"), sessions.createCalls)
    }

    @Test
    fun `createTab adds a tab and selects it`() = runTest(testDispatcher) {
        sessions.seed(PanelTabInfo("tab-1", "Shell 1", true))
        val vm = createVm()
        advanceUntilIdle()
        assertEquals("tab-1", vm.activeTabId.value)

        vm.createTab()
        advanceUntilIdle()
        assertEquals(listOf("tab-1", "tab-2"), vm.tabs.value.map { it.id })
        assertEquals("tab-2", vm.activeTabId.value)
    }

    @Test
    fun `closeTab removes it and selects a neighbour`() = runTest(testDispatcher) {
        sessions.seed(
            PanelTabInfo("tab-1", "Shell 1", true),
            PanelTabInfo("tab-2", "Shell 2", true),
        )
        val vm = createVm()
        advanceUntilIdle()
        vm.selectTab("tab-2")
        assertEquals("tab-2", vm.activeTabId.value)

        vm.closeTab("tab-2")
        advanceUntilIdle()
        assertEquals(listOf("tab-1"), vm.tabs.value.map { it.id })
        assertEquals("tab-1", vm.activeTabId.value)

        vm.closeTab("tab-1")
        advanceUntilIdle()
        assertTrue(vm.tabs.value.isEmpty())
        assertNull(vm.activeTabId.value)
    }

    @Test
    fun `dangerous paste is held and never sent`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.writeInput("rm -rf /")
        assertTrue(vm.pendingPaste.value != null)
        assertTrue(sessions.sendInputCalls.isEmpty())
        assertTrue(sessions.pasteCalls.isEmpty())
    }

    @Test
    fun `safe paste goes straight through the paste path`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.writeInput("echo hi")
        assertNull(vm.pendingPaste.value)
        assertEquals(listOf("tab-1" to "echo hi"), sessions.pasteCalls)
        assertTrue(sessions.sendInputCalls.isEmpty())
    }

    @Test
    fun `requestPaste holds dangerous text for the named tab`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        assertTrue(vm.requestPaste("tab-2", "rm -rf /"))
        assertEquals("tab-2", vm.pendingPaste.value?.tabId)
        assertTrue(sessions.pasteCalls.isEmpty())
        vm.confirmPendingPaste()
        assertEquals(listOf("tab-2" to "rm -rf /"), sessions.pasteCalls)
        assertNull(vm.pendingPaste.value)
    }

    @Test
    fun `setTerminalFontSize persists and clamps to 10-28sp`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()

        vm.setTerminalFontSize(20)
        advanceUntilIdle()
        assertEquals(20, vm.terminalFontSize.value)

        vm.setTerminalFontSize(5)
        advanceUntilIdle()
        assertEquals(10, vm.terminalFontSize.value)

        vm.setTerminalFontSize(99)
        advanceUntilIdle()
        assertEquals(28, vm.terminalFontSize.value)
    }

    @Test
    fun `confirmPendingPaste sends the held text`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.writeInput("rm -rf /")
        vm.confirmPendingPaste()
        assertEquals(listOf("tab-1" to "rm -rf /"), sessions.pasteCalls)
        assertNull(vm.pendingPaste.value)
    }

    @Test
    fun `sendControl bypasses the paste gate`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.sendControl("\u001B[A")
        assertEquals(listOf("tab-1" to "\u001B[A"), sessions.sendInputCalls)
    }

    @Test
    fun `restartActive closes the tab and opens a fresh one`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        assertEquals("tab-1", vm.activeTabId.value)

        vm.restartActive()
        advanceUntilIdle()
        assertEquals(listOf("tab-1"), sessions.closeCalls)
        assertEquals(listOf("tab-2"), vm.tabs.value.map { it.id })
        assertEquals("tab-2", vm.activeTabId.value)
    }

    @Test
    fun `pressExtraKey sends the arrow sequence to the active tab`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.pressExtraKey(ExtraKey.UP)
        assertEquals(listOf("tab-1" to "\u001B[A"), sessions.sendInputCalls)
        vm.pressExtraKey(ExtraKey.PGUP)
        assertEquals(listOf("tab-1" to "\u001B[5~"), sessions.sendInputCalls.drop(1))
    }
}
