package com.agentide.feature.editor.sora

import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.provider.FileResolver
import java.io.File
import org.eclipse.tm4e.core.internal.grammar.ScopeStack
import org.eclipse.tm4e.core.internal.theme.Theme
import org.eclipse.tm4e.core.internal.theme.raw.RawThemeReader
import org.eclipse.tm4e.core.registry.IThemeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters

/**
 * Proves the highlighting pipeline end to end on the JVM
 * (v0.23.9 — Ko: no code highlighting in the editor).
 *
 * [SoraLanguagesJsonTest] only runs the definitions reader:
 * it proves `languages.json` parses and the grammar files
 * exist, but it never parses a grammar and never touches a
 * theme. A single malformed `tmLanguage.json` would still
 * fail [GrammarRegistry.loadGrammars] on the phone — and
 * [SoraLanguage.ensureInitialized] swallows that failure, so
 * every file opens as plain text with no visible error.
 * These tests run the REAL full load over the REAL asset
 * files, so that mistake fails the build instead.
 *
 * Order matters: the grammar registry is a process-wide
 * singleton, so the first load does the real parsing and
 * later loads hit the cache. The 1 MB-stack test must run
 * first (NAME_ASCENDING + the `a_` prefix) or it would
 * pass vacuously on the cached grammars.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SoraHighlightingTest {

    private val assetsDir: File by lazy {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "src/main/assets/textmate/languages.json")
            if (candidate.isFile) return@lazy File(dir, "src/main/assets")
            dir = dir.parentFile
        }
        error("textmate/languages.json not found under working dir")
    }

    private val resolver = FileResolver { path ->
        File(assetsDir, path).takeIf { it.isFile }?.inputStream()
    }

    /** Every scope `languages.json` registers. */
    private val allScopes = listOf(
        "source.toml",
        "source.java",
        "source.kotlin",
        "source.python",
        "text.xml",
        "text.html.basic",
        "source.ts",
        "source.tsx",
        "text.html.php",
        "source.php",
        "source.js",
        "source.js.jsx",
        "source.cpp",
        "source.c",
        "source.json",
        "source.ini",
        "source.properties",
        "source.css",
        "source.css.scss",
        "source.css.less",
        "source.go",
        "source.shell",
        "source.rust",
        "text.html.markdown",
    )

    @Test
    fun `full grammar load parses every grammar and creates every language`() {
        val registry = FileProviderRegistry.getInstance()
        registry.addFileProvider(resolver)
        try {
            // The real load: parses every grammar file eagerly.
            GrammarRegistry.getInstance().loadGrammars("textmate/languages.json")
            for (scope in allScopes) {
                val language = TextMateLanguage.create(scope, true)
                assertNotNull("no language for $scope", language)
            }
        } finally {
            registry.removeFileProvider(resolver)
        }
    }

    /**
     * The phone loads the grammars on a Dispatchers.IO worker
     * thread, whose stack is far smaller than the JVM test
     * worker's. If Joni's regex compilation recurses deeper
     * than that stack, the load dies with StackOverflowError
     * on the phone (caught by runCatching → silent plain
     * text) while passing here. Run the same load on a 1 MB
     * stack thread: it must still succeed.
     */
    @Test
    fun `a_full grammar load survives a 1MB stack thread`() {
        val failure = arrayOfNulls<Throwable>(1)
        val thread = Thread(
            null,
            {
                runCatching {
                    val registry = FileProviderRegistry.getInstance()
                    registry.addFileProvider(resolver)
                    try {
                        GrammarRegistry.getInstance()
                            .loadGrammars("textmate/languages.json")
                        for (scope in allScopes) {
                            TextMateLanguage.create(scope, true)
                        }
                    } finally {
                        registry.removeFileProvider(resolver)
                    }
                }.onFailure { failure[0] = it }
            },
            "grammar-load-1mb",
            1024L * 1024L,
        )
        thread.start()
        thread.join()
        assertNull(
            "grammar load failed on a 1MB stack: ${failure[0]}",
            failure[0],
        )
    }

    @Test
    fun `dark theme legacy settings parse into token rules`() {
        val theme = loadTheme("textmate/darcula.json")
        val comment = theme.match(ScopeStack.from("comment"))
        assertNotNull("darcula has no comment rule", comment)
        assertEquals("#707070", theme.getColor(comment!!.foregroundId))
        val string = theme.match(ScopeStack.from("string"))
        assertNotNull("darcula has no string rule", string)
        assertEquals("#6A8759", theme.getColor(string!!.foregroundId))
    }

    @Test
    fun `light theme tokenColors parse into token rules`() {
        val theme = loadTheme("textmate/quietlight.json")
        val comment = theme.match(ScopeStack.from("comment"))
        assertNotNull("quietlight has no comment rule", comment)
        assertEquals("#AAAAAA", theme.getColor(comment!!.foregroundId))
        val string = theme.match(ScopeStack.from("string"))
        assertNotNull("quietlight has no string rule", string)
        assertEquals("#448C27", theme.getColor(string!!.foregroundId))
    }

    /**
     * The gap the v0.23.11 screenshot exposed (Ko: a .tsx
     * file renders all in one colour, status bar shows the
     * language, no "no highlight"): every earlier test proves
     * a PIECE — grammars parse, languages create, themes
     * parse into rules — but none runs the real tokenize
     * path end to end. Run it exactly as the app does:
     * grammars loaded first (warm-up), then the dark theme
     * loaded into the ThemeRegistry (the editor's first
     * update), then a source.tsx language, then tokenize a
     * real line and resolve every span's colour through the
     * registry's theme — the same lookup the editor's colour
     * scheme performs (`TextMateColorScheme.getColor` is
     * `theme.getColor(id - 255)`; the scheme itself cannot
     * be built on the JVM because its superclass's static
     * init touches android.util.SparseIntArray). The string
     * literal must come out darcula green (#6A8759) and the
     * line must not collapse to a single colour — that
     * collapse is the phone's symptom.
     */
    @Test
    fun `z_tokenize tsx line produces coloured spans through the theme`() {
        val registry = FileProviderRegistry.getInstance()
        registry.addFileProvider(resolver)
        try {
            GrammarRegistry.getInstance().loadGrammars("textmate/languages.json")
            // The editor's first update: the dark theme is
            // loaded into the ThemeRegistry (this is what
            // TextMateColorScheme's constructor does).
            val darculaFile = File(assetsDir, "textmate/darcula.json")
            val model = io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel(
                IThemeSource.fromInputStream(
                    darculaFile.inputStream(),
                    darculaFile.name,
                    null,
                ),
            )
            val themeRegistry = io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
                .getInstance()
            themeRegistry.loadTheme(model)
            val language = TextMateLanguage.create("source.tsx", true)
            val analyzer = language.analyzeManager
                as io.github.rosemoe.sora.langs.textmate.TextMateAnalyzer
            val line = "import { Ionicons } from '@expo/vector-icons';"
            val result = analyzer.tokenizeLine(line, null, 0)
            val spans = result.spans
            assertTrue("no spans for tsx line", spans.isNotEmpty())
            val theme = themeRegistry.currentThemeModel.theme
            assertNotNull("registry has no theme", theme)
            val colors = spans.map { span ->
                theme!!.getColor(span.foregroundColorId - 255)
            }
            assertTrue(
                "all spans resolve to one colour (the phone's symptom): $colors",
                colors.toSet().size >= 3,
            )
            // The string literal starts at column 26.
            val stringSpan = spans.last { it.column <= 26 }
            assertEquals(
                "string literal is not darcula green",
                "#6A8759",
                theme!!.getColor(stringSpan.foregroundColorId - 255),
            )
        } finally {
            registry.removeFileProvider(resolver)
        }
    }

    private fun loadTheme(assetPath: String): Theme {
        val file = File(assetsDir, assetPath)
        assertTrue("$assetPath missing", file.isFile)
        val rawTheme = file.inputStream().use { stream ->
            RawThemeReader.readTheme(
                IThemeSource.fromInputStream(stream, file.name, null),
            )
        }
        val rules = Theme.parseTheme(rawTheme)
        assertTrue("$assetPath parsed into no rules", rules.isNotEmpty())
        return Theme.createFromParsedTheme(rules, null)
    }
}
