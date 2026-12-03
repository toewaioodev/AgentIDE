package com.agentide.feature.git

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.runtime.manager.ProcessResult
import com.agentide.runtime.manager.ProcessTarget
import com.agentide.runtime.manager.RuntimeProcessRunner
import com.agentide.runtime.manager.StartedProcess

/** [RuntimeProcessRunner] fake: answers `git` calls from a per-command table. */
class FakeGitRunner(
    private val respond: (List<String>) -> ProcessResult,
) : RuntimeProcessRunner {
    val commands = mutableListOf<List<String>>()
    val envs = mutableListOf<Map<String, String>>()
    override fun isAvailable(): Boolean = true
    override suspend fun exec(
        command: List<String>,
        workingDirectory: String?,
        env: Map<String, String>,
        target: ProcessTarget,
        timeoutMs: Long,
    ): Result<ProcessResult> {
        commands += command
        envs += env
        return Result.Success(respond(command))
    }
    override suspend fun execStreaming(
        command: List<String>,
        workingDirectory: String?,
        env: Map<String, String>,
        target: ProcessTarget,
        timeoutMs: Long,
        onLine: (String) -> Unit,
    ): Result<ProcessResult> = Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun startLongRunning(
        command: List<String>,
        workingDirectory: String?,
        env: Map<String, String>,
        target: ProcessTarget,
    ): Result<StartedProcess> = Result.Failure(AppError.Unknown("not used in tests"))
}

fun ok(stdout: String) = ProcessResult(0, stdout, "")
fun failed(stderr: String) = ProcessResult(128, "", stderr)
