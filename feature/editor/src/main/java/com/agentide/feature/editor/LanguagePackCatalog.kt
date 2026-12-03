package com.agentide.feature.editor

/**
 * A downloadable TextMate grammar pack (v0.24.0, Ko: install
 * a language that is not built in, like VS Code).
 *
 * Every entry was verified on 2026-12-03: the grammar URL
 * returns HTTP 200 and the `scopeName` below is the one in
 * the downloaded file (never guessed). Extensions come from
 * the vscode extension's package.json
 * (`contributes.languages[].extensions`, lowercased, no dot);
 * `fileNames` are the extensionless filenames vscode maps to
 * the language (Dockerfile, Makefile, ...).
 *
 * NOT in this catalog, on purpose:
 * - Rust / Go: already built in (APK assets, source.rust /
 *   source.go) — Ko's priority languages, no download needed.
 * - ini: already built in (source.ini).
 * - YAML: the official vscode grammar includes
 *   `source.yaml.1.2` / `source.yaml.embedded`, which are
 *   separate grammars this file does not contain — it loads
 *   but never highlights anything (see
 *   LanguagePackGrammarTest). Excluded until a self-contained
 *   YAML grammar is found.
 * - Dart / Vue / Svelte: 404 at the guessed vscode paths.
 */
data class LanguagePack(
    val id: String,
    val displayName: String,
    /** Lowercase extensions, no dot. */
    val extensions: List<String>,
    /** Lowercase exact filenames (no extension), e.g. "dockerfile". */
    val fileNames: List<String> = emptyList(),
    val scopeName: String,
    val grammarUrl: String,
    /** File name under language-packs/, e.g. "lua.tmLanguage.json". */
    val fileName: String,
)

object LanguagePackCatalog {

    private const val VSCODE_BASE =
        "https://raw.githubusercontent.com/microsoft/vscode/main/extensions"

    val packs: List<LanguagePack> = listOf(
        LanguagePack(
            id = "lua",
            displayName = "Lua",
            extensions = listOf("lua"),
            scopeName = "source.lua",
            grammarUrl = "$VSCODE_BASE/lua/syntaxes/lua.tmLanguage.json",
            fileName = "lua.tmLanguage.json",
        ),
        LanguagePack(
            id = "perl",
            displayName = "Perl",
            extensions = listOf("pl", "pm", "pod", "t", "psgi"),
            scopeName = "source.perl",
            grammarUrl = "$VSCODE_BASE/perl/syntaxes/perl.tmLanguage.json",
            fileName = "perl.tmLanguage.json",
        ),
        LanguagePack(
            id = "powershell",
            displayName = "PowerShell",
            extensions = listOf("ps1", "psm1", "psd1", "pssc", "psrc"),
            scopeName = "source.powershell",
            grammarUrl = "$VSCODE_BASE/powershell/syntaxes/powershell.tmLanguage.json",
            fileName = "powershell.tmLanguage.json",
        ),
        LanguagePack(
            id = "ruby",
            displayName = "Ruby",
            extensions = listOf("rb", "rbx", "rjs", "gemspec", "rake", "ru", "erb", "podspec", "rbi"),
            fileNames = listOf("rakefile", "gemfile"),
            scopeName = "source.ruby",
            grammarUrl = "$VSCODE_BASE/ruby/syntaxes/ruby.tmLanguage.json",
            fileName = "ruby.tmLanguage.json",
        ),
        LanguagePack(
            id = "sql",
            displayName = "SQL",
            extensions = listOf("sql", "dsql"),
            scopeName = "source.sql",
            grammarUrl = "$VSCODE_BASE/sql/syntaxes/sql.tmLanguage.json",
            fileName = "sql.tmLanguage.json",
        ),
        LanguagePack(
            id = "groovy",
            displayName = "Groovy",
            extensions = listOf("groovy", "gvy", "gradle", "jenkinsfile", "nf"),
            fileNames = listOf("jenkinsfile"),
            scopeName = "source.groovy",
            grammarUrl = "$VSCODE_BASE/groovy/syntaxes/groovy.tmLanguage.json",
            fileName = "groovy.tmLanguage.json",
        ),
        LanguagePack(
            id = "clojure",
            displayName = "Clojure",
            extensions = listOf("clj", "cljs", "cljc", "cljx", "clojure", "edn"),
            scopeName = "source.clojure",
            grammarUrl = "$VSCODE_BASE/clojure/syntaxes/clojure.tmLanguage.json",
            fileName = "clojure.tmLanguage.json",
        ),
        LanguagePack(
            id = "coffeescript",
            displayName = "CoffeeScript",
            extensions = listOf("coffee", "cson", "iced"),
            scopeName = "source.coffee",
            grammarUrl = "$VSCODE_BASE/coffeescript/syntaxes/coffeescript.tmLanguage.json",
            fileName = "coffeescript.tmLanguage.json",
        ),
        LanguagePack(
            id = "pug",
            displayName = "Pug",
            extensions = listOf("pug", "jade"),
            scopeName = "text.pug",
            grammarUrl = "$VSCODE_BASE/pug/syntaxes/pug.tmLanguage.json",
            fileName = "pug.tmLanguage.json",
        ),
        LanguagePack(
            id = "r",
            displayName = "R",
            extensions = listOf("r", "rhistory", "rprofile", "rt"),
            scopeName = "source.r",
            grammarUrl = "$VSCODE_BASE/r/syntaxes/r.tmLanguage.json",
            fileName = "r.tmLanguage.json",
        ),
        LanguagePack(
            id = "make",
            displayName = "Makefile",
            extensions = listOf("mak", "mk"),
            fileNames = listOf("makefile", "gnumakefile"),
            scopeName = "source.makefile",
            grammarUrl = "$VSCODE_BASE/make/syntaxes/make.tmLanguage.json",
            fileName = "make.tmLanguage.json",
        ),
        LanguagePack(
            id = "docker",
            displayName = "Dockerfile",
            extensions = listOf("dockerfile", "containerfile"),
            fileNames = listOf("dockerfile", "containerfile"),
            scopeName = "source.dockerfile",
            grammarUrl = "$VSCODE_BASE/docker/syntaxes/docker.tmLanguage.json",
            fileName = "docker.tmLanguage.json",
        ),
        LanguagePack(
            id = "zig",
            displayName = "Zig",
            extensions = listOf("zig", "zon"),
            scopeName = "source.zig",
            grammarUrl = "https://raw.githubusercontent.com/ziglang/vscode-zig/master/syntaxes/zig.tmLanguage.json",
            fileName = "zig.tmLanguage.json",
        ),
    )

    fun packForId(id: String): LanguagePack? = packs.firstOrNull { it.id == id }

    /** Pack for a file extension (lowercase, no dot), or null. */
    fun packForExtension(extension: String): LanguagePack? {
        val ext = extension.lowercase()
        if (ext.isEmpty()) return null
        return packs.firstOrNull { ext in it.extensions }
    }

    /** Pack for an exact filename (lowercase), e.g. "dockerfile", or null. */
    fun packForFileName(fileName: String): LanguagePack? {
        val name = fileName.lowercase()
        return packs.firstOrNull { name in it.fileNames }
    }

    /** Pack for a file: exact filename first, then extension. */
    fun packForFile(fileName: String): LanguagePack? {
        val base = fileName.substringAfterLast('/')
        return packForFileName(base)
            ?: packForExtension(base.substringAfterLast('.', ""))
    }
}
