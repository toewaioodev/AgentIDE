package com.agentide.feature.editor

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.feature.editor.sora.SoraLanguage
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Downloads and installs [LanguagePack] grammars (v0.24.0, Ko:
 * install a language that is not built in, like VS Code).
 *
 * Layout under `packsDir` (`filesDir/language-packs`):
 * - `<id>.tmLanguage.json` — the downloaded grammar.
 * - `installed.json` — pack id → extensions + fileNames +
 *   scopeName + fileName (the record `languages.json` is
 *   rebuilt from).
 * - `languages.json` — the `LanguageDefinitionReader` schema
 *   (object with a "languages" array; `grammar` is the
 *   ABSOLUTE path, resolved by `FileResolver.DEFAULT`).
 *
 * The downloader is injectable so unit tests run with a fake
 * (no network in tests). JSON is Gson, not org.json —
 * org.json is stubbed in JVM unit tests (android.jar throws
 * "Stub!") while Gson is real on both JVM and Android (tm4e
 * already depends on it).
 *
 * A failed download or an invalid grammar leaves the previous
 * state untouched and returns a failure — never a crash, never
 * a half-install (grammar + records are written via temp
 * files + rename, and a registrar failure rolls everything
 * back).
 */
class LanguagePackStore(
    private val packsDir: File,
    private val downloader: suspend (String) -> Result<ByteArray>,
    private val registrar: (LanguagePack, File) -> Unit = { pack, languagesJson ->
        SoraLanguage.registerInstalledPack(pack, languagesJson)
    },
    /** Injectable so tests can run the file IO on the test dispatcher. */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val gson = Gson()

    /** One installed pack, as recorded in `installed.json`. */
    data class InstalledEntry(
        val extensions: List<String>,
        val fileNames: List<String>,
        val scopeName: String,
        val fileName: String,
    )

    fun installedJsonFile(): File = File(packsDir, INSTALLED_JSON)

    fun languagesJsonFile(): File = File(packsDir, LANGUAGES_JSON)

    fun grammarFile(pack: LanguagePack): File = File(packsDir, pack.fileName)

    /**
     * Downloads [pack]'s grammar, validates it, writes the
     * grammar + records, and registers it with Sora. Returns
     * the pack on success, a failure otherwise.
     */
    suspend fun install(pack: LanguagePack): Result<LanguagePack> =
        withContext(ioDispatcher) {
            val bytes = when (val downloaded = downloader(pack.grammarUrl)) {
                is Result.Success -> downloaded.value
                is Result.Failure -> return@withContext Result.Failure(downloaded.error)
            }
            val scopeName = parseScopeName(bytes)
            if (scopeName == null) {
                return@withContext Result.Failure(
                    AppError.Unknown(
                        "Downloaded grammar for ${pack.displayName} is not a valid TextMate grammar (no scopeName).",
                    ),
                )
            }
            if (scopeName != pack.scopeName) {
                return@withContext Result.Failure(
                    AppError.Unknown(
                        "Downloaded grammar for ${pack.displayName} has scope $scopeName, expected ${pack.scopeName} — the upstream file changed.",
                    ),
                )
            }
            runCatching { packsDir.mkdirs() }.onFailure {
                return@withContext Result.Failure(
                    AppError.Unknown("Could not create the language-packs folder.", it),
                )
            }
            val previousInstalled = installedJsonFile().takeIf { it.isFile }?.readBytes()
            val previousLanguages = languagesJsonFile().takeIf { it.isFile }?.readBytes()
            val installed = try {
                readInstalled()
            } catch (e: Exception) {
                return@withContext Result.Failure(
                    AppError.Unknown("Installed language list is corrupt; refusing to change it.", e),
                )
            }
            val grammarFile = grammarFile(pack)
            val rollback = {
                runCatching { grammarFile.delete() }
                restoreOrDelete(installedJsonFile(), previousInstalled)
                restoreOrDelete(languagesJsonFile(), previousLanguages)
            }
            try {
                writeAtomically(grammarFile, bytes)
                val updated = installed.toMutableMap()
                updated[pack.id] = InstalledEntry(
                    extensions = pack.extensions,
                    fileNames = pack.fileNames,
                    scopeName = pack.scopeName,
                    fileName = pack.fileName,
                )
                writeAtomically(installedJsonFile(), gson.toJson(updated).toByteArray(Charsets.UTF_8))
                writeAtomically(languagesJsonFile(), buildLanguagesJson(updated).toByteArray(Charsets.UTF_8))
                runCatching { registrar(pack, languagesJsonFile()) }.onFailure { error ->
                    rollback()
                    return@withContext Result.Failure(
                        AppError.Unknown("Could not load the ${pack.displayName} grammar.", error),
                    )
                }
            } catch (e: Exception) {
                rollback()
                return@withContext Result.Failure(
                    AppError.Unknown("Could not install ${pack.displayName}.", e),
                )
            }
            Result.Success(pack)
        }

    /** Packs recorded in `installed.json` (unknown ids skipped). */
    fun installedPacks(): List<LanguagePack> =
        runCatching { readInstalled().keys.mapNotNull { LanguagePackCatalog.packForId(it) } }
            .getOrDefault(emptyList())

    /** `scopeName` from grammar bytes, or null when not valid JSON / no scope. */
    internal fun parseScopeName(bytes: ByteArray): String? =
        runCatching {
            gson.fromJson(String(bytes, Charsets.UTF_8), JsonObject::class.java)
                .get("scopeName")?.takeIf { it.isJsonPrimitive }?.asString
        }.getOrNull()

    private fun readInstalled(): Map<String, InstalledEntry> =
        readInstalledEntries(packsDir)

    /** `languages.json` for [installed], in the reader's schema. */
    internal fun buildLanguagesJson(installed: Map<String, InstalledEntry>): String {
        val root = JsonObject()
        val languages = com.google.gson.JsonArray()
        for ((id, entry) in installed.entries.sortedBy { it.key }) {
            val item = JsonObject()
            item.addProperty("grammar", File(packsDir, entry.fileName).absolutePath)
            item.addProperty("name", id)
            item.addProperty("scopeName", entry.scopeName)
            languages.add(item)
        }
        root.add("languages", languages)
        return gson.toJson(root)
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(target)) {
            runCatching { temp.delete() }
            throw IllegalStateException("Could not write ${target.name}")
        }
    }

    private fun restoreOrDelete(file: File, previousBytes: ByteArray?) {
        runCatching {
            if (previousBytes == null) file.delete()
            else file.writeBytes(previousBytes)
        }
    }

    companion object {
        /** Folder under filesDir holding installed packs. */
        const val DIR_NAME = "language-packs"
        const val INSTALLED_JSON = "installed.json"
        const val LANGUAGES_JSON = "languages.json"

        /** Entries of a packs dir's `installed.json` (empty when missing). */
        fun readInstalledEntries(packsDir: File): Map<String, InstalledEntry> {
            val file = File(packsDir, INSTALLED_JSON)
            if (!file.isFile) return emptyMap()
            val type = object : TypeToken<Map<String, InstalledEntry>>() {}.type
            return Gson().fromJson(file.readText(Charsets.UTF_8), type) ?: emptyMap()
        }
    }
}

/**
 * Production downloader (v0.24.0): plain OkHttp GET, no
 * caching — a grammar is tens of KB and installs are rare.
 */
class OkHttpLanguagePackDownloader(
    private val client: OkHttpClient = OkHttpClient(),
) {
    suspend operator fun invoke(url: String): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder().url(url).build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext Result.Failure(
                            AppError.Network("Download failed: HTTP ${response.code}."),
                        )
                    }
                    val body = response.body?.bytes()
                        ?: return@withContext Result.Failure(
                            AppError.Network("Download failed: empty response."),
                        )
                    Result.Success(body)
                }
            }.getOrElse { error ->
                Result.Failure(AppError.Network("Download failed: ${error.message}"))
            }
        }
}
