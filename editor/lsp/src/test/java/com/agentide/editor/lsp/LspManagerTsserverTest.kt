package com.agentide.editor.lsp

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * tsserver availability (v0.23.7, hardened v0.23.8): the classic
 * TS server wraps `typescript/lib/tsserver.js` from the global
 * install, and `typescript@7` (now npm `latest`, the Go port)
 * ships no such file — so a server that starts fine fails
 * initialize with -32603. The manager verifies the file and
 * repairs a 7.x by installing `typescript@6` before the server
 * starts, and returns the exact path so the server is told it
 * directly (`tsserver.path`). The existence check uses Node's
 * own `fs.existsSync` (v0.23.8): `test -f` reported the file
 * missing on Ko's phone when typescript@6.0.3 was demonstrably
 * installed with a complete lib/.
 */
class LspManagerTsserverTest {

    /** The tsserver path the fake global root resolves to. */
    private val tsserverPath =
        "/usr/lib/node_modules/typescript/lib/tsserver.js"

    /** Factory whose one-shots are scripted by command. */
    private class ScriptedFactory(
        private val handler: (List<String>) -> Result<LspOneShotResult>,
    ) : LspProcessFactory {
        val seen = mutableListOf<List<String>>()
        override fun start(command: List<String>, workingDirectory: String): Result<LspProcess> =
            Result.Failure(AppError.Unknown("Not started in tests."))

        override suspend fun runOneShot(
            command: List<String>,
            workingDirectory: String,
            timeoutMs: Long,
        ): Result<LspOneShotResult> {
            seen += command
            return handler(command)
        }
    }

    private fun ok(stdout: String = "", exitCode: Int = 0) =
        Result.Success(LspOneShotResult(exitCode, stdout, ""))

    @Test
    fun `tsserver js present means no install runs`() = runBlocking {
        var installs = 0
        val factory = ScriptedFactory { command ->
            when {
                command == listOf("npm", "root", "-g") -> ok("/usr/lib/node_modules\n")
                command.firstOrNull() == "node" -> ok(exitCode = 0)
                else -> {
                    installs++
                    ok()
                }
            }
        }
        val m = LspManager(factory, File("/tmp/projects/MyApp"))
        val result = m.ensureTsserver("/tmp/projects/MyApp")
        assertTrue(result is Result.Success)
        assertEquals(tsserverPath, (result as Result.Success).value)
        assertEquals(0, installs)
    }

    @Test
    fun `missing tsserver js installs typescript at 6`() = runBlocking {
        var tsserverExists = false
        val factory = ScriptedFactory { command ->
            when {
                command == listOf("npm", "root", "-g") -> ok("/usr/lib/node_modules\n")
                command.firstOrNull() == "node" -> ok(exitCode = if (tsserverExists) 0 else 1)
                command == listOf("npm", "install", "-g", "typescript@6") -> {
                    tsserverExists = true
                    ok()
                }
                else -> ok()
            }
        }
        val m = LspManager(factory, File("/tmp/projects/MyApp"))
        val result = m.ensureTsserver("/tmp/projects/MyApp")
        assertTrue(result is Result.Success)
        assertEquals(tsserverPath, (result as Result.Success).value)
        assertTrue(
            factory.seen.contains(listOf("npm", "install", "-g", "typescript@6")),
        )
    }

    @Test
    fun `failed typescript install returns the failure`() = runBlocking {
        val factory = ScriptedFactory { command ->
            when {
                command == listOf("npm", "root", "-g") -> ok("/usr/lib/node_modules\n")
                command.firstOrNull() == "node" -> ok(exitCode = 1)
                command.firstOrNull() == "npm" -> ok(exitCode = 1, stdout = "")
                else -> ok()
            }
        }
        val m = LspManager(factory, File("/tmp/projects/MyApp"))
        val result = m.ensureTsserver("/tmp/projects/MyApp")
        assertTrue(result is Result.Failure)
    }
}
