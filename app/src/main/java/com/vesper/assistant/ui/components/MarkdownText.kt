package com.vesper.assistant.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateSurfaceAlt

/**
 * Lightweight, zero-dependency Compose Markdown renderer for executive chat replies.
 * Handles headings, bold, italic, inline code, and bullet points cleanly.
 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier
) {
    val annotated = remember(markdown) { parseLightweightMarkdown(markdown) }
    Text(
        text = annotated,
        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 23.sp),
        color = CrispWhite,
        modifier = modifier
    )
}

private fun parseLightweightMarkdown(input: String): AnnotatedString = buildAnnotatedString {
    val lines = input.split("\n")
    lines.forEachIndexed { lineIndex, rawLine ->
        val trimmedStart = rawLine.trimStart()
        when {
            trimmedStart.startsWith("### ") -> {
                val start = length
                appendInline(trimmedStart.removePrefix("### "))
                addStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = NeonCyan), start, length)
            }
            trimmedStart.startsWith("## ") -> {
                val start = length
                appendInline(trimmedStart.removePrefix("## "))
                addStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 17.sp, color = CrispWhite), start, length)
            }
            trimmedStart.startsWith("# ") -> {
                val start = length
                appendInline(trimmedStart.removePrefix("# "))
                addStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 18.sp, color = CrispWhite), start, length)
            }
            trimmedStart.startsWith("- ") || trimmedStart.startsWith("* ") -> {
                val bulletStart = length
                append("•  ")
                addStyle(SpanStyle(color = NeonCyan, fontWeight = FontWeight.Bold), bulletStart, length)
                appendInline(trimmedStart.drop(2))
            }
            else -> appendInline(rawLine)
        }
        if (lineIndex < lines.lastIndex) append("\n")
    }
}

private fun AnnotatedString.Builder.appendInline(text: String) {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end != -1) {
                    val start = length
                    append(text.substring(i + 2, end))
                    addStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = CrispWhite), start, length)
                    i = end + 2
                } else {
                    append(text[i])
                    i++
                }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end != -1) {
                    val start = length
                    append(text.substring(i + 1, end))
                    addStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = SlateSurfaceAlt,
                            color = NeonCyan,
                            fontSize = 13.sp
                        ),
                        start,
                        length
                    )
                    i = end + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            text[i] == '*' && i + 1 < text.length && text[i + 1] != ' ' -> {
                val end = text.indexOf('*', i + 1)
                if (end != -1) {
                    val start = length
                    append(text.substring(i + 1, end))
                    addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, length)
                    i = end + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            else -> {
                append(text[i])
                i++
            }
        }
    }
}
