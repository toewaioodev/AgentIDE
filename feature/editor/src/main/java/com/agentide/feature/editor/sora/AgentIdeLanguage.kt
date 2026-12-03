package com.agentide.feature.editor.sora

import android.os.Bundle
import com.agentide.editor.bridge.EditorDiagnostic
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.lang.QuickQuoteHandler
import io.github.rosemoe.sora.lang.analysis.AnalyzeManager
import io.github.rosemoe.sora.lang.analysis.StyleReceiver
import io.github.rosemoe.sora.lang.analysis.StyleUpdateRange
import io.github.rosemoe.sora.lang.brackets.BracketsProvider
import io.github.rosemoe.sora.lang.completion.CompletionCancelledException
import io.github.rosemoe.sora.lang.completion.CompletionPublisher
import io.github.rosemoe.sora.lang.completion.SimpleCompletionItem
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer
import io.github.rosemoe.sora.lang.format.Formatter
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.lang.styling.inlayHint.InlayHintsContainer
import io.github.rosemoe.sora.lang.smartEnter.NewlineHandler
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.text.ContentReference
import io.github.rosemoe.sora.widget.SymbolPairMatch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Sora [Language] for AgentIDE (v0.23.0): a [TextMateLanguage]
 * (highlighting, indent, symbol pairs) with AgentIDE's own LSP
 * client bridged in for completion and diagnostics.
 *
 * - Completion: [requireAutoComplete] first asks the
 *   [completionProvider] (the VM's `LspManager.completion`,
 *   blocking with a 1.5 s timeout on Sora's worker thread,
 *   mirroring soraX's own `LspLanguage`); when the server has
 *   nothing, it falls back to the TextMate identifiers.
 * - Diagnostics: [pushDiagnostics] converts the VM's
 *   [EditorDiagnostic]s (LSP 0-based line/column) to Sora
 *   [DiagnosticRegion]s and hands them to the editor through
 *   the [AnalyzeManager] the editor already owns. The editor's
 *   style delegate only accepts diagnostics from the manager
 *   instance `getAnalyzeManager()` returns, so that instance
 *   is created once and reused.
 * - Hover / rename / go-to-definition stay on the VM's
 *   `LspClient` calls; their results are applied through the
 *   editor controller, not through this language.
 */
class AgentIdeLanguage(
    private val textMate: TextMateLanguage,
    private val completionProvider: suspend (line: Int, column: Int) -> List<String>?,
) : Language {

    /** The TextMate language underneath (tab size, keywords). */
    val textMateLanguage: TextMateLanguage get() = textMate

    private val diagnosticsManager =
        DiagnosticsAnalyzeManager(textMate.analyzeManager)

    override fun getAnalyzeManager(): AnalyzeManager = diagnosticsManager

    override fun getInterruptionLevel(): Int = textMate.interruptionLevel

    override fun requireAutoComplete(
        content: ContentReference,
        position: CharPosition,
        publisher: CompletionPublisher,
        extraArguments: Bundle,
    ) {
        publisher.checkCancelled()
        val lspItems: List<String>? = try {
            runBlocking {
                withTimeoutOrNull(COMPLETION_TIMEOUT_MS) {
                    completionProvider(position.line, position.column)
                }
            }
        } catch (e: CompletionCancelledException) {
            throw e
        } catch (e: Exception) {
            null
        }
        publisher.checkCancelled()
        if (!lspItems.isNullOrEmpty()) {
            val prefixLength = identifierPrefixLength(content, position)
            publisher.addItems(lspItems.map { SimpleCompletionItem(prefixLength, it) })
            publisher.updateList()
            return
        }
        textMate.requireAutoComplete(content, position, publisher, extraArguments)
    }

    override fun getIndentAdvance(
        content: ContentReference,
        line: Int,
        column: Int,
    ): Int = textMate.getIndentAdvance(content, line, column)

    override fun useTab(): Boolean = textMate.useTab()

    override fun getFormatter(): Formatter = textMate.formatter

    override fun getSymbolPairs(): SymbolPairMatch = textMate.symbolPairs

    override fun getNewlineHandlers(): Array<NewlineHandler>? =
        textMate.newlineHandlers

    override fun getQuickQuoteHandler(): QuickQuoteHandler? =
        textMate.quickQuoteHandler

    override fun destroy() {
        textMate.destroy()
    }

    /**
     * Pushes the VM's diagnostics into the editor. [content]
     * is the editor's current text (used to turn LSP
     * line/column into char offsets). Diagnostics that do not
     * map onto the current text are skipped. Call on the main
     * thread; the style delegate posts the redraw itself.
     */
    fun pushDiagnostics(
        diagnostics: List<EditorDiagnostic>,
        content: Content,
    ) {
        val lineCount = content.lineCount
        val regions = diagnostics.mapIndexedNotNull { index, diagnostic ->
            runCatching {
                val startLine = diagnostic.line.coerceIn(0, lineCount - 1)
                val endLine = diagnostic.endLine.coerceIn(0, lineCount - 1)
                val startColumn =
                    diagnostic.column.coerceIn(0, content.getLine(startLine).length)
                val endColumn =
                    diagnostic.endColumn.coerceIn(0, content.getLine(endLine).length)
                val start = content.getCharIndex(startLine, startColumn)
                val end = content.getCharIndex(endLine, endColumn)
                    .coerceAtLeast(start)
                val severity = when (diagnostic.severity) {
                    "error" -> DiagnosticRegion.SEVERITY_ERROR
                    "warning" -> DiagnosticRegion.SEVERITY_WARNING
                    else -> DiagnosticRegion.SEVERITY_TYPO
                }
                DiagnosticRegion(
                    start,
                    end,
                    severity,
                    index.toLong(),
                    DiagnosticDetail(diagnostic.message),
                )
            }.getOrNull()
        }
        diagnosticsManager.setDiagnostics(regions)
    }

    /**
     * Forwards analysis to the TextMate analyzer and injects
     * AgentIDE diagnostics. One instance per language — the
     * editor's style delegate checks identity
     * (`sourceManager == editorLanguage.analyzeManager`).
     *
     * The delegate analyzer reports its styles with ITSELF
     * as the source (`AsyncIncrementalAnalyzeManager` calls
     * `receiver.setStyles(this, styles)`), so handing the
     * editor's receiver straight to the delegate makes the
     * style delegate drop every style update — the source is
     * the inner analyzer, not this wrapper. That was the
     * v0.23.11 highlighting bug: the language was set, the
     * analyzer tokenized, but no span ever reached the
     * renderer, so every file rendered in one colour with no
     * error anywhere. The delegate therefore gets a
     * [RetaggingReceiver] that re-tags every callback's
     * source as this wrapper before passing it on.
     */
    private inner class DiagnosticsAnalyzeManager(
        private val delegate: AnalyzeManager,
    ) : AnalyzeManager {

        @Volatile
        private var receiver: StyleReceiver? = null

        override fun setReceiver(receiver: StyleReceiver?) {
            this.receiver = receiver
            delegate.setReceiver(
                if (receiver == null) null
                else RetaggingReceiver(receiver, this),
            )
        }

        override fun reset(content: ContentReference, extraArguments: Bundle) {
            delegate.reset(content, extraArguments)
        }

        override fun insert(
            start: CharPosition,
            end: CharPosition,
            insertedContent: CharSequence,
        ) {
            delegate.insert(start, end, insertedContent)
        }

        override fun delete(
            start: CharPosition,
            end: CharPosition,
            deletedContent: CharSequence,
        ) {
            delegate.delete(start, end, deletedContent)
        }

        override fun rerun() {
            delegate.rerun()
        }

        override fun destroy() {
            delegate.destroy()
        }

        fun setDiagnostics(regions: List<DiagnosticRegion>) {
            val container = DiagnosticsContainer()
            container.setDiagnostics(regions)
            receiver?.setDiagnostics(this, container)
        }
    }

    companion object {
        /** LSP completion wait, mirroring soraX's LspLanguage. */
        private const val COMPLETION_TIMEOUT_MS = 1_500L

        /**
         * How many identifier characters precede the cursor on
         * its line — the prefix a completion item replaces
         * (`SimpleCompletionItem.prefixLength`). The label is
         * inserted over it.
         */
        private fun identifierPrefixLength(
            content: ContentReference,
            position: CharPosition,
        ): Int {
            val lineText = runCatching { content.getLine(position.line) }
                .getOrNull() ?: return 0
            var i = position.column.coerceIn(0, lineText.length)
            var count = 0
            while (i > 0) {
                val c = lineText[i - 1]
                if (c.isLetterOrDigit() || c == '_' || c == '$') {
                    i--
                    count++
                } else {
                    break
                }
            }
            return count
        }
    }
}

/**
 * Re-tags a delegate analyzer's callbacks with the wrapper
 * manager as their source (v0.23.12). Sora's style delegate
 * only accepts styles, diagnostics, inlay hints and bracket
 * providers from the manager instance the language returns
 * (`sourceManager == editorLanguage.analyzeManager`); the
 * inner TextMate analyzer reports with itself as the source,
 * so without this the editor silently drops every style
 * update and the file renders in one colour.
 */
internal class RetaggingReceiver(
    private val downstream: StyleReceiver,
    private val source: AnalyzeManager,
) : StyleReceiver {

    override fun setStyles(sourceManager: AnalyzeManager, styles: Styles?) {
        downstream.setStyles(source, styles)
    }

    override fun setStyles(
        sourceManager: AnalyzeManager,
        styles: Styles?,
        action: Runnable?,
    ) {
        downstream.setStyles(source, styles, action)
    }

    override fun updateStyles(
        sourceManager: AnalyzeManager,
        styles: Styles,
        range: StyleUpdateRange,
    ) {
        downstream.updateStyles(source, styles, range)
    }

    override fun setDiagnostics(
        sourceManager: AnalyzeManager,
        diagnostics: DiagnosticsContainer?,
    ) {
        downstream.setDiagnostics(source, diagnostics)
    }

    override fun setInlayHints(
        sourceManager: AnalyzeManager,
        inlayHints: InlayHintsContainer?,
    ) {
        downstream.setInlayHints(source, inlayHints)
    }

    override fun updateBracketProvider(
        sourceManager: AnalyzeManager,
        provider: BracketsProvider?,
    ) {
        downstream.updateBracketProvider(source, provider)
    }
}
