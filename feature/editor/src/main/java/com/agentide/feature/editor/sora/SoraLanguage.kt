package com.agentide.feature.editor.sora

import android.content.res.AssetManager
import android.util.Log
import com.agentide.feature.editor.LanguagePack
import com.agentide.feature.editor.LanguagePackCatalog
import com.agentide.feature.editor.LanguagePackStore
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * TextMate language setup for the Sora editor (v0.23.0,
 * hardened in v0.23.1).
 *
 * Grammars are assets, as in Xed-Editor: the registry reads
 * `textmate/languages.json` and each grammar is loaded from
 * `feature/editor/src/main/assets/textmate/`.
 *
 * `languages.json` MUST be an object with a `"languages"`
 * array — [LanguageDefinitionReader] parses it as
 * `LanguageDefinitionList` (`@SerializedName("languages")`).
 * v0.23.0 shipped it as a bare array and the editor crashed
 * on open (Gson: Expected BEGIN_OBJECT but was BEGIN_ARRAY).
 *
 * Loading reads ALL 24 grammar files eagerly (~3 MB —
 * `IGrammarSource.fromInputStream` slurps each stream), so
 * it must run on IO, never on the UI thread. Call
 * [initGrammarRegistry] once (from the app, on IO) before the
 * first [createLanguage].
 *
 * Hard rule (v0.23.1): a grammar problem must NEVER crash
 * the editor. [ensureInitialized] swallows failures and
 * records them; [createLanguage] returns [EmptyLanguage]
 * (plain text) when the registry is not ready. The editor
 * opens unhighlighted instead of crashing.
 */
object SoraLanguage {

    private const val TAG = "SoraLanguage"

    private val initMutex = Mutex()
    @Volatile
    private var initialized = false

    /** True after a load attempt failed — [retryInit] clears it for the next attempt. */
    @Volatile
    private var initFailed = false

    /** True once the registry loaded successfully. */
    val isInitialized: Boolean get() = initialized

    /** True after a load attempt failed. */
    val hasFailed: Boolean get() = initFailed

    /**
     * Registers the asset file provider and loads
     * `textmate/languages.json` (v0.23.0). Blocking — reads
     * all grammar files eagerly, so call only on IO (or from
     * the controller's background init). Idempotent; a
     * failure is logged and recorded, never thrown.
     */
    fun ensureInitialized(assets: AssetManager) {
        if (initialized || initFailed) return
        synchronized(this) {
            if (initialized || initFailed) return
            runCatching {
                FileProviderRegistry.getInstance()
                    .addFileProvider(AssetsFileResolver(assets))
                GrammarRegistry.getInstance()
                    .loadGrammars("textmate/languages.json")
            }.onSuccess {
                initialized = true
            }.onFailure { error ->
                initFailed = true
                Log.e(TAG, "Failed to load TextMate grammars; editor falls back to plain text", error)
            }
        }
    }

    suspend fun initGrammarRegistry(assets: AssetManager) {
        if (initialized || initFailed) return
        initMutex.withLock {
            if (initialized || initFailed) return
            runCatching {
                withContext(Dispatchers.IO) {
                    FileProviderRegistry.getInstance()
                        .addFileProvider(AssetsFileResolver(assets))
                    GrammarRegistry.getInstance()
                        .loadGrammars("textmate/languages.json")
                }
            }.onSuccess {
                initialized = true
            }.onFailure { error ->
                initFailed = true
                Log.e(TAG, "Failed to load TextMate grammars; editor falls back to plain text", error)
            }
        }
    }

    /**
     * Retries a failed init (v0.23.9): clears [initFailed]
     * and runs [ensureInitialized] again. The old rule was
     * "never retry in-process", which turned one transient
     * load failure (slow phone, asset read hiccup) into
     * permanently missing highlighting for the whole session
     * with no visible error — exactly the failure Ko
     * reported. Call only on IO; the load parses all
     * grammar files eagerly.
     */
    fun retryInit(assets: AssetManager) {
        synchronized(this) { initFailed = false }
        ensureInitialized(assets)
    }

    /** File extension (lowercase, no dot) -> TextMate scope. */
    private val scopesByExtension: Map<String, String> = mapOf(
        "kt" to "source.kotlin",
        "kts" to "source.kotlin",
        "py" to "source.python",
        "ts" to "source.ts",
        "tsx" to "source.tsx",
        "js" to "source.js",
        "jsx" to "source.js.jsx",
        "mjs" to "source.js",
        "cjs" to "source.js",
        "json" to "source.json",
        "jsonc" to "source.json",
        "html" to "text.html.basic",
        "htm" to "text.html.basic",
        "php" to "text.html.php",
        "css" to "source.css",
        "scss" to "source.css.scss",
        "less" to "source.css.less",
        "java" to "source.java",
        "c" to "source.c",
        "h" to "source.c",
        "cpp" to "source.cpp",
        "cc" to "source.cpp",
        "hpp" to "source.cpp",
        "go" to "source.go",
        "rs" to "source.rust",
        "md" to "text.html.markdown",
        "markdown" to "text.html.markdown",
        "xml" to "text.xml",
        "toml" to "source.toml",
        "ini" to "source.ini",
        "properties" to "source.properties",
        "sh" to "source.shell",
        "bash" to "source.shell",
        "zsh" to "source.shell",
    )

    fun scopeForFileName(fileName: String): String? {
        val base = fileName.substringAfterLast('/')
        val lower = base.lowercase()
        // Exact filename first ("Dockerfile", "Makefile") —
        // extensionless files never reach the map below.
        userScopes[lower]?.let { return it }
        val ext = base.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return null
        return userScopes[ext] ?: scopesByExtension[ext]
    }

    /**
     * User-installed scopes (v0.24.0): extension or exact
     * filename (lowercase) -> TextMate scope, from
     * [LanguagePackStore]. Checked before the built-in map,
     * so an installed pack wins on a collision; the built-ins
     * (Rust, Go, ini, ...) are never shadowed by the catalog
     * because the catalog excludes them.
     */
    private val userScopes = ConcurrentHashMap<String, String>()

    /** Registers [pack]'s extensions + filenames in the user map. */
    fun registerUserPack(pack: LanguagePack) {
        for (ext in pack.extensions) userScopes[ext.lowercase()] = pack.scopeName
        for (name in pack.fileNames) userScopes[name.lowercase()] = pack.scopeName
    }

    /** Test-only: clears the user map (the registry is process-wide). */
    internal fun clearUserScopesForTest() {
        userScopes.clear()
    }

    /**
     * Registers a freshly installed pack and loads the user
     * `languages.json` (additive — already-loaded packs are
     * skipped by name). Called by the store after a successful
     * install, on IO. Never throws.
     */
    fun registerInstalledPack(pack: LanguagePack, languagesJsonFile: File) {
        registerUserPack(pack)
        runCatching {
            GrammarRegistry.getInstance().loadGrammars(languagesJsonFile.absolutePath)
        }.onFailure { Log.e(TAG, "Failed to load installed grammars", it) }
    }

    /**
     * Restores installed packs at startup (v0.24.0): reads
     * `installed.json`, re-registers the user scopes, and
     * loads the user `languages.json` if it exists. Same hard
     * rule as the built-in init — a grammar problem must NEVER
     * crash the editor, so every failure is swallowed + logged.
     * Call after [ensureInitialized] (the built-ins); a missing
     * packs dir is a normal first run, not an error.
     */
    fun loadUserGrammars(packsDir: File) {
        runCatching {
            val entries = LanguagePackStore.readInstalledEntries(packsDir)
            for ((id, entry) in entries) {
                val pack = LanguagePackCatalog.packForId(id)
                if (pack != null) {
                    registerUserPack(pack)
                } else {
                    // No longer in the catalog: still honour
                    // the stored extensions + scope.
                    for (ext in entry.extensions) userScopes[ext.lowercase()] = entry.scopeName
                    for (name in entry.fileNames) userScopes[name.lowercase()] = entry.scopeName
                }
            }
            val languagesJson = File(packsDir, LanguagePackStore.LANGUAGES_JSON)
            if (languagesJson.isFile) {
                runCatching {
                    GrammarRegistry.getInstance().loadGrammars(languagesJson.absolutePath)
                }.onFailure { Log.e(TAG, "Failed to load installed grammars at startup", it) }
            }
        }.onFailure { Log.e(TAG, "Failed to restore installed language packs", it) }
    }

    /**
     * Language id for a file name — the same mapping the old
     * regex highlighter used. The id drives the formatter
     * ([formatterKindFor]) and the status bar; the TextMate
     * scope above drives highlighting. Unknown → "plaintext".
     */
    fun languageIdForFileName(fileName: String): String =
        when (fileName.substringAfterLast('.', "").lowercase()) {
            "kt", "kts" -> "kotlin"
            "java" -> "java"
            "py" -> "python"
            "js" -> "javascript"
            "ts" -> "typescript"
            "tsx" -> "typescriptreact"
            "jsx" -> "javascriptreact"
            "json" -> "json"
            "html", "htm" -> "html"
            "css" -> "css"
            "rs" -> "rust"
            "go" -> "go"
            "php" -> "php"
            "md" -> "markdown"
            "xml" -> "xml"
            "sh" -> "shell"
            "toml" -> "toml"
            "yaml", "yml" -> "yaml"
            else -> "plaintext"
        }

    /**
     * Creates the language for a scope, or [EmptyLanguage]
     * (plain text, no highlight) when the scope is unknown,
     * the registry is not ready, or creating the TextMate
     * language fails. Never throws — the editor must open
     * even with broken grammars (v0.23.1).
     * `collectIdentifiers = true` gives identifier completion
     * for free.
     */
    fun createLanguage(scope: String?): Language {
        if (scope == null || !initialized || initFailed) return EmptyLanguage()
        return runCatching { TextMateLanguage.create(scope, true) }
            .onFailure { Log.e(TAG, "Failed to create TextMate language for $scope", it) }
            .getOrDefault(EmptyLanguage())
    }
}
