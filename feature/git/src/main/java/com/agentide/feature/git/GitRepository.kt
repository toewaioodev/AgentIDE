package com.agentide.feature.git

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.runtime.manager.ProcessResult
import com.agentide.runtime.manager.ProcessTarget
import com.agentide.runtime.manager.RuntimeProcessRunner
import javax.inject.Inject
import kotlinx.coroutines.flow.first

/**
 * [GitService] backed by the runtime's `git` binary (Phase 10).
 *
 * Every command runs as an argv list through [RuntimeProcessRunner]
 * (RUNTIME_SHELL target, cwd = the project root) — no shell string
 * interpolation, so paths and messages are never re-parsed. A
 * non-zero exit is a [Result.Failure] carrying git's own stderr
 * (trimmed); success is the parsed real output.
 *
 * The one exception is the credentials file (v0.25.0): git's
 * `store` helper needs a file, and the token reaches the guest
 * shell through the process environment — the runner's sanctioned
 * channel for secrets — never through argv.
 */
class GitRepository @Inject constructor(
    private val runner: RuntimeProcessRunner,
    private val settingsRepository: SettingsRepository,
) : GitService {

    override suspend fun isRepository(projectRoot: String): Result<Boolean> {
        val result = runGit(projectRoot, listOf("rev-parse", "--git-dir"))
        return when (result) {
            is Result.Success -> Result.Success(result.value.exitCode == 0)
            is Result.Failure -> result
        }
    }

    override suspend fun init(projectRoot: String): Result<Unit> =
        runGitOk(projectRoot, listOf("init", "-b", "main"))

    override suspend fun status(projectRoot: String): Result<GitStatus> {
        return when (val result = runGit(projectRoot, listOf("status", "--porcelain=v1", "-b"))) {
            is Result.Failure -> result
            is Result.Success -> {
                if (result.value.exitCode != 0) {
                    Result.Failure(gitError(result.value))
                } else {
                    Result.Success(parseStatus(result.value.stdout))
                }
            }
        }
    }

    override suspend fun stage(projectRoot: String, path: String): Result<Unit> =
        runGitOk(projectRoot, listOf("add", "--", path))

    override suspend fun stageAll(projectRoot: String): Result<Unit> =
        runGitOk(projectRoot, listOf("add", "-A"))

    override suspend fun unstage(projectRoot: String, path: String): Result<Unit> =
        runGitOk(projectRoot, listOf("restore", "--staged", "--", path))

    override suspend fun commit(projectRoot: String, message: String): Result<Unit> {
        if (message.isBlank()) {
            return Result.Failure(AppError.InvalidPath("Commit message must not be empty."))
        }
        // v0.25.0: a commit fails without an identity, so the
        // saved identity is applied lazily here when it is missing
        // (e.g. the runtime was down when the user saved it).
        val settings = settingsRepository.settings.first()
        when (val ensured = ensureGitIdentity(settings.gitUserName, settings.gitUserEmail)) {
            is Result.Failure -> return ensured
            is Result.Success -> Unit
        }
        return runGitOk(projectRoot, listOf("commit", "-m", message.trim()))
    }

    override suspend fun branches(projectRoot: String): Result<List<GitBranch>> {
        return when (val result = runGit(projectRoot, listOf("branch", "-a"))) {
            is Result.Failure -> result
            is Result.Success -> {
                if (result.value.exitCode != 0) {
                    Result.Failure(gitError(result.value))
                } else {
                    Result.Success(parseBranches(result.value.stdout))
                }
            }
        }
    }

    override suspend fun checkout(projectRoot: String, branch: String): Result<Unit> =
        runGitOk(projectRoot, listOf("checkout", branch))

    override suspend fun createBranch(projectRoot: String, name: String): Result<Unit> {
        if (name.isBlank() || name.contains(' ') || name.contains("..")) {
            return Result.Failure(AppError.InvalidPath("Invalid branch name: \"$name\"."))
        }
        return runGitOk(projectRoot, listOf("checkout", "-b", name.trim()))
    }

    override suspend fun log(projectRoot: String, limit: Int): Result<List<GitCommit>> {
        val format = "%H%x1f%h%x1f%an%x1f%ad%x1f%s"
        return when (val result = runGit(projectRoot, listOf("log", "--format=$format", "--date=short", "-n", limit.toString()))) {
            is Result.Failure -> result
            is Result.Success -> {
                if (result.value.exitCode != 0) {
                    Result.Failure(gitError(result.value))
                } else {
                    Result.Success(parseLog(result.value.stdout))
                }
            }
        }
    }

    override suspend fun diff(projectRoot: String, path: String, staged: Boolean): Result<String> {
        val args = mutableListOf("diff")
        if (staged) args += "--cached"
        args += "--"
        args += path
        return when (val result = runGit(projectRoot, args)) {
            is Result.Failure -> result
            is Result.Success -> {
                if (result.value.exitCode != 0) {
                    Result.Failure(gitError(result.value))
                } else {
                    Result.Success(result.value.stdout)
                }
            }
        }
    }

    override suspend fun restore(projectRoot: String, path: String, staged: Boolean): Result<Unit> {
        val args = mutableListOf("restore")
        if (staged) args += "--staged"
        args += "--"
        args += path
        return runGitOk(projectRoot, args)
    }

    override suspend fun diffNumstat(projectRoot: String): Result<DiffStats> {
        // -c core.quotePath=false: paths come out as raw UTF-8
        // instead of C-quoted octal escapes, so a Burmese file
        // name parses back to the same path the tree lists.
        val changed = mutableMapOf<String, DiffStat>()
        when (val head = runGit(projectRoot, listOf("-c", "core.quotePath=false", "diff", "--numstat", "HEAD"))) {
            is Result.Failure -> return head
            is Result.Success -> {
                if (head.value.exitCode == 0) {
                    parseNumstat(head.value.stdout, changed)
                } else {
                    // No commits yet: HEAD does not exist. Unstaged
                    // + staged separately both work without HEAD; a
                    // file in both sums to its total vs the empty
                    // tree. (A non-repo fails here too — the
                    // unstaged call returns the same fatal error.)
                    when (val unstaged = runGit(projectRoot, listOf("-c", "core.quotePath=false", "diff", "--numstat"))) {
                        is Result.Failure -> return unstaged
                        is Result.Success -> {
                            if (unstaged.value.exitCode != 0) {
                                return Result.Failure(gitError(unstaged.value))
                            }
                            parseNumstat(unstaged.value.stdout, changed)
                        }
                    }
                    when (val staged = runGit(projectRoot, listOf("-c", "core.quotePath=false", "diff", "--cached", "--numstat"))) {
                        is Result.Success -> {
                            if (staged.value.exitCode == 0) {
                                parseNumstat(staged.value.stdout, changed)
                            }
                        }
                        // A staged failure is ignored — an empty
                        // index is not an error.
                        is Result.Failure -> Unit
                    }
                }
            }
        }
        val untracked = when (
            val others = runGit(projectRoot, listOf("-c", "core.quotePath=false", "ls-files", "--others", "--exclude-standard"))
        ) {
            is Result.Failure -> emptySet()
            is Result.Success -> {
                if (others.value.exitCode != 0) emptySet()
                else others.value.stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            }
        }
        return Result.Success(DiffStats(changed, untracked))
    }

    /**
     * Parses `git diff --numstat` output ("added\tdeleted\tpath"),
     * merging into [into]. Binary files ("-\t-\tpath") are skipped
     * — their lines cannot be counted.
     */
    private fun parseNumstat(output: String, into: MutableMap<String, DiffStat>) {
        for (line in output.lines()) {
            if (line.isBlank()) continue
            val parts = line.split('\t')
            if (parts.size < 3) continue
            val added = parts[0].toIntOrNull() ?: continue
            val deleted = parts[1].toIntOrNull() ?: continue
            val path = parts[2]
            val prev = into[path]
            into[path] = if (prev == null) DiffStat(added, deleted) else prev + DiffStat(added, deleted)
        }
    }

    override suspend fun pull(projectRoot: String): Result<String> =
        runGitOutput(projectRoot, listOf("pull"), NETWORK_TIMEOUT_MS)

    override suspend fun push(projectRoot: String): Result<String> =
        runGitOutput(projectRoot, listOf("push"), NETWORK_TIMEOUT_MS)

    override suspend fun configureGitHubCredentials(username: String, token: String): Result<Unit> {
        // The helper itself is harmless without credentials; set
        // it first so a later token save needs no second step.
        when (val helper = runGitGlobalOk(listOf("config", "--global", "credential.helper", "store"))) {
            is Result.Failure -> return helper
            is Result.Success -> Unit
        }
        if (username.isBlank() || token.isBlank()) {
            // Credentials cleared: remove the file so a stale
            // token is never offered to github.com again.
            return runGlobalOk(listOf("sh", "-c", "rm -f $GIT_CREDENTIALS_FILE"))
        }
        val line = buildGitCredentialsLine(username.trim(), token.trim())
        return runGlobalOk(
            command = listOf("sh", "-c", gitCredentialsWriteScript()),
            env = mapOf(GIT_CREDENTIALS_ENV_VAR to line),
        )
    }

    override suspend fun ensureGitIdentity(name: String, email: String): Result<Unit> {
        if (name.isNotBlank()) {
            when (val result = ensureGitIdentityField("user.name", name.trim())) {
                is Result.Failure -> return result
                is Result.Success -> Unit
            }
        }
        if (email.isNotBlank()) {
            when (val result = ensureGitIdentityField("user.email", email.trim())) {
                is Result.Failure -> return result
                is Result.Success -> Unit
            }
        }
        return Result.Success(Unit)
    }

    /**
     * Sets one global identity field, but only when it is
     * currently empty. `git config --global <key>` exits 1 with
     * empty output when the key is unset — that is the "set it"
     * case, not an error; any other failure is returned.
     */
    private suspend fun ensureGitIdentityField(key: String, value: String): Result<Unit> {
        return when (val current = runGitGlobal(listOf("config", "--global", key))) {
            is Result.Failure -> current
            is Result.Success -> {
                if (current.value.exitCode == 0) {
                    // Already set — never overwrite.
                    Result.Success(Unit)
                } else if (current.value.exitCode == 1 && current.value.stdout.isBlank()) {
                    runGitGlobalOk(listOf("config", "--global", key, value))
                } else {
                    Result.Failure(gitError(current.value))
                }
            }
        }
    }

    // -- internals -----------------------------------------------------------

    /**
     * Runs git outside any project (global config, credentials
     * file). The working directory is null, so the guest runs in
     * /root — global config lives there, not in a project.
     */
    private suspend fun runGitGlobal(
        args: List<String>,
        env: Map<String, String> = emptyMap(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): Result<ProcessResult> =
        runner.exec(
            command = listOf("git") + args,
            workingDirectory = null,
            env = env,
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = timeoutMs,
        )

    /** Runs a global git command; success requires exit code 0. */
    private suspend fun runGitGlobalOk(args: List<String>): Result<Unit> {
        return when (val result = runGitGlobal(args)) {
            is Result.Failure -> result
            is Result.Success -> {
                if (result.value.exitCode == 0) Result.Success(Unit)
                else Result.Failure(gitError(result.value))
            }
        }
    }

    /** Runs an arbitrary guest command (not git); success requires exit code 0. */
    private suspend fun runGlobalOk(
        command: List<String>,
        env: Map<String, String> = emptyMap(),
    ): Result<Unit> {
        return when (val result = runner.exec(
            command = command,
            workingDirectory = null,
            env = env,
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = DEFAULT_TIMEOUT_MS,
        )) {
            is Result.Failure -> result
            is Result.Success -> {
                if (result.value.exitCode == 0) Result.Success(Unit)
                else Result.Failure(gitError(result.value))
            }
        }
    }

    private suspend fun runGit(
        projectRoot: String,
        args: List<String>,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): Result<ProcessResult> =
        runner.exec(
            command = listOf("git") + args,
            workingDirectory = projectRoot,
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = timeoutMs,
        )

    /** Runs git; success requires exit code 0. */
    private suspend fun runGitOk(projectRoot: String, args: List<String>): Result<Unit> {
        return when (val result = runGit(projectRoot, args)) {
            is Result.Failure -> result
            is Result.Success -> {
                if (result.value.exitCode == 0) Result.Success(Unit)
                else Result.Failure(gitError(result.value))
            }
        }
    }

    /** Runs git; success requires exit code 0 and returns combined output. */
    private suspend fun runGitOutput(projectRoot: String, args: List<String>, timeoutMs: Long): Result<String> {
        return when (val result = runGit(projectRoot, args, timeoutMs)) {
            is Result.Failure -> result
            is Result.Success -> {
                val out = (result.value.stdout + result.value.stderr).trim()
                if (result.value.exitCode == 0) Result.Success(out)
                else Result.Failure(gitError(result.value))
            }
        }
    }

    /** git's stderr (or stdout when stderr is empty), trimmed to a readable size. */
    private fun gitError(result: ProcessResult): AppError {
        val text = result.stderr.ifBlank { result.stdout }.trim()
        return AppError.Unknown(
            if (text.length > MAX_ERROR_CHARS) text.take(MAX_ERROR_CHARS) + "…" else text.ifBlank { "git exited with code ${result.exitCode}" },
        )
    }

    /** Parses `git status --porcelain=v1 -b`. */
    private fun parseStatus(output: String): GitStatus {
        var branch: String? = null
        var ahead = 0
        var behind = 0
        val files = mutableListOf<GitFileStatus>()
        for (line in output.lines()) {
            if (line.startsWith("## ")) {
                val header = line.removePrefix("## ")
                // "main...origin/main [ahead 1, behind 2]" / "main" /
                // "No commits yet on main" / "HEAD (no branch)".
                val branchPart = header.substringBefore("...").substringBefore(" [")
                branch = when {
                    branchPart.startsWith("No commits yet on ") -> branchPart.removePrefix("No commits yet on ")
                    branchPart == "HEAD (no branch)" -> null
                    else -> branchPart
                }
                val bracket = Regex("\\[(.*)]").find(header)?.groupValues?.getOrNull(1)
                if (bracket != null) {
                    ahead = Regex("ahead (\\d+)").find(bracket)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                    behind = Regex("behind (\\d+)").find(bracket)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                }
                continue
            }
            if (line.length < 4) continue
            val staged = line[0]
            val unstaged = line[1]
            val rest = line.substring(3)
            if (staged == '?' && unstaged == '?') {
                files += GitFileStatus(rest, '?', '?', isUntracked = true)
            } else if (staged == 'R' || unstaged == 'R') {
                val parts = rest.split(" -> ")
                if (parts.size == 2) {
                    files += GitFileStatus(parts[1], staged, unstaged, isUntracked = false, oldPath = parts[0])
                } else {
                    files += GitFileStatus(rest, staged, unstaged, isUntracked = false)
                }
            } else {
                files += GitFileStatus(rest, staged, unstaged, isUntracked = false)
            }
        }
        return GitStatus(branch, ahead, behind, files)
    }

    private fun parseBranches(output: String): List<GitBranch> =
        output.lines().mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            val isCurrent = trimmed.startsWith("* ")
            val name = trimmed.removePrefix("* ").trim()
            val isRemote = name.startsWith("remotes/")
            GitBranch(
                name = if (isRemote) name.removePrefix("remotes/") else name,
                isCurrent = isCurrent,
                isRemote = isRemote,
            )
        }

    private fun parseLog(output: String): List<GitCommit> =
        output.lines().mapNotNull { line ->
            if (line.isBlank()) return@mapNotNull null
            val parts = line.split('\u001f')
            if (parts.size < 5) return@mapNotNull null
            GitCommit(
                hash = parts[0],
                shortHash = parts[1],
                author = parts[2],
                date = parts[3],
                message = parts[4],
            )
        }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 60_000L
        private const val NETWORK_TIMEOUT_MS = 120_000L
        private const val MAX_ERROR_CHARS = 500
    }
}
