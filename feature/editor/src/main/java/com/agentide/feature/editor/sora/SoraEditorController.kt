package com.agentide.feature.editor.sora

import android.content.Context
import com.agentide.editor.bridge.EditorDiagnostic
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.event.TextSizeChangeEvent
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.component.EditorAutoCompletion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the Sora [CodeEditor] and bridges it to the ViewModel
 * (v0.23.0). The editor owns the document text; the ViewModel
 * owns the file, the language server and the find state. The
 * controller is the seam between them:
 *
 * - Editor → ViewModel: every content change (text + cursor)
 *   and every selection change is reported through the
 *   callbacks, so the ViewModel can mark the tab dirty,
 *   autosave, send the text to the language server and
 *   persist the cursor.
 * - ViewModel → editor: [SoraCommand]s (load, format, rename,
 *   find, go-to-definition, completion) are collected from the
 *   [commands] flow and applied to the editor. Changes the
 *   controller applies itself are not reported back — the
 *   ViewModel already knows about them (it issued the command),
 *   so reporting them would re-run the edit pipeline.
 *
 * Created by the screen (`remember`) and bound to the
 * [CodeEditor] the `AndroidView` factory builds. The screen's
 * `update` block calls [update] with the current language,
 * theme, font size and diagnostics; only what changed is
 * applied.
 */
class SoraEditorController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val commands: Flow<SoraCommand>,
    private val onTextChanged: (text: String, line: Int, column: Int, offset: Int) -> Unit,
    private val onSelectionChanged: (line: Int, column: Int, offset: Int) -> Unit,
    private val onTextSizeChanged: (sizePx: Float) -> Unit,
    private val completionProvider: suspend (line: Int, column: Int, prefix: String) -> List<String>?,
) {

    private var editor: CodeEditor? = null
    private var commandsJob: Job? = null

    /** True while the controller applies a command — its events are not reported. */
    private var suppressReports = false

    private var currentLanguage: AgentIdeLanguage? = null
    private var currentScope: String? = null
    private var currentPatches: SoraPatchArgs? = null
    private var currentFontSizePx: Float = -1f
    private var currentTabSize: Int = -1
    private var currentDiagnostics: List<EditorDiagnostic>? = null

    /**
     * True when the editor is actually showing a TextMate
     * language (colours on), false while it is plain text —
     * the screen shows this in the status bar (v0.23.10), so
     * a missing highlight is visible instead of silent: if
     * the bar says "no highlight" the grammar init failed or
     * the file has no scope, not that the colours are subtle.
     */
    private val _highlightActive = MutableStateFlow(false)
    val highlightActive: StateFlow<Boolean> = _highlightActive.asStateFlow()

    /**
     * Whether the editor can undo / redo right now (v0.23.15):
     * the top bar enables the buttons only when the action is
     * possible and greys them otherwise. Read straight from
     * Sora's UndoManager — the ViewModel's text alone cannot
     * tell (an edit undone back to the saved text is still an
     * undoable step). Refreshed on every user edit, every
     * undo/redo, and every programmatic text change.
     */
    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()
    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private fun refreshUndoRedo() {
        val editor = this.editor ?: return
        runCatching {
            _canUndo.value = editor.canUndo()
            _canRedo.value = editor.canRedo()
        }
    }

    /** Background grammar-init job, if one is running. */
    private var initJob: Job? = null

    /**
     * Binds the controller to a [CodeEditor] (called once from
     * the `AndroidView` factory). Sets the initial text + cursor
     * and subscribes to editor events. [pinchMinPx] /
     * [pinchMaxPx] are the pinch-zoom limits in px (6sp..100sp
     * at the device density, from the screen).
     */
    fun attach(
        editor: CodeEditor,
        initialText: String,
        initialLine: Int,
        initialColumn: Int,
        pinchMinPx: Float,
        pinchMaxPx: Float,
    ) {
        this.editor = editor
        configureEditor(editor, pinchMinPx, pinchMaxPx)
        suppressReports = true
        try {
            editor.setText(initialText)
            editor.setSelection(
                clampedLine(initialLine - 1, editor),
                clampedColumn(initialLine - 1, initialColumn - 1, editor),
            )
        } finally {
            suppressReports = false
        }
        editor.subscribeAlways(ContentChangeEvent::class.java) {
            if (suppressReports) return@subscribeAlways
            val cursor = editor.cursor
            onTextChanged(
                editor.text.toString(),
                cursor.leftLine + 1,
                cursor.leftColumn + 1,
                cursor.left,
            )
            refreshUndoRedo()
        }
        editor.subscribeAlways(SelectionChangeEvent::class.java) {
            if (suppressReports) return@subscribeAlways
            val cursor = editor.cursor
            onSelectionChanged(
                cursor.leftLine + 1,
                cursor.leftColumn + 1,
                cursor.left,
            )
        }
        editor.subscribeAlways(TextSizeChangeEvent::class.java) { event ->
            onTextSizeChanged(event.newTextSize)
        }
        refreshUndoRedo()
        commandsJob = scope.launch {
            commands.collect { command -> applyCommand(editor, command) }
        }
    }

    /**
     * Applies the current language, theme, font size, tab size
     * and diagnostics — only the parts that changed since the
     * last call. Called from the screen's `AndroidView` update
     * block on every recomposition, so it must be cheap and
     * idempotent.
     *
     * Order matters (v0.23.10): the colour scheme goes FIRST,
     * so the TextMate theme is already in the registry when
     * the language (and its analyzer) is created — an analyzer
     * built under the empty theme styles every line in the
     * default colour. And when the scheme changes, the
     * analysis is re-run: `setColorScheme` alone only
     * redraws, it does not re-tokenize lines that were
     * already styled under the old theme.
     */
    fun update(
        scope: String?,
        patches: SoraPatchArgs,
        fontSizePx: Float,
        tabSize: Int,
        diagnostics: List<EditorDiagnostic>,
    ) {
        val editor = this.editor ?: return
        if (patches != currentPatches) {
            currentPatches = patches
            editor.setColorScheme(SoraTheme.createColorScheme(context, patches))
            editor.rerunAnalysis()
        }
        if (scope != currentScope) {
            currentScope = scope
            val language = createLanguage(scope)
            currentLanguage = language as? AgentIdeLanguage
            _highlightActive.value = currentLanguage != null
            editor.setEditorLanguage(language)
            currentDiagnostics = null // Re-push after the language change.
        }
        if (fontSizePx != currentFontSizePx) {
            currentFontSizePx = fontSizePx
            editor.setTextSizePx(fontSizePx)
        }
        if (tabSize != currentTabSize) {
            currentTabSize = tabSize
            editor.setTabWidth(tabSize)
            editor.props.deleteMultiSpaces = tabSize
            currentLanguage?.textMateLanguage?.setTabSize(tabSize)
        }
        if (diagnostics != currentDiagnostics) {
            currentDiagnostics = diagnostics
            currentLanguage?.pushDiagnostics(diagnostics, editor.text)
        }
    }

    /**
     * Releases the editor (called from `AndroidView` onRelease).
     * Resets ALL the cached applied-state (v0.23.11): the
     * AndroidView is disposed and recreated whenever the
     * loading spinner shows — opening an empty file, or the
     * first load — and the next editor is a fresh
     * CodeEditor with the DEFAULT scheme (white background)
     * and NO language. The old release() only cleared the
     * language, so update() thought the scheme and language
     * were already applied and skipped both: the new editor
     * stayed white and unhighlighted until a scope change
     * happened to re-apply the language (Ko's v0.23.10
     * report: white bg + "no highlight" on opening a new
     * file, gone after switching tabs and reopening). With
     * the cache cleared, the next editor gets everything
     * applied fresh.
     */
    fun release() {
        commandsJob?.cancel()
        commandsJob = null
        editor?.release()
        editor = null
        currentLanguage = null
        currentScope = null
        currentPatches = null
        currentFontSizePx = -1f
        currentTabSize = -1
        currentDiagnostics = null
        _highlightActive.value = false
        _canUndo.value = false
        _canRedo.value = false
    }

    /**
     * Clamps a 0-based line to the lines the editor actually
     * has (v0.23.10): commands carry the cursor the ViewModel
     * persisted for the tab, and the file may have got shorter
     * since (edited elsewhere, or a different file's cursor) —
     * `CodeEditor.setSelection` throws
     * `StringIndexOutOfBoundsException` past the last line,
     * which crashed the app on Ko's phone (SetText for line 13
     * on a 1-line file).
     */
    private fun clampedLine(line: Int, editor: CodeEditor): Int =
        line.coerceIn(0, (editor.text.lineCount - 1).coerceAtLeast(0))

    /** Clamps a 0-based column to the target line's length. */
    private fun clampedColumn(line: Int, column: Int, editor: CodeEditor): Int {
        val lineLength = runCatching { editor.text.getLine(line).length }.getOrDefault(0)
        return column.coerceIn(0, lineLength)
    }

    private fun configureEditor(editor: CodeEditor, pinchMinPx: Float, pinchMaxPx: Float) {
        editor.setLineNumberEnabled(true)
        editor.setPinLineNumber(true)
        editor.setWordwrap(false)
        // Pinch zoom (Sora built-in). The size change is reported
        // back through TextSizeChangeEvent, so the Settings slider
        // stays in sync.
        editor.setScaleTextSizes(pinchMinPx, pinchMaxPx)
        editor.searcher.isEnsureOccurrenceVisible = true
        editor.getComponent(EditorAutoCompletion::class.java)
            .setEnabledAnimation(true)
    }

    /**
     * Creates the language for a scope. Never throws and
     * never blocks the UI thread on grammar loading (v0.23.1):
     * if the registry is not ready yet, init starts on IO and
     * the editor opens as plain text until it lands, then
     * [applyLanguageAfterInit] swaps the real language in. If
     * init failed, the editor stays plain text — v0.23.9
     * retries the init on the next file open instead of
     * giving up for the session (the old "never retry" rule
     * hid a transient load failure as permanently missing
     * highlighting).
     */
    private fun createLanguage(scopeName: String?): Language {
        if (!SoraLanguage.isInitialized) {
            if (initJob?.isActive != true) {
                initJob = scope.launch {
                    withContext(Dispatchers.IO) {
                        if (SoraLanguage.hasFailed) {
                            SoraLanguage.retryInit(context.assets)
                        } else {
                            SoraLanguage.ensureInitialized(context.assets)
                        }
                    }
                    applyLanguageAfterInit()
                }
            }
        }
        return wrapLanguage(SoraLanguage.createLanguage(scopeName))
    }

    private fun wrapLanguage(base: Language): Language =
        if (base is TextMateLanguage) {
            AgentIdeLanguage(base) { line, column ->
                val prefix = identifierPrefixAt(line, column)
                completionProvider(line, column, prefix)
            }
        } else {
            base
        }

    /**
     * Swaps the real TextMate language in once background
     * init lands. Reads the scope live (v0.23.9): the old
     * version took the scope captured when init started, so
     * switching files while init was still running left the
     * new file plain — the captured scope no longer matched
     * and nobody ever retried for the file on screen.
     * Diagnostics were a no-op on the plain-text language,
     * so they are re-pushed here.
     */
    private fun applyLanguageAfterInit() {
        val editor = this.editor ?: return
        val scopeName = currentScope ?: return
        if (!SoraLanguage.isInitialized) return
        val language = wrapLanguage(SoraLanguage.createLanguage(scopeName))
        currentLanguage = language as? AgentIdeLanguage
        _highlightActive.value = currentLanguage != null
        editor.setEditorLanguage(language)
        currentDiagnostics?.let { currentLanguage?.pushDiagnostics(it, editor.text) }
    }

    /** Identifier prefix at the cursor, for LSP completion filtering. */
    private fun identifierPrefixAt(line: Int, column: Int): String {
        val editor = this.editor ?: return ""
        return runCatching {
            val lineText = editor.text.getLine(line).toString()
            var i = column.coerceIn(0, lineText.length)
            while (i > 0) {
                val c = lineText[i - 1]
                if (c.isLetterOrDigit() || c == '_' || c == '$') i-- else break
            }
            lineText.substring(i, column.coerceIn(0, lineText.length))
        }.getOrDefault("")
    }

    private fun applyCommand(editor: CodeEditor, command: SoraCommand) {
        when (command) {
            is SoraCommand.SetText -> {
                suppressReports = true
                try {
                    if (editor.text.toString() != command.text) {
                        editor.setText(command.text)
                    }
                    val line = clampedLine(command.line - 1, editor)
                    editor.setSelection(
                        line,
                        clampedColumn(line, command.column - 1, editor),
                    )
                } finally {
                    suppressReports = false
                }
                refreshUndoRedo()
            }
            is SoraCommand.SetSelection -> {
                val line = clampedLine(command.line - 1, editor)
                editor.setSelection(
                    line,
                    clampedColumn(line, command.column - 1, editor),
                    true,
                )
            }
            is SoraCommand.SetSelectionRange -> {
                val startLine = clampedLine(command.startLine - 1, editor)
                val endLine = clampedLine(command.endLine - 1, editor)
                editor.setSelectionRegion(
                    startLine,
                    clampedColumn(startLine, command.startColumn - 1, editor),
                    endLine,
                    clampedColumn(endLine, command.endColumn - 1, editor),
                    true,
                )
            }
            is SoraCommand.ReplaceRange -> {
                suppressReports = true
                try {
                    val text = editor.text
                    val start = command.startOffset.coerceIn(0, text.length)
                    val end = command.endOffset.coerceIn(start, text.length)
                    text.replace(start, end, command.newText)
                    val (line, column) = lineColFor(
                        command.cursorOffset.coerceIn(0, text.length),
                        text.toString(),
                    )
                    editor.setSelection(line, column)
                } finally {
                    suppressReports = false
                }
                refreshUndoRedo()
            }
            SoraCommand.RequireCompletion -> {
                editor.getComponent(EditorAutoCompletion::class.java)
                    .requireCompletion()
            }
            SoraCommand.Focus -> {
                editor.requestFocus()
            }
            // Undo/redo (v0.23.5, top bar): the edit is reported
            // back through ContentChangeEvent like a normal edit,
            // so the ViewModel's text stays in sync — no
            // suppressReports here. Sora's UndoManager no-ops
            // when there is nothing to undo/redo.
            SoraCommand.Undo -> {
                editor.undo()
                refreshUndoRedo()
            }
            SoraCommand.Redo -> {
                editor.redo()
                refreshUndoRedo()
            }
        }
    }

    /** 0-based (line, column) for an offset in [text]. */
    private fun lineColFor(offset: Int, text: String): Pair<Int, Int> {
        val safeOffset = offset.coerceIn(0, text.length)
        var line = 0
        var lineStart = 0
        var i = 0
        while (i < safeOffset) {
            if (text[i] == '\n') {
                line++
                lineStart = i + 1
            }
            i++
        }
        return line to (safeOffset - lineStart)
    }
}
