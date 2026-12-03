package com.agentide.editor.lsp

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real-server experiment (Ko, 2026-12-03 — v0.23.13 did not
 * fix it): does a REAL typescript-language-server publish
 * diagnostics through the REAL [LspManager], or does the
 * chain only work against the fake servers in the other
 * tests? Skipped (not failed) where the server is not
 * installed. The server runs directly on the host here —
 * no proot — with the project at /work/MyApp so the guest
 * URIs the manager computes resolve to the real files,
 * exactly as on Ko's phone where /work is the bind mount.
 */
class LspRealServerTest {

    private class HostProcess(val process: Process) : LspProcess {
        override val stdin: OutputStream = process.outputStream
        override val stdout: InputStream = process.inputStream
        override val stderr: InputStream = process.errorStream
        override fun isAlive(): Boolean = process.isAlive
        override fun destroy() {
            process.destroy()
        }
    }

    private class HostFactory : LspProcessFactory {
        override fun start(command: List<String>, workingDirectory: String): Result<LspProcess> =
            try {
                val proc = ProcessBuilder(command)
                    .directory(File(workingDirectory))
                    .start()
                Result.Success(HostProcess(proc))
            } catch (e: Exception) {
                Result.Failure(AppError.Unknown("start failed: ${e.message}", e))
            }

        override suspend fun runOneShot(
            command: List<String>,
            workingDirectory: String,
            timeoutMs: Long,
        ): Result<LspOneShotResult> = withContext(Dispatchers.IO) {
            try {
                val proc = ProcessBuilder(command)
                    .directory(File(workingDirectory))
                    .start()
                val finished = withTimeoutOrNull(timeoutMs) {
                    proc.waitFor()
                    true
                } ?: run {
                    proc.destroyForcibly()
                    return@withContext Result.Failure(
                        AppError.Unknown("one-shot timed out: ${command.firstOrNull()}"),
                    )
                }
                if (!finished) return@withContext Result.Failure(
                    AppError.Unknown("one-shot did not finish: ${command.firstOrNull()}"),
                )
                val out = proc.inputStream.bufferedReader().readText()
                val err = proc.errorStream.bufferedReader().readText()
                Result.Success(LspOneShotResult(proc.exitValue(), out, err))
            } catch (e: Exception) {
                Result.Failure(AppError.Unknown("one-shot failed: ${e.message}", e))
            }
        }
    }

    @Test
    fun `real ts server publishes diagnostics for a tsx file with errors`() = runBlocking {
        assumeTrue(
            "typescript-language-server not installed on this host",
            File("/usr/bin/typescript-language-server").exists(),
        )
        // The fixture lives outside the repo (/work/MyApp) and
        // does not survive a VM replacement — without it the
        // readText below throws instead of skipping.
        assumeTrue(
            "fixture /work/MyApp/src/settings.tsx missing on this host",
            File("/work/MyApp/src/settings.tsx").exists(),
        )
        val content = File("/work/MyApp/src/settings.tsx").readText()
        val manager = LspManager(HostFactory(), File("/work/MyApp"))
        try {
            val opened = manager.openDocument("src/settings.tsx", content)
            assertTrue("openDocument should succeed, got $opened", opened is Result.Success)

            val diagnostics = withTimeoutOrNull(60_000) {
                manager.diagnosticsFor("src/settings.tsx").first { it.isNotEmpty() }
            }
            println("REAL SERVER DIAGNOSTICS: $diagnostics")
            assertTrue(
                "real server published no diagnostics for a file with type errors",
                diagnostics != null,
            )
            assertTrue(diagnostics!!.isNotEmpty())
        } finally {
            manager.close()
        }
    }
}
