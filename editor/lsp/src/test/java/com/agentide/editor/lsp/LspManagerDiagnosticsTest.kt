package com.agentide.editor.lsp

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Manager-level diagnostics flow (Ko, 2026-12-03: the language
 * server runs but no error ever shows). The client-level path is
 * proven by [LspClientHandshakeTest] and the parse mapping by
 * [LspDiagnosticMappingTest] — this test closes the link between
 * them: [LspManager.openDocument] sends didOpen with the URI
 * [LspManager.uriFor] computes, the server publishes a diagnostic
 * for that URI, and [LspManager.diagnosticsFor] for the same path
 * must emit it. If the URI the server echoes ever differs from
 * the one diagnosticsFor looks up (encoding, guest path, …), the
 * lookup misses forever and the editor shows nothing — exactly
 * Ko's symptom.
 */
class LspManagerDiagnosticsTest {

    private val json = Json { ignoreUnknownKeys = true }

    private class FakeLspProcess(
        val serverInbox: PipedInputStream,
        clientStdout: PipedInputStream,
        val serverOut: PipedOutputStream,
    ) : LspProcess {
        override val stdin: OutputStream = PipedOutputStream(serverInbox)
        override val stdout: InputStream = clientStdout
        override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
        @Volatile private var alive = true
        override fun isAlive(): Boolean = alive
        override fun destroy() {
            alive = false
            runCatching { stdin.close() }
            runCatching { stdout.close() }
            runCatching { serverOut.close() }
            runCatching { serverInbox.close() }
        }
    }

    private fun fakeProcess(): FakeLspProcess {
        val serverInbox = PipedInputStream(65_536)
        val clientStdout = PipedInputStream(65_536)
        val serverOut = PipedOutputStream(clientStdout)
        return FakeLspProcess(serverInbox, clientStdout, serverOut)
    }

    /** Fake pyright: answer initialize, echo didOpen's URI back in a publishDiagnostics. */
    private fun startFakeServer(
        process: FakeLspProcess,
        /** How the fake server spells the URI it publishes (a real server normalises it). */
        publishUri: (String) -> String = { it },
    ): Thread = thread {
        try {
            while (true) {
                val body = JsonRpcFraming.readMessage(process.serverInbox) ?: return@thread
                val msg = json.parseToJsonElement(body).jsonObject
                val method = msg["method"]?.jsonPrimitive?.content
                when (method) {
                    "initialize" -> {
                        val id = msg["id"]?.jsonPrimitive?.int ?: 0
                        val response: JsonObject = buildJsonObject {
                            put("jsonrpc", JsonPrimitive("2.0"))
                            put("id", JsonPrimitive(id))
                            put("result", buildJsonObject {
                                put("capabilities", buildJsonObject {})
                            })
                        }
                        process.serverOut.write(
                            JsonRpcFraming.encode(
                                json.encodeToString(JsonObject.serializer(), response),
                            ),
                        )
                        process.serverOut.flush()
                    }
                    "textDocument/didOpen" -> {
                        val uri = msg["params"]?.jsonObject
                            ?.get("textDocument")?.jsonObject
                            ?.get("uri")?.jsonPrimitive?.content
                            ?: return@thread
                        val publishedUri = publishUri(uri)
                        val notification: JsonObject = buildJsonObject {
                            put("jsonrpc", JsonPrimitive("2.0"))
                            put("method", JsonPrimitive("textDocument/publishDiagnostics"))
                            put("params", buildJsonObject {
                                put("uri", JsonPrimitive(publishedUri))
                                put("diagnostics", buildJsonArray {
                                    add(buildJsonObject {
                                        put("range", buildJsonObject {
                                            put("start", buildJsonObject {
                                                put("line", JsonPrimitive(4))
                                                put("character", JsonPrimitive(2))
                                            })
                                            put("end", buildJsonObject {
                                                put("line", JsonPrimitive(4))
                                                put("character", JsonPrimitive(9))
                                            })
                                        })
                                        put("severity", JsonPrimitive(1))
                                        put("message", JsonPrimitive("Undefined variable 'x'"))
                                        put("source", JsonPrimitive("pyright"))
                                    })
                                })
                            })
                        }
                        process.serverOut.write(
                            JsonRpcFraming.encode(
                                json.encodeToString(JsonObject.serializer(), notification),
                            ),
                        )
                        process.serverOut.flush()
                    }
                    else -> {
                        // initialized notification, didChange, …: ignore.
                    }
                }
            }
        } catch (_: Exception) {
            // Streams closed by teardown; the thread just ends.
        }
    }

    private class FakeFactory(val process: FakeLspProcess) : LspProcessFactory {
        override fun start(command: List<String>, workingDirectory: String): Result<LspProcess> =
            Result.Success(process)

        override suspend fun runOneShot(
            command: List<String>,
            workingDirectory: String,
            timeoutMs: Long,
        ): Result<LspOneShotResult> = Result.Success(LspOneShotResult(0, "", ""))
    }

    @Test
    fun `published diagnostic reaches diagnosticsFor for the same path`() = runBlocking {
        val process = fakeProcess()
        val serverThread = startFakeServer(process)
        val manager = LspManager(FakeFactory(process), File("/tmp/projects/MyApp"))
        try {
            val opened = manager.openDocument("src/main.py", "x = 1\n")
            assertTrue("openDocument should succeed, got $opened", opened is Result.Success)

            val diagnostics = withTimeoutOrNull(10_000) {
                manager.diagnosticsFor("src/main.py").first { it.isNotEmpty() }
            }
            assertTrue(
                "diagnosticsFor never emitted the published diagnostic",
                diagnostics != null,
            )
            assertEquals(1, diagnostics!!.size)
            assertEquals("Undefined variable 'x'", diagnostics[0].message)
            assertEquals("error", diagnostics[0].severity)
            assertEquals(4, diagnostics[0].line)
            assertEquals(2, diagnostics[0].column)
        } finally {
            manager.close()
            serverThread.join(2_000)
        }
    }

    /**
     * v0.23.13 — the bug behind Ko's "nothing shows anywhere":
     * the project folder has a space, so didOpen carries
     * `file:///work/My App/…` while a real server (vscode-uri)
     * echoes `file:///work/My%20App/…` in publishDiagnostics —
     * and the lookup missed forever. The fake server publishes
     * the normalised spelling, the way a real one does.
     */
    @Test
    fun `diagnostic arrives when the server normalises a spaced project path`() = runBlocking {
        val process = fakeProcess()
        val serverThread = startFakeServer(process, publishUri = ::normalizeFileUri)
        val manager = LspManager(FakeFactory(process), File("/tmp/projects/My App"))
        try {
            val opened = manager.openDocument("src/main.py", "x = 1\n")
            assertTrue("openDocument should succeed, got $opened", opened is Result.Success)

            val diagnostics = withTimeoutOrNull(10_000) {
                manager.diagnosticsFor("src/main.py").first { it.isNotEmpty() }
            }
            assertTrue(
                "diagnosticsFor missed the published diagnostic for a spaced path",
                diagnostics != null,
            )
            assertEquals(1, diagnostics!!.size)
            assertEquals("Undefined variable 'x'", diagnostics[0].message)
        } finally {
            manager.close()
            serverThread.join(2_000)
        }
    }

    /**
     * The other direction: a server that echoes the URI raw
     * (unencoded) while didOpen carried the normalised form —
     * the receipt must normalise it back to the same key.
     */
    @Test
    fun `diagnostic arrives when the server echoes the URI raw`() = runBlocking {
        val process = fakeProcess()
        val serverThread = startFakeServer(process) { uri ->
            "file://" + decodeUriPath(uri.removePrefix("file://"))
        }
        val manager = LspManager(FakeFactory(process), File("/tmp/projects/My App"))
        try {
            val opened = manager.openDocument("src/main.py", "x = 1\n")
            assertTrue("openDocument should succeed, got $opened", opened is Result.Success)

            val diagnostics = withTimeoutOrNull(10_000) {
                manager.diagnosticsFor("src/main.py").first { it.isNotEmpty() }
            }
            assertTrue(
                "diagnosticsFor missed the raw-echoed diagnostic for a spaced path",
                diagnostics != null,
            )
            assertEquals(1, diagnostics!!.size)
        } finally {
            manager.close()
            serverThread.join(2_000)
        }
    }
}
