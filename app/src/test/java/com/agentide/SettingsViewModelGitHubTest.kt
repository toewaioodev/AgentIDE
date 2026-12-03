package com.agentide

import android.app.Application
import android.net.Uri
import com.agentide.core.common.Result
import com.agentide.core.common.settings.AppSettings
import com.agentide.core.common.settings.AppTheme
import com.agentide.core.common.settings.PerformanceProfile
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.database.ProjectEntity
import com.agentide.core.security.SecureStorage
import com.agentide.core.security.SecureStorageKeys
import com.agentide.feature.git.DiffStats
import com.agentide.feature.git.GitBranch
import com.agentide.feature.git.GitCommit
import com.agentide.feature.git.GitService
import com.agentide.feature.git.GitStatus
import com.agentide.feature.workspace.ImportFilesResult
import com.agentide.feature.workspace.ProjectExport
import com.agentide.feature.workspace.ProjectManager
import com.agentide.feature.workspace.ProjectMoveResult
import com.agentide.runtime.manager.LinuxDistro
import com.agentide.runtime.manager.RuntimeManager
import com.agentide.runtime.manager.RuntimeState
import com.agentide.runtime.manager.RuntimeStatus
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Settings GitHub section regression (v0.25.1, Ko's crash report):
 * v0.25.0 called loadGitHubSettings() from `init` while the GitHub
 * StateFlows were declared AFTER the init block. On the device,
 * viewModelScope (Dispatchers.Main.immediate) runs the launched
 * coroutine synchronously until its first suspension — and
 * `settings.first()` on a StateFlow does not suspend — so the body
 * touched the not-yet-initialised flows and threw NPE on every
 * Settings open. The test uses UnconfinedTestDispatcher as Main
 * for exactly that reason: it runs the launch eagerly like
 * Main.immediate does, so the bug reproduces here instead of
 * hiding behind a StandardTestDispatcher that would schedule the
 * body after construction.
 */
class SettingsViewModelGitHubTest {

    private class FakeSettingsRepository(initial: AppSettings) : SettingsRepository {
        private val backing = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = backing
        override suspend fun update(transform: (AppSettings) -> AppSettings) {
            backing.value = transform(backing.value)
        }

        override suspend fun setTheme(theme: AppTheme) = update { it.copy(theme = theme) }
        override suspend fun setAutoSave(enabled: Boolean) = update { it.copy(autoSave = enabled) }
        override suspend fun setAutoSaveDelayMs(delayMs: Long) =
            update { it.copy(autoSaveDelayMs = delayMs) }

        override suspend fun setTerminalFontSize(size: Int) =
            update { it.copy(terminalFontSize = size) }

        override suspend fun setEditorFontSize(size: Int) = update { it.copy(editorFontSize = size) }
        override suspend fun setShowHiddenFiles(show: Boolean) =
            update { it.copy(showHiddenFiles = show) }

        override suspend fun setPerformanceProfile(profile: PerformanceProfile) =
            update { it.copy(performanceProfile = profile) }

        override suspend fun setCurrentProjectId(id: String?) =
            update { it.copy(currentProjectId = id) }

        override suspend fun setKeyBarOrder(order: List<String>) =
            update { it.copy(keyBarOrder = order) }

        override suspend fun setLinuxDistro(id: String) = update { it.copy(linuxDistro = id) }
        override suspend fun setGitHubUsername(username: String) =
            update { it.copy(githubUsername = username) }

        override suspend fun setGitUserName(name: String) = update { it.copy(gitUserName = name) }
        override suspend fun setGitUserEmail(email: String) =
            update { it.copy(gitUserEmail = email) }
    }

    private class FakeRuntimeManager : RuntimeManager {
        override val status = MutableStateFlow(
            RuntimeStatus(state = RuntimeState.NOT_INSTALLED),
        )

        override suspend fun checkPrerequisites(): Result<Unit> = TODO("not used")
        override suspend fun install(distro: LinuxDistro): Result<Unit> = TODO("not used")
        override suspend fun verifyHealth(): Result<Unit> = TODO("not used")
        override suspend fun toolPath(name: String): Result<String> = TODO("not used")
        override fun environment(): Map<String, String> = TODO("not used")
        override suspend fun reset(): Result<Unit> = TODO("not used")
    }

    private class FakeProjectManager : ProjectManager {
        override suspend fun createProject(name: String): Result<ProjectEntity> = TODO("not used")
        override suspend fun deleteProject(project: ProjectEntity): Result<Unit> = TODO("not used")
        override suspend fun moveAllProjectsTo(
            sourceRoot: File,
            targetRoot: File,
        ): Result<ProjectMoveResult> = TODO("not used")

        override suspend fun exportProjectZip(project: ProjectEntity): Result<ProjectExport> =
            TODO("not used")

        override suspend fun importFromSaf(treeUri: Uri, name: String): Result<ProjectEntity> =
            TODO("not used")

        override suspend fun importFiles(
            project: ProjectEntity,
            relativeDir: String,
            uris: List<Uri>,
        ): Result<ImportFilesResult> = TODO("not used")
    }

    private class FakeSecureStorage : SecureStorage {
        private val map = mutableMapOf<String, String>()
        fun seed(key: String, value: String) {
            map[key] = value
        }

        override suspend fun put(key: String, value: String) {
            map[key] = value
        }

        override suspend fun get(key: String): String? = map[key]
        override suspend fun remove(key: String) {
            map.remove(key)
        }

        override suspend fun contains(key: String): Boolean = map.containsKey(key)
    }

    private class FakeGitService : GitService {
        override suspend fun isRepository(projectRoot: String): Result<Boolean> = TODO("not used")
        override suspend fun init(projectRoot: String): Result<Unit> = TODO("not used")
        override suspend fun status(projectRoot: String): Result<GitStatus> = TODO("not used")
        override suspend fun stage(projectRoot: String, path: String): Result<Unit> =
            TODO("not used")

        override suspend fun stageAll(projectRoot: String): Result<Unit> = TODO("not used")
        override suspend fun unstage(projectRoot: String, path: String): Result<Unit> =
            TODO("not used")

        override suspend fun commit(projectRoot: String, message: String): Result<Unit> =
            TODO("not used")

        override suspend fun branches(projectRoot: String): Result<List<GitBranch>> =
            TODO("not used")

        override suspend fun checkout(projectRoot: String, branch: String): Result<Unit> =
            TODO("not used")

        override suspend fun createBranch(projectRoot: String, name: String): Result<Unit> =
            TODO("not used")

        override suspend fun log(projectRoot: String, limit: Int): Result<List<GitCommit>> =
            TODO("not used")

        override suspend fun diff(
            projectRoot: String,
            path: String,
            staged: Boolean,
        ): Result<String> = TODO("not used")

        override suspend fun diffNumstat(projectRoot: String): Result<DiffStats> =
            TODO("not used")

        override suspend fun restore(
            projectRoot: String,
            path: String,
            staged: Boolean,
        ): Result<Unit> = TODO("not used")

        override suspend fun pull(projectRoot: String): Result<String> = TODO("not used")
        override suspend fun push(projectRoot: String): Result<String> = TODO("not used")
        override suspend fun configureGitHubCredentials(
            username: String,
            token: String,
        ): Result<Unit> = TODO("not used")

        override suspend fun ensureGitIdentity(name: String, email: String): Result<Unit> =
            TODO("not used")
    }

    @Test
    fun `constructing the view model loads the stored github values`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val settings = FakeSettingsRepository(
                AppSettings(
                    githubUsername = "octocat",
                    gitUserName = "Ko Toe",
                    gitUserEmail = "ko@example.com",
                ),
            )
            val secure = FakeSecureStorage().apply {
                seed(SecureStorageKeys.GITHUB_PAT, "ghp_test_token")
            }
            // Application() is a concrete Context whose stub methods
            // throw — refreshInstallTimings() swallows that with
            // runCatching, so it is enough for construction here.
            val vm = SettingsViewModel(
                settings,
                FakeRuntimeManager(),
                FakeProjectManager(),
                secure,
                FakeGitService(),
                Application(),
            )
            advanceUntilIdle()
            assertEquals("octocat", vm.githubUsernameText.value)
            assertEquals("ghp_test_token", vm.githubTokenText.value)
            assertEquals("Ko Toe", vm.gitUserNameText.value)
            assertEquals("ko@example.com", vm.gitUserEmailText.value)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
