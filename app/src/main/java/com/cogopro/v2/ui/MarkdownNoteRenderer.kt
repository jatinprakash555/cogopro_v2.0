package com.cogopro.v2.ui

import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

object MarkdownNoteRenderer {

    private val HEADER_COLOR = Color.parseColor("#F0F6FC")
    private val ACCENT_COLOR = Color.parseColor("#38BDF8")
    private val CODE_BG_COLOR = Color.parseColor("#1E293B")
    private val CODE_FG_COLOR = Color.parseColor("#7DD3FC")
    private val MUTED_COLOR = Color.parseColor("#94A3B8")

    fun render(raw: String): CharSequence {
        if (raw.isEmpty()) return ""
        val ssb = SpannableStringBuilder()
        val lines = raw.split("\n")
        var inCodeBlock = false

        lines.forEachIndexed { idx, originalLine ->
            val lineStart = ssb.length
            val trimmed = originalLine.trimStart()

            if (trimmed.startsWith("```")) {
                inCodeBlock = !inCodeBlock
                if (idx < lines.lastIndex) ssb.append("\n")
                return@forEachIndexed
            }

            if (inCodeBlock) {
                ssb.append(originalLine)
                val lineEnd = ssb.length
                ssb.setSpan(TypefaceSpan("monospace"), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(ForegroundColorSpan(CODE_FG_COLOR), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(BackgroundColorSpan(CODE_BG_COLOR), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(RelativeSizeSpan(0.90f), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (idx < lines.lastIndex) ssb.append("\n")
                return@forEachIndexed
            }

            when {
                trimmed.startsWith("### ") -> {
                    appendInlineMarkdown(ssb, trimmed.removePrefix("### ").trim())
                    val end = ssb.length
                    ssb.setSpan(StyleSpan(Typeface.BOLD), lineStart, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(RelativeSizeSpan(1.06f), lineStart, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(ForegroundColorSpan(ACCENT_COLOR), lineStart, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                trimmed.startsWith("## ") -> {
                    appendInlineMarkdown(ssb, trimmed.removePrefix("## ").trim())
                    val end = ssb.length
                    ssb.setSpan(StyleSpan(Typeface.BOLD), lineStart, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(RelativeSizeSpan(1.13f), lineStart, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(ForegroundColorSpan(HEADER_COLOR), lineStart, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                trimmed.startsWith("# ") -> {
                    appendInlineMarkdown(ssb, trimmed.removePrefix("# ").trim())
                    val end = ssb.length
                    ssb.setSpan(StyleSpan(Typeface.BOLD), lineStart, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(RelativeSizeSpan(1.20f), lineStart, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(ForegroundColorSpan(HEADER_COLOR), lineStart, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> {
                    val bulletStart = ssb.length
                    ssb.append("•  ")
                    ssb.setSpan(ForegroundColorSpan(ACCENT_COLOR), bulletStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(StyleSpan(Typeface.BOLD), bulletStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val content = trimmed.substring(2).trimStart()
                    appendInlineMarkdown(ssb, content)
                    ssb.setSpan(LeadingMarginSpan.Standard(18, 42), lineStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                Regex("^\\d+\\.\\s+.*").matches(trimmed) -> {
                    val dotIdx = trimmed.indexOf(". ")
                    val numPrefix = trimmed.substring(0, dotIdx + 2)
                    val numStart = ssb.length
                    ssb.append(numPrefix)
                    ssb.setSpan(ForegroundColorSpan(ACCENT_COLOR), numStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(StyleSpan(Typeface.BOLD), numStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    appendInlineMarkdown(ssb, trimmed.substring(dotIdx + 2))
                    ssb.setSpan(LeadingMarginSpan.Standard(14, 44), lineStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                trimmed.startsWith("> ") -> {
                    appendInlineMarkdown(ssb, trimmed.removePrefix("> ").trim())
                    ssb.setSpan(ForegroundColorSpan(MUTED_COLOR), lineStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(StyleSpan(Typeface.ITALIC), lineStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(LeadingMarginSpan.Standard(24, 24), lineStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                trimmed == "---" || trimmed == "***" -> {
                    ssb.append("──────────")
                    ssb.setSpan(ForegroundColorSpan(MUTED_COLOR), lineStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                else -> {
                    appendInlineMarkdown(ssb, originalLine)
                }
            }

            if (idx < lines.lastIndex) {
                ssb.append("\n")
            }
        }
        return ssb
    }

    private fun appendInlineMarkdown(ssb: SpannableStringBuilder, text: String) {
        var i = 0
        val n = text.length
        while (i < n) {
            when {
                i + 1 < n && text[i] == '*' && text[i + 1] == '*' -> {
                    val close = text.indexOf("**", i + 2)
                    if (close != -1) {
                        val start = ssb.length
                        appendInlineMarkdown(ssb, text.substring(i + 2, close))
                        ssb.setSpan(StyleSpan(Typeface.BOLD), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        i = close + 2
                    } else {
                        // Unclosed ** during streaming: render bold cleanly without raw **
                        val start = ssb.length
                        ssb.append(text.substring(i + 2))
                        ssb.setSpan(StyleSpan(Typeface.BOLD), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        i = n
                    }
                }
                text[i] == '`' -> {
                    val close = text.indexOf('`', i + 1)
                    if (close != -1) {
                        val start = ssb.length
                        ssb.append(text.substring(i + 1, close))
                        ssb.setSpan(TypefaceSpan("monospace"), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ssb.setSpan(ForegroundColorSpan(CODE_FG_COLOR), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ssb.setSpan(BackgroundColorSpan(CODE_BG_COLOR), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        i = close + 1
                    } else {
                        ssb.append(text[i])
                        i++
                    }
                }
                text[i] == '*' -> {
                    val close = text.indexOf('*', i + 1)
                    if (close != -1 && close > i + 1) {
                        val start = ssb.length
                        ssb.append(text.substring(i + 1, close))
                        ssb.setSpan(StyleSpan(Typeface.ITALIC), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        i = close + 1
                    } else {
                        ssb.append(text[i])
                        i++
                    }
                }
                else -> {
                    ssb.append(text[i])
                    i++
                }
            }
        }
    }
}
