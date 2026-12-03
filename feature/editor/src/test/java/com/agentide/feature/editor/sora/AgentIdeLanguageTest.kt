package com.agentide.feature.editor.sora

import android.os.Bundle
import io.github.rosemoe.sora.lang.analysis.AnalyzeManager
import io.github.rosemoe.sora.lang.analysis.SequenceUpdateRange
import io.github.rosemoe.sora.lang.analysis.StyleReceiver
import io.github.rosemoe.sora.lang.analysis.StyleUpdateRange
import io.github.rosemoe.sora.lang.brackets.BracketsProvider
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.lang.styling.inlayHint.InlayHintsContainer
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.ContentReference
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Regression test for the v0.23.11 highlighting bug (Ko:
 * a .tsx file renders all in one colour, status bar shows
 * the language, no "no highlight").
 *
 * Root cause: Sora's style delegate only accepts styles
 * from the manager the language returns
 * (`sourceManager == editorLanguage.analyzeManager`), but
 * `AgentIdeLanguage` handed the editor's receiver straight
 * to the inner TextMate analyzer, which reports with
 * ITSELF as the source — so every style update was silently
 * dropped and no span ever reached the renderer. The fix is
 * [RetaggingReceiver]: it re-tags each callback's source as
 * the wrapper before passing it on. This test proves the
 * re-tagging: whatever source the inner manager claims,
 * the downstream receiver sees the wrapper.
 */
class AgentIdeLanguageTest {

    private class FakeManager : AnalyzeManager {
        override fun setReceiver(receiver: StyleReceiver?) {}
        override fun reset(content: ContentReference, extraArguments: Bundle) {}
        override fun insert(
            start: CharPosition,
            end: CharPosition,
            insertedContent: CharSequence,
        ) {
        }
        override fun delete(
            start: CharPosition,
            end: CharPosition,
            deletedContent: CharSequence,
        ) {
        }
        override fun rerun() {}
        override fun destroy() {}
    }

    private class RecordingReceiver : StyleReceiver {
        var stylesSource: AnalyzeManager? = null
        var styles: Styles? = null
        var updateSource: AnalyzeManager? = null
        var diagnosticsSource: AnalyzeManager? = null
        var bracketSource: AnalyzeManager? = null

        override fun setStyles(sourceManager: AnalyzeManager, styles: Styles?) {
            stylesSource = sourceManager
            this.styles = styles
        }

        override fun setStyles(
            sourceManager: AnalyzeManager,
            styles: Styles?,
            action: Runnable?,
        ) {
            stylesSource = sourceManager
            this.styles = styles
        }

        override fun updateStyles(
            sourceManager: AnalyzeManager,
            styles: Styles,
            range: StyleUpdateRange,
        ) {
            updateSource = sourceManager
        }

        override fun setDiagnostics(
            sourceManager: AnalyzeManager,
            diagnostics: DiagnosticsContainer?,
        ) {
            diagnosticsSource = sourceManager
        }

        override fun setInlayHints(
            sourceManager: AnalyzeManager,
            inlayHints: InlayHintsContainer?,
        ) {
        }

        override fun updateBracketProvider(
            sourceManager: AnalyzeManager,
            provider: BracketsProvider?,
        ) {
            bracketSource = sourceManager
        }
    }

    @Test
    fun `retagger reports callbacks with the wrapper as source`() {
        val wrapper = FakeManager()
        val inner = FakeManager()
        val downstream = RecordingReceiver()
        val retagger = RetaggingReceiver(downstream, wrapper)
        val styles = Styles()

        retagger.setStyles(inner, styles)
        assertSame(
            "styles must arrive tagged as the wrapper, or the editor drops them",
            wrapper,
            downstream.stylesSource,
        )
        assertSame(styles, downstream.styles)

        retagger.updateStyles(inner, styles, SequenceUpdateRange(0, 3))
        assertSame(wrapper, downstream.updateSource)

        retagger.setDiagnostics(inner, DiagnosticsContainer())
        assertSame(wrapper, downstream.diagnosticsSource)

        retagger.updateBracketProvider(inner, null)
        assertSame(wrapper, downstream.bracketSource)
    }
}
