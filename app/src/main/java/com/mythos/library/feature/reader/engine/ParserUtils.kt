package com.mythos.library.feature.reader.engine

import org.jsoup.nodes.Document
import java.io.Closeable
import java.net.URLDecoder
import java.util.Locale

/**
 * Shared parsing, URL, CSS, and JSON-escaping utilities reused across EPUB, MOBI/KF8,
 * TOC, and locator engines.
 */
internal object ParserUtils {

    val WHITESPACE_REGEX = Regex("\\s+")
    private val EXTERNAL_SCHEME_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    fun urlDecode(value: String): String =
        runCatching { URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value)

    fun isExternalHref(href: String): Boolean = EXTERNAL_SCHEME_REGEX.containsMatchIn(href)

    fun isWebHref(href: String): Boolean =
        href.startsWith("http://", ignoreCase = true) ||
            href.startsWith("https://", ignoreCase = true) ||
            href.startsWith("mailto:", ignoreCase = true)

    fun collectInlineStyleCss(doc: Document): SimpleCss {
        var css = SimpleCss.EMPTY
        for (style in doc.getElementsByTag("style")) {
            css += SimpleCss.parse(style.data().ifEmpty { style.html() })
        }
        return css
    }

    fun escapeJsonString(value: String): String = buildString(value.length + 8) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append(String.format(Locale.US, "\\u%04x", ch.code)) else append(ch)
            }
        }
    }

    /**
     * Opens a [Closeable] parser and invokes [read], closing the parser automatically if [read] throws.
     */
    inline fun <P : Closeable> openBook(openParser: () -> P, read: (P) -> BookContent): NativeBook {
        val parser = openParser()
        return try {
            NativeBook(read(parser), parser)
        } catch (error: Throwable) {
            try {
                parser.close()
            } catch (_: Throwable) {
            }
            throw error
        }
    }
}
