package com.agentide.editor.lsp

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Factory that never starts a process — the stderr tests never call it. */
private object NeverStartFactory : LspProcessFactory {
    override fun start(command: List<String>, workingDirectory: String): Result<LspProcess> =
        Result.Failure(AppError.Unknown("Not started in tests."))

    override suspend fun runOneShot(
        command: List<String>,
        workingDirectory: String,
        timeoutMs: Long,
    ): Result<LspOneShotResult> =
        Result.Failure(AppError.Unknown("Not run in tests."))
}

private class StderrProcess(stderrText: String) : LspProcess {
    override val stdin: OutputStream = ByteArrayOutputStream()
    override val stdout: InputStream = ByteArrayInputStream(ByteArray(0))
    override val stderr: InputStream = ByteArrayInputStream(stderrText.toByteArray())
    override fun isAlive(): Boolean = false
    override fun destroy() = Unit
}

/**
 * Server stderr capture (v0.23.6): when `initialize` fails, the
 * manager reads the dead server's stderr so the real cause
 * (tsserver not found, a missing module, ...) reaches the banner
 * instead of being thrown away with the process.
 */
class LspManagerStderrTest {

    private val manager = LspManager(NeverStartFactory, File("/tmp/projects/MyApp"))

    @Test
    fun `drainStderr returns trimmed stderr text`() = runBlocking {
        assertEquals(
            "Error: Cannot find module 'typescript'",
            manager.drainStderr(StderrProcess("  Error: Cannot find module 'typescript'\n")),
        )
    }

    @Test
    fun `drainStderr returns null for empty stderr`() = runBlocking {
        assertNull(manager.drainStderr(StderrProcess("")))
        assertNull(manager.drainStderr(StderrProcess("   \n")))
    }

    @Test
    fun `drainStderr caps long output`() = runBlocking {
        val long = "x".repeat(2000)
        val drained = manager.drainStderr(StderrProcess(long))
        assertTrue(drained != null && drained.length == LspManager.STDERR_MAX_CHARS)
    }
}
