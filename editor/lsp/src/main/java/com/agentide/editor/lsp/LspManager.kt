package com.agentide.editor.lsp

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.editor.bridge.DiagnosticsProvider
import com.agentide.editor.bridge.EditorDiagnostic
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Owns LSP server processes and exposes them to the editor (Phase 11).
 *
 * Intended as a Hilt `@Singleton`: the app module binds an
 * [LspProcessFactory] (normally [RuntimeLspProcessFactory]) and passes
 * the current project's root. The `:feature:editor` UI calls
 * [openDocument] / [changeDocument] / [closeDocument] as files are
 * opened, edited and closed, and [ensureServer] when a language is
 * first needed; the bridge only reads diagnostics through
 * [diagnosticsFor].
 *
 * Honesty rules:
 * - If no server runs for a document, [diagnosticsFor] emits an empty
 *   list and [isServerRunning] is false. Diagnostics are never
 *   invented, and a missing server is never reported as running.
 * - A server that crashes is restarted at most [MAX_RESTARTS] times;
 *   after that it stays down and [ensureServer] returns Failure with
 *   "server crashed repeatedly".
 * - One process per (languageId, projectRoot); stopping the manager
 *   stops every server.
 */
@Singleton
class LspManager @Inject constructor(
    private val processFactory: LspProcessFactory,
    /** Absolute path of the project these servers serve. */
    private val projectRoot: File,
) : DiagnosticsProvider {

    companion object {
        const val MAX_RESTARTS = 3
        // 10 minutes (v0.23.5, was 5): `npm install -g` for a
        // server downloads tens of MB — on a slow connection 5
        // minutes was not enough, and every file open retried
        // the whole install from scratch.
        const val INSTALL_TIMEOUT_MS = 600_000L
        /** Bound for draining a dead server's stderr (v0.23.6). */
        const val STDERR_DRAIN_TIMEOUT_MS = 2_000L
        const val STDERR_MAX_CHARS = 800
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var closed = false

    private data class OpenDocument(
        val uri: String,
        val languageId: String,
        var version: Int,
        var text: String,
    )

    private data class ServerHandle(
        val definition: LspServerDefinition,
        val projectRootPath: String,
        var client: LspClient?,
        var process: LspProcess?,
        var restarts: Int = 0,
        var crashedRepeatedly: Boolean = false,
        val openDocuments: MutableMap<String, OpenDocument> = mutableMapOf(),
    )

    private val lock = Any()
    private val servers = mutableMapOf<String, ServerHandle>()

    private fun key(languageId: String, projectRootPath: String): String =
        "$languageId|$projectRootPath"

    /**
     * Absolute file URI for a workspace-relative or absolute [path].
     *
     * URIs are GUEST paths (v0.14.0): the server runs inside proot,
     * where the projects dir is bound at `/work` — a host URI such
     * as `file:///data/…/projects/MyApp/main.py` names a file the
     * server cannot see, so it could never read imports or resolve
     * cross-file definitions. A project file `<root>/src/main.py`
     * becomes `file:///work/MyApp/src/main.py` (the guest sees the
     * real file); anything outside the project keeps its host URI.
     */
    fun uriFor(path: String): String {
        val file = File(path).let { if (it.isAbsolute) it else File(projectRoot, path) }
        val guestPath = guestPathFor(file)
            ?: return normalizeFileUri("file://" + file.absoluteFile.path)
        return normalizeFileUri("file://$guestPath")
    }

    /** Guest path for a host file under the project root, or null when it is outside. */
    private fun guestPathFor(file: File): String? {
        val root = projectRoot.absoluteFile
        val absolute = file.absoluteFile
        if (absolute == root) return "/work/${root.name}"
        val prefix = root.path + File.separator
        if (!absolute.path.startsWith(prefix)) return null
        return "/work/${root.name}/${absolute.path.removePrefix(prefix)}"
    }

    /** Guest root URI sent in `initialize` (v0.14.0 — was the host path). */
    fun guestRootUri(): String = guestRootUriFor(projectRoot.path)

    private fun guestRootUriFor(projectRootPath: String): String =
        normalizeFileUri("file:///work/" + File(projectRootPath).name)

    /**
     * Host path for a guest URI the server reported (go-to-definition
     * targets), or null when the URI is outside this project (e.g. a
     * standard-library file). A `file:///work/MyApp/…` URI maps back
     * to `<projectRoot>/…`; a host `file:///…` URI is returned as-is
     * when it is under the project root.
     */
    fun hostPathForUri(uri: String): String? {
        // Both URI spellings a server may send: file:///x and file:/x.
        // Decode first (v0.23.13): a server normalises its URIs, so
        // the path it reports may carry %20 where the disk has a space.
        val path = decodeUriPath(uri.removePrefix("file://").removePrefix("file:"))
        val root = projectRoot.absoluteFile
        val prefix = "/work/${root.name}/"
        return when {
            path == "/work/${root.name}" -> root.path
            path.startsWith(prefix) -> File(root, path.removePrefix(prefix)).path
            else -> {
                val absolute = File(path).absoluteFile
                if (absolute == root || absolute.path.startsWith(root.path + File.separator)) {
                    absolute.path
                } else {
                    null
                }
            }
        }
    }

    // --- DiagnosticsProvider -------------------------------------------------

    /**
     * Latest diagnostics for [documentPath] (workspace-relative or
     * absolute). Emits an empty list when no server is running for the
     * document's language — it never starts a server on its own and
     * never invents a diagnostic.
     */
    override fun diagnosticsFor(documentPath: String): Flow<List<EditorDiagnostic>> {
        val languageId = LspServerRegistry.languageIdForPath(documentPath) ?: return flowOf(emptyList())
        val uri = uriFor(documentPath)
        val handle = synchronized(lock) { servers[key(languageId, projectRoot.path)] }
        val client = handle?.client ?: return flowOf(emptyList())
        return client.diagnostics.map { byUri ->
            byUri[uri]?.map { it.toEditorDiagnostic(documentPath) } ?: emptyList()
        }
    }

    /** True only when a live server process exists for this language + project. */
    fun isServerRunning(languageId: String, projectRootPath: String = projectRoot.path): Boolean =
        synchronized(lock) {
            val handle = servers[key(languageId, projectRootPath)]
            handle?.client != null && handle.process?.isAlive() == true
        }

    // --- server lifecycle ----------------------------------------------------

    /**
     * Starts the server for [languageId] if it is not already running:
     * installs it first when [LspServerDefinition.installCommand] is
     * present and the binary is missing, then starts the process and
     * runs `initialize`. Idempotent — a running server returns Success
     * immediately.
     */
    suspend fun ensureServer(
        languageId: String,
        projectRootPath: String = projectRoot.path,
    ): Result<Unit> {
        val definition = LspServerRegistry.forLanguage(languageId)
            ?: return Result.Failure(AppError.Unknown("No language server registered for '$languageId'."))
        synchronized(lock) {
            val existing = servers[key(languageId, projectRootPath)]
            if (existing != null) {
                if (existing.crashedRepeatedly) {
                    return Result.Failure(
                        AppError.Unknown("Language server '${definition.name}' crashed repeatedly and will not restart."),
                    )
                }
                if (existing.client != null && existing.process?.isAlive() == true) {
                    return Result.Success(Unit)
                }
            }
        }
        // Binary present? If not, install (when an install command exists).
        when (val check = processFactory.runOneShot(definition.installCheck, projectRootPath)) {
            is Result.Success -> {
                if (check.value.exitCode != 0) {
                    val installed = installIfPossible(definition, projectRootPath)
                    if (installed is Result.Failure) return installed
                }
            }
            is Result.Failure -> return check
        }
        return startServer(definition, projectRootPath)
    }

    private suspend fun installIfPossible(
        definition: LspServerDefinition,
        projectRootPath: String,
    ): Result<Unit> {
        val install = definition.installCommand
            ?: return Result.Failure(
                AppError.Unknown(
                    "Language server '${definition.name}' is not installed. ${definition.note}",
                ),
            )
        return when (val result = processFactory.runOneShot(install, projectRootPath, INSTALL_TIMEOUT_MS)) {
            is Result.Success -> {
                if (result.value.exitCode == 0) {
                    Result.Success(Unit)
                } else {
                    Result.Failure(
                        AppError.Unknown(
                            "Installing '${definition.name}' failed (exit ${result.value.exitCode}): " +
                                result.value.stderr.trim().take(500),
                        ),
                    )
                }
            }
            is Result.Failure -> result
        }
    }

    private suspend fun startServer(
        definition: LspServerDefinition,
        projectRootPath: String,
    ): Result<Unit> {
        // v0.23.7: the classic TS server wraps tsserver
        // (`lib/tsserver.js`). `typescript@7` — now npm `latest`
        // — is the Go port and ships no such file, so the server
        // fails initialize with -32603 "Could not find a valid
        // TypeScript installation" even though it starts fine.
        // Verify the file exists (and repair a 7.x to 6.x) before
        // the process is started — and pass the exact path as
        // `tsserver.path`, so the server never has to find it
        // itself (v0.23.8: the `test -f` existence check proved
        // unreliable in the guest one-shot context — it reported
        // the file missing when typescript@6.0.3 was demonstrably
        // installed with a complete lib/; the check now uses
        // Node's own fs.existsSync).
        var tsserverPath: String? = null
        if (definition.id == "typescript-language-server") {
            when (val tsserver = ensureTsserver(projectRootPath)) {
                is Result.Failure -> return tsserver
                is Result.Success -> tsserverPath = tsserver.value
            }
        }
        val started = processFactory.start(definition.runCommand, projectRootPath)
        val process = when (started) {
            is Result.Success -> started.value
            is Result.Failure -> return started
        }
        val client = LspClient(process)
        val rootUri = guestRootUriFor(projectRootPath)
        val initializationOptions = tsserverPath?.let { path ->
            buildJsonObject {
                put("tsserver", buildJsonObject { put("path", JsonPrimitive(path)) })
            }
        }
        return when (val initialized = client.initialize(rootUri, initializationOptions)) {
            is Result.Success -> {
                val handle = synchronized(lock) {
                    val existing = servers.values.firstOrNull {
                        it.definition == definition && it.projectRootPath == projectRootPath
                    } ?: ServerHandle(definition, projectRootPath, null, null)
                    existing.client = client
                    existing.process = process
                    // One handle per (languageId, root): register it under
                    // EVERY language id this server serves, so lookups by
                    // any of them (e.g. "javascript" for the TS server)
                    // find the same live process.
                    definition.languageIds.forEach { lid ->
                        servers[key(lid, projectRootPath)] = existing
                    }
                    existing
                }
                // Re-open documents the previous incarnation knew about.
                handle.openDocuments.values.forEach { doc ->
                    client.didOpen(doc.uri, doc.languageId, doc.version, doc.text)
                }
                // Watch for crashes; restart (bounded) when the process dies.
                scope.launch {
                    client.readerDone.await()
                    onServerExited(definition, projectRootPath)
                }
                Result.Success(Unit)
            }
            is Result.Failure -> {
                // The server answered initialize with an error
                // (Ko: TS server, -32603) — its stderr usually
                // names the real cause (tsserver not found, a
                // missing module, ...). The old code destroyed the
                // process and threw that text away, leaving only
                // the -32603 code in the banner. Capture it first.
                client.close()
                process.destroy()
                val stderrText = drainStderr(process)
                val base = initialized.error.message
                val detail = stderrText?.let { "\nServer output: $it" } ?: ""
                Result.Failure(AppError.Unknown("$base$detail"))
            }
        }
    }

    /**
     * Reads a dead server's stderr, bounded (v0.23.6): the text
     * usually names the real cause of an initialize failure.
     * Call only after the process is destroyed, so the stream is
     * at EOF — a live server's stderr would block. Returns null
     * when there is nothing to read. `internal` for tests.
     */
    internal suspend fun drainStderr(process: LspProcess): String? {
        return try {
            val text = withTimeoutOrNull(STDERR_DRAIN_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    process.stderr.bufferedReader().readText()
                }
            }?.trim()?.take(STDERR_MAX_CHARS)?.takeIf { it.isNotEmpty() }
            text
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Makes sure the TypeScript server has a usable tsserver
     * (v0.23.7, hardened v0.23.8) and returns its exact path.
     * The server wraps `typescript/lib/tsserver.js`, resolved
     * from the global install — it does not look in the workspace
     * by default. `typescript@7` (npm `latest` since late 2026)
     * ships no such file, so an install that put 7.x there fails
     * initialize with -32603 even though the server binary itself
     * is present and starts. When the file is missing, install
     * `typescript@6` (which still ships it) and re-check.
     *
     * v0.23.8: the existence check uses Node's own
     * `fs.existsSync`, not `test -f` — the latter reported the
     * file missing on Ko's phone when typescript@6.0.3 was
     * demonstrably installed with a complete lib/ (verified by
     * his `ls` + `npm list -g` output and by the 6.0.3 tarball).
     * The returned path is passed to the server as
     * `tsserver.path`, so the server never has to find it
     * itself. `internal` for tests.
     */
    internal suspend fun ensureTsserver(projectRootPath: String): Result<String> {
        val rootResult = processFactory.runOneShot(
            listOf("npm", "root", "-g"), projectRootPath,
        )
        val root = when (rootResult) {
            is Result.Success -> {
                if (rootResult.value.exitCode != 0) {
                    return Result.Failure(
                        AppError.Unknown(
                            "Could not find the global npm root " +
                                "('npm root -g' failed) — the TypeScript " +
                                "server cannot locate tsserver.",
                        ),
                    )
                }
                rootResult.value.stdout.trim()
            }
            is Result.Failure -> return rootResult
        }
        val tsserverPath = "$root/typescript/lib/tsserver.js"
        suspend fun tsserverExists(): Boolean {
            // Node's own check: `node` demonstrably runs in
            // one-shots (npm is Node); `test -f` proved
            // unreliable in this context (v0.23.8).
            val checked = processFactory.runOneShot(
                listOf(
                    "node", "-e",
                    "process.exit(require('fs').existsSync('$tsserverPath')?0:1)",
                ),
                projectRootPath,
            )
            return checked is Result.Success && checked.value.exitCode == 0
        }
        if (tsserverExists()) return Result.Success(tsserverPath)
        // Missing — most likely typescript@7. Install 6.x over
        // it (npm replaces the package in place) and re-check.
        val installed = processFactory.runOneShot(
            listOf("npm", "install", "-g", "typescript@6"),
            projectRootPath, INSTALL_TIMEOUT_MS,
        )
        when (installed) {
            is Result.Failure -> return installed
            is Result.Success -> {
                if (installed.value.exitCode != 0) {
                    return Result.Failure(
                        AppError.Unknown(
                            "Installing 'typescript@6' failed " +
                                "(exit ${installed.value.exitCode}): " +
                                installed.value.stderr.trim().take(500),
                        ),
                    )
                }
            }
        }
        return if (tsserverExists()) {
            Result.Success(tsserverPath)
        } else {
            Result.Failure(
                AppError.Unknown(
                    "TypeScript 6 is installed but lib/tsserver.js " +
                        "is still missing at $tsserverPath.",
                ),
            )
        }
    }

    private fun onServerExited(definition: LspServerDefinition, projectRootPath: String) {
        if (closed) return // Deliberate shutdown: never restart.
        // Restart only when the manager still owns this server and the
        // crash budget is not spent. Restart is best-effort: a failed
        // restart leaves the server down and ensureServer reports it.
        val handle = synchronized(lock) {
            servers.values.firstOrNull {
                it.definition == definition && it.projectRootPath == projectRootPath
            }
        } ?: return
        synchronized(lock) {
            if (handle.restarts >= MAX_RESTARTS) {
                handle.crashedRepeatedly = true
                handle.client = null
                handle.process = null
                return
            }
            handle.restarts += 1
            handle.client = null
            handle.process = null
        }
        scope.launch {
            startServer(definition, projectRootPath)
        }
    }

    /** Stops every server and releases the manager's scope. */
    fun close() {
        closed = true
        val handles = synchronized(lock) {
            servers.values.toList().also { servers.clear() }
        }
        handles.forEach { it.client?.close() }
        scope.cancel()
    }

    // --- documents -----------------------------------------------------------

    /**
     * Opens [path] in its server (starting the server first when
     * needed). [text] is the current full content; the client uses
     * full-sync, so [changeDocument] re-sends the whole text.
     */
    suspend fun openDocument(path: String, text: String): Result<Unit> {
        val languageId = LspServerRegistry.languageIdForPath(path)
            ?: return Result.Failure(AppError.Unknown("No language server registered for '$path'."))
        val definition = LspServerRegistry.forLanguage(languageId)!!
        when (val ensured = ensureServer(languageId)) {
            is Result.Failure -> return ensured
            is Result.Success -> Unit
        }
        val uri = uriFor(path)
        val handle = synchronized(lock) {
            servers.values.firstOrNull {
                it.definition == definition && it.projectRootPath == projectRoot.path
            }
        }
            ?: return Result.Failure(AppError.Unknown("Language server '${definition.name}' is not running."))
        val client = handle.client
            ?: return Result.Failure(AppError.Unknown("Language server '${definition.name}' is not running."))
        synchronized(lock) {
            handle.openDocuments[uri] = OpenDocument(uri, languageId, 1, text)
        }
        client.didOpen(uri, languageId, 1, text)
        return Result.Success(Unit)
    }

    /** Sends the full new [text] for an already-open document. */
    fun changeDocument(path: String, text: String): Result<Unit> {
        val languageId = LspServerRegistry.languageIdForPath(path)
            ?: return Result.Failure(AppError.Unknown("No language server registered for '$path'."))
        val uri = uriFor(path)
        val handle = synchronized(lock) {
            servers.values.firstOrNull {
                it.projectRootPath == projectRoot.path && it.definition.languageIds.contains(languageId)
            }
        }
        val doc = handle?.openDocuments?.get(uri)
            ?: return Result.Failure(AppError.Unknown("Document is not open in a language server: $path"))
        val client = handle.client
            ?: return Result.Failure(AppError.Unknown("Language server is not running."))
        synchronized(lock) { doc.version += 1 }
        client.didChange(uri, doc.version, text)
        synchronized(lock) { doc.text = text }
        return Result.Success(Unit)
    }

    /** Closes a document in its server; the server keeps running. */
    fun closeDocument(path: String): Result<Unit> {
        val uri = uriFor(path)
        val (handle, client) = synchronized(lock) {
            val h = servers.values.firstOrNull { it.openDocuments.containsKey(uri) }
            h to h?.client
        }
        if (handle == null || client == null) {
            return Result.Failure(AppError.Unknown("Document is not open in a language server: $path"))
        }
        synchronized(lock) { handle.openDocuments.remove(uri) }
        client.didClose(uri)
        return Result.Success(Unit)
    }

    // --- language features (UI calls these; the bridge wires diagnostics only) ---

    private fun clientFor(path: String): Result<LspClient> {
        val languageId = LspServerRegistry.languageIdForPath(path)
            ?: return Result.Failure(AppError.Unknown("No language server registered for '$path'."))
        val handle = synchronized(lock) {
            servers.values.firstOrNull {
                it.projectRootPath == projectRoot.path && it.definition.languageIds.contains(languageId)
            }
        }
        val client = handle?.client
            ?: return Result.Failure(
                AppError.Unknown(
                    "No language server running for '$languageId'. Call ensureServer first.",
                ),
            )
        return Result.Success(client)
    }

    suspend fun completion(path: String, line: Int, character: Int): Result<List<String>> {
        val client = when (val c = clientFor(path)) {
            is Result.Success -> c.value
            is Result.Failure -> return c
        }
        return client.completion(uriFor(path), line, character)
    }

    suspend fun hover(path: String, line: Int, character: Int): Result<String?> {
        val client = when (val c = clientFor(path)) {
            is Result.Success -> c.value
            is Result.Failure -> return c
        }
        return client.hover(uriFor(path), line, character)
    }

    suspend fun definition(path: String, line: Int, character: Int): Result<List<LspLocation>> {
        val client = when (val c = clientFor(path)) {
            is Result.Success -> c.value
            is Result.Failure -> return c
        }
        return client.definition(uriFor(path), line, character)
    }

    suspend fun references(path: String, line: Int, character: Int): Result<List<LspLocation>> {
        val client = when (val c = clientFor(path)) {
            is Result.Success -> c.value
            is Result.Failure -> return c
        }
        return client.references(uriFor(path), line, character)
    }

    suspend fun formatting(path: String): Result<List<LspTextEdit>> {
        val client = when (val c = clientFor(path)) {
            is Result.Success -> c.value
            is Result.Failure -> return c
        }
        return client.formatting(uriFor(path))
    }

    suspend fun rename(path: String, line: Int, character: Int, newName: String): Result<Map<String, List<LspTextEdit>>> {
        val client = when (val c = clientFor(path)) {
            is Result.Success -> c.value
            is Result.Failure -> return c
        }
        return client.rename(uriFor(path), line, character, newName)
    }
}
