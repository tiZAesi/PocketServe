package com.tizaesi.landropserver.ui

import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.View
import android.widget.TextView

/**
 * 轻量 Markdown 渲染：标题、粗体、斜体、行内代码、代码块、列表、引用、分隔线、链接。
 * 不引第三方库，渲染成 Spannable，交给一个 TextView 显示。
 */
object Markdown {

    fun apply(
        view: TextView,
        markdown: String,
        accent: Int,
        codeBackground: Int,
        muted: Int
    ) {
        view.text = render(markdown, accent, codeBackground, muted)
        view.movementMethod = LinkMovementMethod.getInstance()
    }

    fun render(markdown: String, accent: Int, codeBackground: Int, muted: Int): CharSequence {
        val out = SpannableStringBuilder()
        var inCode = false
        var codeLang = ""

        for (raw in markdown.lines()) {
            val line = raw.trimEnd()

            // 代码块围栏
            if (line.trimStart().startsWith("```")) {
                if (inCode) {
                    out.append("\n")
                    inCode = false
                } else {
                    inCode = true
                    codeLang = line.trim().removePrefix("```").trim()
                    if (out.isNotEmpty()) out.append("\n")
                }
                continue
            }
            if (inCode) {
                val start = out.length
                out.append("  ").append(line).append("\n")
                out.setSpan(TypefaceSpan("monospace"), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(BackgroundColorSpan(codeBackground), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                continue
            }

            when {
                line.startsWith("### ") -> heading(out, line.removePrefix("### "), 1.06f, accent)
                line.startsWith("## ") -> heading(out, line.removePrefix("## "), 1.16f, accent)
                line.startsWith("# ") -> heading(out, line.removePrefix("# "), 1.3f, accent)
                line.startsWith("> ") -> quote(out, line.removePrefix("> "), muted)
                line.matches(Regex("^[-*] .*")) -> bullet(out, line.substring(2), "• ")
                line.matches(Regex("^\\d+[.] .*")) -> {
                    val marker = line.substringBefore(' ').trim() + " "
                    bullet(out, line.substringAfter(' '), marker)
                }
                line.matches(Regex("^[-*_]{3,}$")) -> {
                    out.append("\n")
                    val start = out.length
                    out.append("─".repeat(24)).append("\n")
                    out.setSpan(ForegroundColorSpan(muted), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                line.isBlank() -> out.append("\n")
                else -> out.append(inline(line, accent, codeBackground, muted)).append("\n")
            }
        }
        return out.trimEnd()
    }

    private fun heading(out: SpannableStringBuilder, text: String, scale: Float, accent: Int) {
        if (out.isNotEmpty()) out.append("\n")
        val start = out.length
        out.append(text).append("\n")
        out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.setSpan(RelativeSizeSpan(scale), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.setSpan(ForegroundColorSpan(accent), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun bullet(out: SpannableStringBuilder, text: String, marker: String) {
        val start = out.length
        out.append("  ").append(marker)
        out.append(inline(text, 0, 0, 0))
        out.append("\n")
        out.setSpan(
            android.text.style.LeadingMarginSpan.Standard(12), start, out.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
    }

    private fun quote(out: SpannableStringBuilder, text: String, muted: Int) {
        val start = out.length
        out.append("  ").append(inline(text, 0, 0, muted)).append("\n")
        out.setSpan(ForegroundColorSpan(muted), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.setSpan(
            android.text.style.LeadingMarginSpan.Standard(10), start, out.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
    }

    /** 行内语法：`code`、**bold**、*italic*、[text](url)。 */
    private fun inline(text: String, accent: Int, codeBackground: Int, muted: Int): CharSequence {
        val out = SpannableStringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch == '`' -> {
                    val end = text.indexOf('`', i + 1)
                    if (end > i) {
                        val start = out.length
                        out.append(text.substring(i + 1, end))
                        out.setSpan(TypefaceSpan("monospace"), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        if (codeBackground != 0) {
                            out.setSpan(
                                BackgroundColorSpan(codeBackground), start, out.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                        }
                        i = end + 1
                    } else {
                        out.append(ch); i++
                    }
                }
                text.startsWith("**", i) -> {
                    val end = text.indexOf("**", i + 2)
                    if (end > i) {
                        val start = out.length
                        out.append(text.substring(i + 2, end))
                        out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        i = end + 2
                    } else {
                        out.append(ch); i++
                    }
                }
                ch == '*' || ch == '_' -> {
                    val end = text.indexOf(ch, i + 1)
                    if (end > i + 1) {
                        val start = out.length
                        out.append(text.substring(i + 1, end))
                        out.setSpan(StyleSpan(Typeface.ITALIC), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        i = end + 1
                    } else {
                        out.append(ch); i++
                    }
                }
                ch == '[' -> {
                    val close = text.indexOf(']', i + 1)
                    val open = if (close > 0) text.indexOf('(', close) else -1
                    val endUrl = if (open > 0) text.indexOf(')', open) else -1
                    if (close > 0 && open == close + 1 && endUrl > open) {
                        val label = text.substring(i + 1, close)
                        val url = text.substring(open + 1, endUrl)
                        val start = out.length
                        out.append(label)
                        out.setSpan(object : ClickableSpan() {
                            override fun onClick(widget: View) {
                                try {
                                    widget.context.startActivity(
                                        android.content.Intent(
                                            android.content.Intent.ACTION_VIEW,
                                            android.net.Uri.parse(url)
                                        )
                                    )
                                } catch (_: Exception) {
                                }
                            }
                        }, start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        if (accent != 0) {
                            out.setSpan(ForegroundColorSpan(accent), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        i = endUrl + 1
                    } else {
                        out.append(ch); i++
                    }
                }
                else -> {
                    out.append(ch); i++
                }
            }
        }
        return out
    }

    /** 从 Markdown 里粗略提取纯文本（用于复制）。 */
    fun plain(markdown: String): String = markdown
        .replace(Regex("```[\\s\\S]*?```"), "")
        .replace(Regex("[*_`#>]"), "")
        .trim()
}
