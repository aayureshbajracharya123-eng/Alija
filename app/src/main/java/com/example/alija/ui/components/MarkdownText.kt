package com.example.alija.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.MonoFontFamily
import kotlinx.coroutines.delay

private sealed interface MarkdownBlock {
    data class Paragraph(val text: String) : MarkdownBlock
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Bullet(val text: String) : MarkdownBlock
    data class Numbered(val index: String, val text: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
}

@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    isStreaming: Boolean = false
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val primary = MaterialTheme.colorScheme.primary
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        blocks.forEachIndexed { idx, block ->
            val showCursor = isStreaming && idx == blocks.lastIndex && block !is MarkdownBlock.CodeBlock
            when (block) {
                is MarkdownBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.headlineSmall.copy(color = onSurface)
                        2 -> MaterialTheme.typography.titleLarge.copy(color = onSurface)
                        else -> MaterialTheme.typography.titleMedium.copy(color = onSurface)
                    }
                    RichInlineText(
                        raw = block.text,
                        style = style,
                        linkColor = primary,
                        inlineCodeBg = codeBg,
                        inlineCodeColor = primary,
                        appendCursor = showCursor
                    )
                }

                is MarkdownBlock.Paragraph -> {
                    RichInlineText(
                        raw = block.text,
                        style = MaterialTheme.typography.bodyLarge.copy(color = onSurface),
                        linkColor = primary,
                        inlineCodeBg = codeBg,
                        inlineCodeColor = primary,
                        appendCursor = showCursor
                    )
                }

                is MarkdownBlock.Bullet -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 10.dp)
                                .size(6.dp)
                                .clip(RoundedCornerShape(50))
                                .background(primary)
                        )
                        RichInlineText(
                            raw = block.text,
                            style = MaterialTheme.typography.bodyLarge.copy(color = onSurface),
                            linkColor = primary,
                            inlineCodeBg = codeBg,
                            inlineCodeColor = primary,
                            appendCursor = showCursor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is MarkdownBlock.Numbered -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = "${block.index}.",
                            style = MaterialTheme.typography.bodyLarge.copy(
                                color = primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        )
                        RichInlineText(
                            raw = block.text,
                            style = MaterialTheme.typography.bodyLarge.copy(color = onSurface),
                            linkColor = primary,
                            inlineCodeBg = codeBg,
                            inlineCodeColor = primary,
                            appendCursor = showCursor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is MarkdownBlock.Quote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(22.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(primary)
                        )
                        RichInlineText(
                            raw = block.text,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = onSurfaceVariant,
                                fontStyle = FontStyle.Italic
                            ),
                            linkColor = primary,
                            inlineCodeBg = codeBg,
                            inlineCodeColor = primary,
                            appendCursor = showCursor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is MarkdownBlock.CodeBlock -> {
                    CodeBlockCard(language = block.language, code = block.code)
                }
            }
        }
    }
}

@Composable
private fun CodeBlockCard(
    language: String,
    code: String
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                shape = RoundedCornerShape(14.dp)
            ),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = language.ifBlank { "code" }.lowercase(),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = MonoFontFamily,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
                IconButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                    }
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = if (copied) "Copied code" else "Copy code",
                        tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(14.dp)
            ) {
                Text(
                    text = code,
                    style = TextStyle(
                        fontFamily = MonoFontFamily,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                )
            }
        }
    }
}

@Composable
private fun RichInlineText(
    raw: String,
    style: TextStyle,
    linkColor: Color,
    inlineCodeBg: Color,
    inlineCodeColor: Color,
    appendCursor: Boolean,
    modifier: Modifier = Modifier
) {
    val uriHandler = LocalUriHandler.current
    val annotated = remember(raw, linkColor, inlineCodeBg, inlineCodeColor, appendCursor) {
        buildInlineAnnotatedString(
            text = raw,
            linkColor = linkColor,
            inlineCodeBg = inlineCodeBg,
            inlineCodeColor = inlineCodeColor,
            appendCursor = appendCursor,
            onLinkClick = { url ->
                try {
                    uriHandler.openUri(url)
                } catch (_: Exception) {
                }
            }
        )
    }

    Text(
        text = annotated,
        style = style,
        modifier = modifier
    )
}

private val INLINE_TOKEN_REGEX = Regex(
    "\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)|" + // 1: title, 2: markdown url
        "(https?://[^\\s<>\"'\\)]+)|" +            // 3: plain url
        "`([^`]+)`|" +                             // 4: inline code
        "\\*\\*([^*]+)\\*\\*|" +                   // 5: bold
        "\\*([^*\\n]+)\\*"                         // 6: italic
)

private fun buildInlineAnnotatedString(
    text: String,
    linkColor: Color,
    inlineCodeBg: Color,
    inlineCodeColor: Color,
    appendCursor: Boolean,
    onLinkClick: (String) -> Unit
): AnnotatedString = buildAnnotatedString {
    var lastIndex = 0
    for (match in INLINE_TOKEN_REGEX.findAll(text)) {
        if (match.range.first > lastIndex) {
            append(text.substring(lastIndex, match.range.first))
        }
        val mdTitle = match.groups[1]?.value
        val mdUrl = match.groups[2]?.value
        val plainUrl = match.groups[3]?.value
        val codeText = match.groups[4]?.value
        val boldText = match.groups[5]?.value
        val italicText = match.groups[6]?.value

        when {
            mdTitle != null && mdUrl != null -> {
                val linkStyle = TextLinkStyles(
                    style = SpanStyle(
                        color = linkColor,
                        fontWeight = FontWeight.Medium,
                        textDecoration = TextDecoration.Underline
                    )
                )
                pushLink(
                    LinkAnnotation.Url(
                        url = mdUrl,
                        styles = linkStyle,
                        linkInteractionListener = { onLinkClick(mdUrl) }
                    )
                )
                append(mdTitle)
                pop()
            }

            plainUrl != null -> {
                val trimmed = plainUrl.trimEnd('.', ',', ';', '!', '?')
                val linkStyle = TextLinkStyles(
                    style = SpanStyle(
                        color = linkColor,
                        textDecoration = TextDecoration.Underline
                    )
                )
                pushLink(
                    LinkAnnotation.Url(
                        url = trimmed,
                        styles = linkStyle,
                        linkInteractionListener = { onLinkClick(trimmed) }
                    )
                )
                append(trimmed)
                pop()
                if (trimmed.length < plainUrl.length) {
                    append(plainUrl.substring(trimmed.length))
                }
            }

            codeText != null -> {
                pushStyle(
                    SpanStyle(
                        fontFamily = MonoFontFamily,
                        fontSize = 13.sp,
                        color = inlineCodeColor,
                        background = inlineCodeBg
                    )
                )
                append(" $codeText ")
                pop()
            }

            boldText != null -> {
                pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
                append(boldText)
                pop()
            }

            italicText != null -> {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                append(italicText)
                pop()
            }
        }
        lastIndex = match.range.last + 1
    }
    if (lastIndex < text.length) {
        append(text.substring(lastIndex))
    }
    if (appendCursor) {
        pushStyle(SpanStyle(color = linkColor, fontWeight = FontWeight.Bold))
        append(" ▍")
        pop()
    }
}

private fun parseMarkdownBlocks(raw: String): List<MarkdownBlock> {
    val lines = raw.replace("\r\n", "\n").split("\n")
    val blocks = mutableListOf<MarkdownBlock>()
    val paragraphBuffer = mutableListOf<String>()
    val codeBuffer = mutableListOf<String>()
    var inCode = false
    var codeLang = ""

    fun flushParagraph() {
        if (paragraphBuffer.isNotEmpty()) {
            blocks.add(MarkdownBlock.Paragraph(paragraphBuffer.joinToString("\n")))
            paragraphBuffer.clear()
        }
    }

    for (line in lines) {
        val trimmed = line.trim()
        if (trimmed.startsWith("```")) {
            if (inCode) {
                blocks.add(
                    MarkdownBlock.CodeBlock(
                        language = codeLang,
                        code = codeBuffer.joinToString("\n")
                    )
                )
                codeBuffer.clear()
                codeLang = ""
                inCode = false
            } else {
                flushParagraph()
                inCode = true
                codeLang = trimmed.removePrefix("```").trim()
            }
            continue
        }

        if (inCode) {
            codeBuffer.add(line)
            continue
        }

        if (trimmed.isEmpty()) {
            flushParagraph()
            continue
        }

        when {
            trimmed.startsWith("### ") -> {
                flushParagraph()
                blocks.add(MarkdownBlock.Heading(3, trimmed.removePrefix("### ")))
            }
            trimmed.startsWith("## ") -> {
                flushParagraph()
                blocks.add(MarkdownBlock.Heading(2, trimmed.removePrefix("## ")))
            }
            trimmed.startsWith("# ") -> {
                flushParagraph()
                blocks.add(MarkdownBlock.Heading(1, trimmed.removePrefix("# ")))
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> {
                flushParagraph()
                blocks.add(MarkdownBlock.Bullet(trimmed.drop(2).trim()))
            }
            trimmed.startsWith("> ") -> {
                flushParagraph()
                blocks.add(MarkdownBlock.Quote(trimmed.removePrefix("> ").trim()))
            }
            else -> {
                val numbered = Regex("^(\\d+)\\.\\s+(.+)$").matchEntire(trimmed)
                if (numbered != null) {
                    flushParagraph()
                    blocks.add(
                        MarkdownBlock.Numbered(
                            index = numbered.groupValues[1],
                            text = numbered.groupValues[2]
                        )
                    )
                } else {
                    paragraphBuffer.add(line)
                }
            }
        }
    }

    if (inCode && codeBuffer.isNotEmpty()) {
        blocks.add(MarkdownBlock.CodeBlock(language = codeLang, code = codeBuffer.joinToString("\n")))
    }
    flushParagraph()
    return blocks
}
