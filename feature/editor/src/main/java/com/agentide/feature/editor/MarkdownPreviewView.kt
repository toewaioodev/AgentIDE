package com.agentide.feature.editor

import android.text.method.LinkMovementMethod
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.Markwon
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin

/**
 * Native Markdown preview (v0.25.0, Ko) — Markwon renders the
 * text into a TextView inside a ScrollView. NO WebView anywhere:
 * the Monaco WebView editor once rendered a black void on Ko's
 * phone, which is why the editor is native SoraX.
 *
 * Text colour comes from MaterialTheme (passed in) so it follows
 * dark / light. Links open the system browser — that is
 * Markwon's default link resolver (an ACTION_VIEW intent).
 *
 * The view is read-only: edits happen in the CodeEditor, and the
 * preview re-renders from [EditorViewModel.text] when the mode
 * is switched back on.
 */
@Composable
fun MarkdownPreviewView(
    markdown: String,
    textColor: Color,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val markwon = remember(context) {
        Markwon.builder(context)
            .usePlugin(TablePlugin.create(context))
            .usePlugin(StrikethroughPlugin.create())
            .build()
    }
    val textColorArgb = textColor.toArgb()
    AndroidView(
        factory = { ctx ->
            val density = ctx.resources.displayMetrics.density
            ScrollView(ctx).apply {
                isFillViewport = true
                addView(
                    TextView(ctx).apply {
                        movementMethod = LinkMovementMethod.getInstance()
                        setPadding(
                            (16 * density).toInt(),
                            (12 * density).toInt(),
                            (16 * density).toInt(),
                            (12 * density).toInt(),
                        )
                    },
                )
            }
        },
        update = { scrollView ->
            val textView = scrollView.getChildAt(0) as TextView
            textView.setTextColor(textColorArgb)
            try {
                markwon.setMarkdown(textView, markdown)
            } catch (e: Exception) {
                // A Markwon parse failure must never take the
                // editor down: fall back to the raw text.
                textView.text = markdown
            }
        },
        modifier = modifier,
    )
}
