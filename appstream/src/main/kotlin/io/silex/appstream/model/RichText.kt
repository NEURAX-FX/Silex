package io.silex.appstream.model

/**
 * Strongly-typed AST for AppStream rich text descriptions (`<description>` on components and releases).
 * Preserves `<p>`, `<ul>`, `<ol>`, `<li>`, and inline `<code>`, `<em>`, `<a href="...">`.
 */
data class RichText(
    val blocks: List<RichTextBlock>,
) {
    val isEmpty: Boolean get() = blocks.isEmpty()

    /** Renders the structured description as clean plain text paragraphs and bullet/numbered lists. */
    fun toPlainText(): String {
        if (blocks.isEmpty()) return ""
        return buildString {
            blocks.forEachIndexed { idx, block ->
                if (idx > 0) append("\n\n")
                when (block) {
                    is RichTextBlock.Paragraph -> append(block.plainText)
                    is RichTextBlock.UnorderedList -> block.items.forEachIndexed { itemIdx, item ->
                        if (itemIdx > 0) append('\n')
                        append("• ")
                        append(item.plainText)
                    }
                    is RichTextBlock.OrderedList -> block.items.forEachIndexed { itemIdx, item ->
                        if (itemIdx > 0) append('\n')
                        append("${itemIdx + 1}. ")
                        append(item.plainText)
                    }
                }
            }
        }
    }

    /** Renders the structured description as Markdown preserving inline emphasis, code, and links. */
    fun toMarkdown(): String {
        if (blocks.isEmpty()) return ""
        return buildString {
            blocks.forEachIndexed { idx, block ->
                if (idx > 0) append("\n\n")
                when (block) {
                    is RichTextBlock.Paragraph -> append(block.inlines.toMarkdown())
                    is RichTextBlock.UnorderedList -> block.items.forEachIndexed { itemIdx, item ->
                        if (itemIdx > 0) append('\n')
                        append("- ")
                        append(item.inlines.toMarkdown())
                    }
                    is RichTextBlock.OrderedList -> block.items.forEachIndexed { itemIdx, item ->
                        if (itemIdx > 0) append('\n')
                        append("${itemIdx + 1}. ")
                        append(item.inlines.toMarkdown())
                    }
                }
            }
        }
    }

    companion object {
        val EMPTY = RichText(emptyList())

        fun plainParagraph(text: String): RichText =
            if (text.isBlank()) EMPTY else RichText(listOf(RichTextBlock.Paragraph(listOf(RichTextInline.Text(text)))))
    }
}

sealed interface RichTextBlock {
    data class Paragraph(val inlines: List<RichTextInline>) : RichTextBlock {
        val plainText: String get() = inlines.toPlainText()
    }

    data class UnorderedList(val items: List<ListItem>) : RichTextBlock

    data class OrderedList(val items: List<ListItem>) : RichTextBlock
}

data class ListItem(val inlines: List<RichTextInline>) {
    val plainText: String get() = inlines.toPlainText()
}

sealed interface RichTextInline {
    val text: String

    data class Text(override val text: String) : RichTextInline
    data class Code(override val text: String) : RichTextInline
    data class Emphasis(override val text: String) : RichTextInline
    data class Link(val href: String, override val text: String) : RichTextInline
}

private fun List<RichTextInline>.toPlainText(): String =
    if (size == 1) first().text else buildString {
        for (inline in this@toPlainText) append(inline.text)
    }

private fun List<RichTextInline>.toMarkdown(): String = buildString {
    for (inline in this@toMarkdown) {
        when (inline) {
            is RichTextInline.Text -> append(inline.text)
            is RichTextInline.Code -> append('`').append(inline.text).append('`')
            is RichTextInline.Emphasis -> append('*').append(inline.text).append('*')
            is RichTextInline.Link -> {
                if (inline.href.isNotEmpty()) {
                    append('[').append(inline.text.ifEmpty { inline.href }).append("](").append(inline.href).append(')')
                } else {
                    append(inline.text)
                }
            }
        }
    }
}
