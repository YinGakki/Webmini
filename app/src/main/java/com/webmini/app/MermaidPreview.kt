package com.webmini.app

import android.text.TextUtils

/** Detects Mermaid and HTML snippets on the clipboard and builds preview documents. */
object MermaidPreview {
    private val mermaidPrefixes = listOf(
        "graph", "flowchart", "sequenceDiagram", "classDiagram", "stateDiagram",
        "stateDiagram-v2", "erDiagram", "journey", "gantt", "pie", "requirementDiagram",
        "gitGraph", "mindmap", "timeline", "quadrantChart", "C4Context", "C4Container",
        "C4Component", "C4Dynamic", "C4Deployment", "xychart-beta", "block-beta", "sankey-beta",
    )

    fun isMermaid(text: String?): Boolean {
        val trimmed = text?.trimStart() ?: return false
        return mermaidPrefixes.any { trimmed.startsWith(it) }
    }

    fun isHtml(text: String?): Boolean {
        val trimmed = text?.trimStart() ?: return false
        return trimmed.startsWith("<!doctype html", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true)
    }

    fun htmlForMermaid(code: String): String {
        val escaped = TextUtils.htmlEncode(code)
        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <style>
                html, body { margin: 0; min-height: 100%; background: #fff; color: #111; }
                body { display: flex; align-items: center; justify-content: center; padding: 16px; }
                pre.mermaid { margin: 0; white-space: pre-wrap; }
              </style>
            </head>
            <body>
              <pre class="mermaid">$escaped</pre>
              <script type="module">
                import mermaid from 'https://cdn.jsdelivr.net/npm/mermaid@11/dist/mermaid.esm.min.mjs';
                mermaid.initialize({ startOnLoad: true, theme: 'default' });
              </script>
            </body>
            </html>
        """.trimIndent()
    }
}
