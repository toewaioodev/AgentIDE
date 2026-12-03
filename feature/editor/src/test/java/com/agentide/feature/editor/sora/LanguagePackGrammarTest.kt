package com.agentide.feature.editor.sora

import com.agentide.feature.editor.LanguagePackCatalog
import io.github.rosemoe.sora.langs.textmate.TextMateAnalyzer
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import java.io.File
import org.eclipse.tm4e.core.registry.IThemeSource
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Proves every catalog grammar REALLY highlights (v0.24.0):
 * each fixture is loaded through the real
 * [GrammarRegistry.loadGrammars] (the exact path the store's
 * registrar uses on the phone) and a sample line is tokenized
 * through the real analyzer + darcula theme. A grammar that
 * only parses but never matches anything fails here — that is
 * exactly the YAML trap (see below).
 *
 * The registry is process-wide and additive, so packs loaded
 * here stay loaded for later tests in this JVM; names/scopes
 * never collide with the built-ins.
 */
class LanguagePackGrammarTest {

    private val assetsDir: File by lazy {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "src/main/assets/textmate/languages.json")
            if (candidate.isFile) return@lazy File(dir, "src/main/assets")
            dir = dir.parentFile
        }
        error("textmate/languages.json not found under working dir")
    }

    /** Pack id -> a line rich in that language's tokens. */
    private val sampleLines = mapOf(
        "lua" to "local x = \"hello\" -- comment",
        "perl" to "my \$x = 1; # comment",
        "powershell" to "\$x = \"hello\" # comment",
        "ruby" to "def foo(x) # comment",
        "sql" to "SELECT * FROM users WHERE id = 1;",
        "groovy" to "def x = \"hello\" // comment",
        "clojure" to "(defn foo [x] (+ x 1))",
        "coffeescript" to "x = (a) -> a + 1 # comment",
        "pug" to "div.class#id Hello",
        "r" to "x <- c(1, 2, 3) # comment",
        "make" to "target: deps",
        "docker" to "FROM ubuntu:22.04 AS base",
        "zig" to "const x: u32 = 42; // comment",
    )

    @Test
    fun `every catalog grammar loads and tokenizes a sample line`() {
        loadDarculaTheme()
        val failures = mutableListOf<String>()
        for (pack in LanguagePackCatalog.packs) {
            val line = sampleLines[pack.id]
                ?: return fail("no sample line for pack ${pack.id}")
            runCatching { tokenizePack(pack.id, pack.scopeName, line) }
                .onFailure { failures += "${pack.id}: ${it.message}" }
        }
        assertTrue(
            "catalog grammars that did not highlight:\n" + failures.joinToString("\n"),
            failures.isEmpty(),
        )
    }

    /**
     * The YAML trap (v0.24.0): the official vscode YAML
     * grammar's top patterns only `include` the
     * `source.yaml.1.2` / `source.yaml.embedded` grammars,
     * which this file does not contain — so it loads fine
     * but tokenizes every line as a single root-scope span
     * (no highlighting at all). That is why YAML is NOT in
     * the catalog. This test pins the behaviour: if a future
     * vscode YAML grammar ever becomes self-contained, this
     * test fails and YAML can join the catalog.
     */
    @Test
    fun `yaml grammar loads but never highlights`() {
        loadDarculaTheme()
        val outcome = tokenizePackRaw("yaml", "source.yaml", "key: value # comment")
        assertTrue(
            "YAML unexpectedly highlights now (${outcome.spans} spans, " +
                "${outcome.colors} colours) — it can join the catalog",
            outcome.colors <= 1,
        )
    }

    private data class TokenizeOutcome(val spans: Int, val colors: Int)

    /**
     * Loads one fixture grammar through the real registry and
     * tokenizes [line]; returns the span count and the number
     * of distinct colours the spans resolve to through darcula.
     */
    private fun tokenizePack(id: String, scope: String, line: String): Int {
        val outcome = tokenizePackRaw(id, scope, line)
        assertTrue("no spans for $id line", outcome.spans > 0)
        assertTrue(
            "$id line collapsed to one colour — the grammar matches nothing",
            outcome.colors >= 2,
        )
        return outcome.colors
    }

    private fun tokenizePackRaw(id: String, scope: String, line: String): TokenizeOutcome {
        val dir = java.nio.file.Files.createTempDirectory("pack-$id").toFile()
        try {
            val bytes = javaClass.classLoader
                .getResourceAsStream("language-packs/$id.tmLanguage.json")!!
                .readBytes()
            val grammarFile = File(dir, "$id.tmLanguage.json")
            grammarFile.writeBytes(bytes)
            val languagesJson = File(dir, "languages.json")
            languagesJson.writeText(
                """{"languages": [{"grammar": "${grammarFile.absolutePath}", "name": "$id", "scopeName": "$scope"}]}""",
            )
            GrammarRegistry.getInstance().loadGrammars(languagesJson.absolutePath)
            val language = TextMateLanguage.create(scope, true)
            val analyzer = language.analyzeManager as TextMateAnalyzer
            val result = analyzer.tokenizeLine(line, null, 0)
            val spans = result.spans
            val theme = ThemeRegistry.getInstance().currentThemeModel.theme
                ?: error("no theme loaded")
            val colors = spans.map { theme.getColor(it.foregroundColorId - 255) }
            return TokenizeOutcome(spans.size, colors.toSet().size)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun loadDarculaTheme() {
        val darculaFile = File(assetsDir, "textmate/darcula.json")
        val model = ThemeModel(
            IThemeSource.fromInputStream(darculaFile.inputStream(), darculaFile.name, null),
        )
        ThemeRegistry.getInstance().loadTheme(model)
    }
}
