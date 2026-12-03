package com.agentide

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentide.core.common.Result
import com.agentide.editor.lsp.LspOneShotResult
import com.agentide.editor.lsp.LspProcessFactory
import com.agentide.editor.lsp.LspServerDefinition
import com.agentide.editor.lsp.LspServerRegistry
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Installed state of one server binary, from its installCheck (`which <binary>`). */
enum class ServerInstallStatus { CHECKING, INSTALLED, NOT_INSTALLED, UNKNOWN }

data class LanguageServerStatus(
    val definition: LspServerDefinition,
    val status: ServerInstallStatus,
)

/**
 * Language Servers page ViewModel (v0.25.0, Ko).
 *
 * Read-only: statuses are checked when the page opens by running
 * each server's installCheck in the guest runtime. There is no
 * Install button — auto-install servers download on first open of
 * a file in that language (that IS the install path), and manual
 * ones need the steps in their note. Running state is deliberately
 * not shown: it lives in the editor's per-project manager and
 * cannot be read honestly from here.
 */
@HiltViewModel
class LanguageServersViewModel @Inject constructor(
    private val processFactory: LspProcessFactory,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val _statuses = MutableStateFlow(
        LspServerRegistry.all.map { LanguageServerStatus(it, ServerInstallStatus.CHECKING) },
    )
    val statuses: StateFlow<List<LanguageServerStatus>> = _statuses.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            // Sequential: each check spawns a proot process, and
            // nine at once would only contend for the same lock.
            // `which` is instant when the runtime is up; a missing
            // runtime fails fast, and every row reads Unknown.
            _statuses.value = LspServerRegistry.all.map { definition ->
                val status = installStatusOf(processFactory.runOneShot(
                    definition.installCheck,
                    // Any non-project path runs in the guest's
                    // /root; `which` does not care about the cwd.
                    context.filesDir.absolutePath,
                    CHECK_TIMEOUT_MS,
                ))
                LanguageServerStatus(definition, status)
            }
        }
    }

    companion object {
        private const val CHECK_TIMEOUT_MS = 30_000L
    }
}

/**
 * Maps one `which <binary>` result to the status shown on the
 * page. Pure, so it is unit-testable without a Context: exit 0
 * means the binary is on the guest PATH; any other exit means
 * it is not there; a transport failure means the status is
 * genuinely unknown — never a guessed status.
 */
internal fun installStatusOf(result: Result<LspOneShotResult>): ServerInstallStatus =
    when (result) {
        is Result.Success ->
            if (result.value.exitCode == 0) ServerInstallStatus.INSTALLED
            else ServerInstallStatus.NOT_INSTALLED
        is Result.Failure -> ServerInstallStatus.UNKNOWN
    }
