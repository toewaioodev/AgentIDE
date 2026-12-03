package com.agentide.feature.editor

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.google.gson.Gson
import com.google.gson.JsonObject
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The language-pack store, with a fake downloader (v0.24.0).
 * No network in tests: the "valid" bytes are the real Lua
 * grammar fixture from test resources.
 */
class LanguagePackStoreTest {

    private lateinit var packsDir: File
    private val luaPack = LanguagePackCatalog.packForId("lua")!!
    private val luaBytes: ByteArray by lazy {
        javaClass.classLoader
            .getResourceAsStream("language-packs/lua.tmLanguage.json")!!
            .readBytes()
    }

    private val registrarCalls = mutableListOf<Pair<LanguagePack, File>>()
    private var registrarFailure: Throwable? = null

    private fun store(
        downloader: suspend (String) -> Result<ByteArray>,
    ) = LanguagePackStore(
        packsDir = packsDir,
        downloader = downloader,
        registrar = { pack, languagesJson ->
            registrarFailure?.let { throw it }
            registrarCalls += pack to languagesJson
        },
    )

    @Before
    fun setUp() {
        packsDir = java.nio.file.Files.createTempDirectory("langpacks-test").toFile()
        registrarCalls.clear()
        registrarFailure = null
    }

    @After
    fun tearDown() {
        packsDir.deleteRecursively()
    }

    @Test
    fun `valid grammar installs and writes all three files`() = runTest {
        val result = store { Result.Success(luaBytes) }.install(luaPack)
        assertTrue(result.isSuccess)

        val grammarFile = File(packsDir, "lua.tmLanguage.json")
        assertTrue("grammar file missing", grammarFile.isFile)
        assertTrue("grammar bytes differ", grammarFile.readBytes().contentEquals(luaBytes))

        val installed = LanguagePackStore.readInstalledEntries(packsDir)
        assertEquals(setOf("lua"), installed.keys)
        assertEquals("source.lua", installed.getValue("lua").scopeName)
        assertEquals(listOf("lua"), installed.getValue("lua").extensions)

        val languages = Gson().fromJson(
            File(packsDir, "languages.json").readText(),
            JsonObject::class.java,
        ).getAsJsonArray("languages")
        assertEquals(1, languages.size())
        val entry = languages[0].asJsonObject
        assertEquals(grammarFile.absolutePath, entry.get("grammar").asString)
        assertEquals("lua", entry.get("name").asString)
        assertEquals("source.lua", entry.get("scopeName").asString)

        assertEquals(listOf(luaPack to File(packsDir, "languages.json")), registrarCalls)
    }

    @Test
    fun `second install keeps the first pack`() = runTest {
        val sqlPack = LanguagePackCatalog.packForId("sql")!!
        val sqlBytes = javaClass.classLoader
            .getResourceAsStream("language-packs/sql.tmLanguage.json")!!.readBytes()
        val s = store { url ->
            Result.Success(if (url == sqlPack.grammarUrl) sqlBytes else luaBytes)
        }
        assertTrue(s.install(luaPack).isSuccess)
        assertTrue(s.install(sqlPack).isSuccess)

        val installed = LanguagePackStore.readInstalledEntries(packsDir)
        assertEquals(setOf("lua", "sql"), installed.keys)
        val languages = Gson().fromJson(
            File(packsDir, "languages.json").readText(),
            JsonObject::class.java,
        ).getAsJsonArray("languages")
        assertEquals(2, languages.size())
        assertEquals(2, registrarCalls.size)
    }

    @Test
    fun `non-JSON bytes fail and write nothing`() = runTest {
        val result = store { Result.Success("hello, not json".toByteArray()) }.install(luaPack)
        assertTrue(result.isFailure)
        assertEquals(emptyList<String>(), packsDir.list()?.toList() ?: emptyList<String>())
        assertTrue(registrarCalls.isEmpty())
    }

    @Test
    fun `JSON without scopeName fails and writes nothing`() = runTest {
        val result = store { Result.Success("""{"patterns": []}""".toByteArray()) }.install(luaPack)
        assertTrue(result.isFailure)
        assertEquals(emptyList<String>(), packsDir.list()?.toList() ?: emptyList<String>())
    }

    @Test
    fun `scopeName mismatch fails and writes nothing`() = runTest {
        val result = store { Result.Success(luaBytes) }
            .install(luaPack.copy(scopeName = "source.not-lua"))
        assertTrue(result.isFailure)
        assertFalse(File(packsDir, "lua.tmLanguage.json").exists())
    }

    @Test
    fun `download failure fails and writes nothing`() = runTest {
        val result = store { Result.Failure(AppError.Network("no network")) }.install(luaPack)
        assertTrue(result.isFailure)
        assertEquals(emptyList<String>(), packsDir.list()?.toList() ?: emptyList<String>())
    }

    @Test
    fun `registrar failure rolls everything back`() = runTest {
        registrarFailure = IllegalStateException("tm4e refused the grammar")
        val result = store { Result.Success(luaBytes) }.install(luaPack)
        assertTrue(result.isFailure)
        assertFalse(File(packsDir, "lua.tmLanguage.json").exists())
        assertFalse(File(packsDir, "installed.json").exists())
        assertFalse(File(packsDir, "languages.json").exists())
    }

    @Test
    fun `corrupt installed json refuses to install and changes nothing`() = runTest {
        File(packsDir, "installed.json").writeText("{ not json")
        val result = store { Result.Success(luaBytes) }.install(luaPack)
        assertTrue(result.isFailure)
        assertEquals("{ not json", File(packsDir, "installed.json").readText())
        assertFalse(File(packsDir, "lua.tmLanguage.json").exists())
    }
}
