package com.agentide

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentide.core.common.Result
import com.agentide.core.common.settings.AppSettings
import com.agentide.core.common.settings.AppTheme
import com.agentide.core.common.settings.PerformanceProfile
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.common.storage.ProjectStorage
import com.agentide.core.security.SecureStorage
import com.agentide.core.security.SecureStorageKeys
import com.agentide.feature.git.GitService
import com.agentide.feature.workspace.ProjectManager
import com.agentide.runtime.manager.LinuxDistro
import com.agentide.runtime.manager.RuntimeManager
import com.agentide.runtime.manager.RuntimePaths
import com.agentide.runtime.manager.RuntimeStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Where projects live, as the Settings screen shows it. */
data class ProjectStorageInfo(
    val usePhoneStorage: Boolean,
    val phoneAccessGranted: Boolean,
    /** Absolute path of the projects root actually in effect. */
    val effectiveDir: String,
    /** Absolute path of the phone-storage root. */
    val phoneDir: String,
)

/**
 * Settings screen ViewModel (Phase 2). Every setter writes straight
 * through to the DataStore-backed [SettingsRepository], so a setting
 * persists across restarts as soon as the user changes it — there is
 * no separate "save" step and no in-memory-only state.
 *
 * Device-test fix (2026-11-29): the runtime install had no UI at
 * all — Settings only showed a hardcoded "NOT INSTALLED" line and
 * nothing called [RuntimeManager.install]. The runtime section now
 * shows the live status and an Install button.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val runtimeManager: RuntimeManager,
    private val projectManager: ProjectManager,
    private val secureStorage: SecureStorage,
    private val gitService: GitService,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppSettings(),
    )

    val runtimeStatus: StateFlow<RuntimeStatus> = runtimeManager.status.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = RuntimeStatus(state = com.agentide.runtime.manager.RuntimeState.NOT_INSTALLED),
    )

    private val runtimeErrorFlow = MutableStateFlow<String?>(null)
    val runtimeError: StateFlow<String?> = runtimeErrorFlow.asStateFlow()

    private val installingFlow = MutableStateFlow(false)
    val isInstallingRuntime: StateFlow<Boolean> = installingFlow.asStateFlow()

    /**
     * The last install's stage breakdown (v0.17.0): the content
     * of `<runtime>/logs/last-install-timings.txt`, or null when
     * no install has run yet on this build. Settings shows it
     * under the runtime card — one screenshot names the slow
     * stage. Refreshed on entry and after an install finishes.
     */
    private val lastInstallTimingsFlow = MutableStateFlow<String?>(null)
    val lastInstallTimings: StateFlow<String?> = lastInstallTimingsFlow.asStateFlow()

    /** Re-reads the last install's stage breakdown (call on entry and after an install). */
    fun refreshInstallTimings() {
        lastInstallTimingsFlow.value = runCatching {
            RuntimePaths.installTimingsFile(context)
                .takeIf { it.isFile }
                ?.readText()
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    // -- GitHub (v0.25.0, Ko) -----------------------------------------------
    //
    // Unlike every other setting on this screen, the GitHub fields
    // do NOT write through on every keystroke: the token must not
    // be re-saved to SecureStorage (and the credentials file
    // re-written) per character, and the git identity config needs
    // a discrete trigger. They live in editable state here and
    // persist only through saveGitHub().
    //
    // v0.25.1: these flows MUST be declared above `init` — init
    // calls loadGitHubSettings(), and on the device viewModelScope
    // (Dispatchers.Main.immediate) runs the launched coroutine
    // synchronously until its first suspension. `settings.first()`
    // on a StateFlow does not suspend, so the body touched these
    // flows before their initialisers had run and Settings crashed
    // with NPE on every open. Property initialisers run in
    // declaration order; a flow declared below init is null there.
    private val githubUsernameFlow = MutableStateFlow("")
    val githubUsernameText: StateFlow<String> = githubUsernameFlow.asStateFlow()
    private val githubTokenFlow = MutableStateFlow("")
    val githubTokenText: StateFlow<String> = githubTokenFlow.asStateFlow()
    private val gitUserNameFlow = MutableStateFlow("")
    val gitUserNameText: StateFlow<String> = gitUserNameFlow.asStateFlow()
    private val gitUserEmailFlow = MutableStateFlow("")
    val gitUserEmailText: StateFlow<String> = gitUserEmailFlow.asStateFlow()
    private val githubSavingFlow = MutableStateFlow(false)
    val githubSaving: StateFlow<Boolean> = githubSavingFlow.asStateFlow()
    private val githubSaveMessageFlow = MutableStateFlow<String?>(null)
    val githubSaveMessage: StateFlow<String?> = githubSaveMessageFlow.asStateFlow()

    init {
        refreshInstallTimings()
        loadGitHubSettings()
    }

    /** Loads the stored GitHub values into the editable fields (once, on entry). */
    private fun loadGitHubSettings() {
        viewModelScope.launch {
            val stored = settingsRepository.settings.first()
            githubUsernameFlow.value = stored.githubUsername
            gitUserNameFlow.value = stored.gitUserName
            gitUserEmailFlow.value = stored.gitUserEmail
            githubTokenFlow.value = runCatching { secureStorage.get(SecureStorageKeys.GITHUB_PAT) }
                .getOrNull().orEmpty()
        }
    }

    fun setGitHubUsername(text: String) { githubUsernameFlow.value = text }
    fun setGitHubToken(text: String) { githubTokenFlow.value = text }
    fun setGitUserName(text: String) { gitUserNameFlow.value = text }
    fun setGitUserEmail(text: String) { gitUserEmailFlow.value = text }

    /** Persists the GitHub fields and applies them to git. */
    fun saveGitHub() {
        if (githubSavingFlow.value) return
        viewModelScope.launch {
            githubSavingFlow.value = true
            githubSaveMessageFlow.value = null
            val username = githubUsernameFlow.value.trim()
            val token = githubTokenFlow.value.trim()
            val name = gitUserNameFlow.value.trim()
            val email = gitUserEmailFlow.value.trim()
            githubUsernameFlow.value = username
            githubTokenFlow.value = token
            gitUserNameFlow.value = name
            gitUserEmailFlow.value = email
            when (val saved = runCatching {
                settingsRepository.setGitHubUsername(username)
                settingsRepository.setGitUserName(name)
                settingsRepository.setGitUserEmail(email)
                if (token.isEmpty()) secureStorage.remove(SecureStorageKeys.GITHUB_PAT)
                else secureStorage.put(SecureStorageKeys.GITHUB_PAT, token)
            }.fold(
                onSuccess = { null as String? },
                onFailure = { it.message ?: "Could not save GitHub settings." },
            )) {
                null -> when (val configured = gitService.configureGitHubCredentials(username, token)) {
                    is Result.Failure -> githubSaveMessageFlow.value =
                        "Saved, but git credentials could not be configured: ${configured.error.message}"
                    is Result.Success -> when (val identity = gitService.ensureGitIdentity(name, email)) {
                        is Result.Failure -> githubSaveMessageFlow.value =
                            "Saved, but git identity could not be set: ${identity.error.message}"
                        is Result.Success -> githubSaveMessageFlow.value =
                            if (token.isEmpty()) "GitHub credentials cleared."
                            else "GitHub settings saved — push will use them."
                    }
                }
                else -> githubSaveMessageFlow.value = saved
            }
            githubSavingFlow.value = false
        }
    }

    fun clearGitHubMessage() {
        githubSaveMessageFlow.value = null
    }

    private val projectStorageInfoFlow = MutableStateFlow(
        ProjectStorageInfo(
            usePhoneStorage = false,
            phoneAccessGranted = false,
            effectiveDir = "",
            phoneDir = "",
        ),
    )
    val projectStorageInfo: StateFlow<ProjectStorageInfo> = projectStorageInfoFlow.asStateFlow()

    private val projectStorageMessageFlow = MutableStateFlow<String?>(null)
    val projectStorageMessage: StateFlow<String?> = projectStorageMessageFlow.asStateFlow()

    private val migratingProjectsFlow = MutableStateFlow(false)
    val isMigratingProjects: StateFlow<Boolean> = migratingProjectsFlow.asStateFlow()

    /** Re-reads where projects live (call on entry and on resume). */
    fun refreshProjectStorage() {
        projectStorageInfoFlow.value = ProjectStorageInfo(
            usePhoneStorage = ProjectStorage.usePhoneStorage(context),
            phoneAccessGranted = ProjectStorage.hasPhoneStorageAccess(),
            effectiveDir = ProjectStorage.projectsDir(context).absolutePath,
            phoneDir = ProjectStorage.phoneProjectsDir().absolutePath,
        )
    }

    /**
     * Called on resume: refresh, and if the user tapped "Allow
     * access" and granted it in system settings, run the pending
     * move to phone storage by itself.
     */
    fun onResume() {
        refreshProjectStorage()
        if (ProjectStorage.pendingPhoneMigration(context) &&
            ProjectStorage.hasPhoneStorageAccess()
        ) {
            ProjectStorage.setPendingPhoneMigration(context, false)
            moveProjectsToPhone()
        }
    }

    /** The user is going to the system All-files-access page; the move runs when they return. */
    fun setPendingPhoneStorageMigration() {
        ProjectStorage.setPendingPhoneMigration(context, true)
    }

    /** Moves every project to phone storage and flips the switch. */
    fun moveProjectsToPhone() {
        if (migratingProjectsFlow.value) return
        if (ProjectStorage.usePhoneStorage(context)) {
            projectStorageMessageFlow.value = "Phone storage is already on."
            refreshProjectStorage()
            return
        }
        if (!ProjectStorage.hasPhoneStorageAccess()) {
            projectStorageMessageFlow.value = "Grant access to phone storage first."
            refreshProjectStorage()
            return
        }
        viewModelScope.launch {
            migratingProjectsFlow.value = true
            projectStorageMessageFlow.value = null
            val target = ProjectStorage.phoneProjectsDir()
            when (val result = projectManager.moveAllProjectsTo(
                ProjectStorage.internalProjectsDir(context),
                target,
            )) {
                is Result.Success -> {
                    ProjectStorage.setUsePhoneStorage(context, true)
                    val moved = result.value.moved
                    projectStorageMessageFlow.value = buildString {
                        append(
                            if (moved == 0) "Phone storage is on — no projects to move."
                            else "Moved $moved project${if (moved == 1) "" else "s"} to ${target.absolutePath}.",
                        )
                        if (result.value.notes.isNotEmpty()) {
                            append(" " + result.value.notes.joinToString(" "))
                        }
                    }
                }
                is Result.Failure -> {
                    projectStorageMessageFlow.value = result.error.message
                }
            }
            migratingProjectsFlow.value = false
            refreshProjectStorage()
        }
    }

    /** Moves every project back to internal storage and flips the switch off. */
    fun moveProjectsToInternal() {
        if (migratingProjectsFlow.value) return
        if (!ProjectStorage.usePhoneStorage(context)) {
            projectStorageMessageFlow.value = "Projects are already in internal storage."
            refreshProjectStorage()
            return
        }
        viewModelScope.launch {
            migratingProjectsFlow.value = true
            projectStorageMessageFlow.value = null
            val target = ProjectStorage.internalProjectsDir(context)
            when (val result = projectManager.moveAllProjectsTo(
                ProjectStorage.phoneProjectsDir(),
                target,
            )) {
                is Result.Success -> {
                    ProjectStorage.setUsePhoneStorage(context, false)
                    val moved = result.value.moved
                    projectStorageMessageFlow.value = buildString {
                        append(
                            if (moved == 0) "Back to internal storage — no projects to move."
                            else "Moved $moved project${if (moved == 1) "" else "s"} back to internal storage.",
                        )
                        if (result.value.notes.isNotEmpty()) {
                            append(" " + result.value.notes.joinToString(" "))
                        }
                    }
                }
                is Result.Failure -> {
                    projectStorageMessageFlow.value = result.error.message
                }
            }
            migratingProjectsFlow.value = false
            refreshProjectStorage()
        }
    }

    /** Downloads and installs the Linux runtime for the distro
     *  picked in the wizard (Ubuntu by default, Alpine is the
     *  smaller alternative). Shows progress via [runtimeStatus]. */
    fun installRuntime() {
        if (installingFlow.value) return
        viewModelScope.launch {
            installingFlow.value = true
            runtimeErrorFlow.value = null
            when (val result = runtimeManager.install(LinuxDistro.fromId(settings.value.linuxDistro))) {
                is Result.Success -> Unit
                is Result.Failure -> runtimeErrorFlow.value = result.error.message
            }
            installingFlow.value = false
            refreshInstallTimings()
        }
    }

    fun clearRuntimeError() {
        runtimeErrorFlow.value = null
    }

    fun setTheme(theme: AppTheme) {
        viewModelScope.launch { settingsRepository.setTheme(theme) }
    }

    fun setAutoSave(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoSave(enabled) }
    }

    fun setAutoSaveDelayMs(delayMs: Long) {
        viewModelScope.launch { settingsRepository.setAutoSaveDelayMs(delayMs) }
    }

    fun setEditorFontSize(size: Int) {
        viewModelScope.launch { settingsRepository.setEditorFontSize(size) }
    }

    fun setTerminalFontSize(size: Int) {
        viewModelScope.launch { settingsRepository.setTerminalFontSize(size) }
    }

    fun setShowHiddenFiles(show: Boolean) {
        viewModelScope.launch { settingsRepository.setShowHiddenFiles(show) }
    }

    fun setPerformanceProfile(profile: PerformanceProfile) {
        viewModelScope.launch { settingsRepository.setPerformanceProfile(profile) }
    }
}
