// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

/** One block of the third-party notices as the dialog shows it: a heading,
 * or a paragraph already joined into one line (a list item and a table row
 * are each a paragraph of their own). */
internal data class NoticeBlock(val text: String, val heading: Boolean = false)

private val htmlComment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
private val link = Regex("""\[([^\]]+)]\(([^)]+)\)""")
private val rule = Regex("""^\s*-{3,}\s*$""")
private val tableSeparator = Regex("""^\s*\|[\s|:-]+\|\s*$""")

/** The notices file is Markdown, so it reads well where the source is
 * browsed; the dialog shows it as text. This reads the small part of
 * Markdown the file uses: headings, `---` rules, `-` lists, tables, fenced
 * blocks (the license texts, kept word for word), links, bold and code
 * spans. Hard-wrapped lines are joined, so the narrow dialog wraps them once. */
internal fun noticesAsText(markdown: String): List<NoticeBlock> {
    val blocks = mutableListOf<NoticeBlock>()
    val lines = mutableListOf<String>()
    var inFence = false
    var bufferIsMarkdown = true
    var tableHeader: List<String>? = null

    fun flush() {
        if (lines.isNotEmpty()) {
            val joined = lines.joinToString(" ")
            blocks += NoticeBlock(if (bufferIsMarkdown) inlineText(joined) else joined)
            lines.clear()
        }
    }

    for (raw in htmlComment.replace(markdown, "").lines()) {
        val line = raw.trim()
        when {
            line.startsWith("```") -> {
                flush()
                inFence = !inFence
            }
            line.isEmpty() || rule.matches(line) -> {
                flush()
                if (!inFence) tableHeader = null
            }
            inFence -> {
                if (lines.isEmpty()) bufferIsMarkdown = false
                lines += line
            }
            line.startsWith("#") -> {
                flush()
                blocks += NoticeBlock(inlineText(line.trimStart('#').trim()), heading = true)
            }
            tableSeparator.matches(line) -> Unit // the header row is already held
            line.startsWith("|") -> {
                flush()
                val cells = line.trim('|').split('|').map { inlineText(it.trim()) }
                val header = tableHeader
                if (header == null) {
                    tableHeader = cells
                } else {
                    blocks += NoticeBlock(
                        cells.mapIndexed { i, cell -> header.getOrNull(i)?.let { "$it: $cell" } ?: cell }
                            .joinToString("; "),
                    )
                }
            }
            line.startsWith("- ") -> {
                flush()
                bufferIsMarkdown = true
                lines += "• " + line.removePrefix("- ")
            }
            else -> {
                if (lines.isEmpty()) bufferIsMarkdown = true
                lines += line
            }
        }
    }
    flush()
    return blocks
}

/** A link to elsewhere in the file keeps its words; one to a page keeps the
 * address too, as there is nothing to tap. */
private fun inlineText(text: String): String =
    link.replace(text) { m ->
        val (words, target) = m.destructured
        when {
            target.startsWith("#") -> words
            target == words -> target
            else -> "$words ($target)"
        }
    }.replace("**", "").replace("`", "")

/** The blocks as the dialog's text: headings in bold, a blank line between
 * blocks. The file's own title, a heading that opens it, is left out: the
 * dialog already has one, in the app's language. */
internal fun noticesAnnotated(blocks: List<NoticeBlock>): androidx.compose.ui.text.AnnotatedString =
    androidx.compose.ui.text.buildAnnotatedString {
        val shown = if (blocks.firstOrNull()?.heading == true) blocks.drop(1) else blocks
        shown.forEachIndexed { i, block ->
            if (i > 0) append("\n\n")
            if (block.heading) {
                pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
                append(block.text)
                pop()
            } else {
                append(block.text)
            }
        }
    }
