package com.mythos.library.feature.reader.engine

/**
 * Tiny CSS subset used to recover the most common book typography (italic/bold classes, centred
 * headings, hidden elements) from EPUB / KF8 stylesheets. Only simple selectors are supported:
 * `tag`, `.class`, `tag.class` (and `.a.b`). Descendant / sibling / attribute selectors are skipped
 * on purpose so a rule never leaks onto unrelated elements.
 */
class SimpleCss private constructor(
    private val byTag: Map<String, Map<String, String>>,
    private val byClass: Map<String, Map<String, String>>,
    private val byTagClass: Map<String, Map<String, String>>,
) {
    fun declarationsFor(tag: String, classes: Collection<String>, inlineStyle: String?): Map<String, String> {
        if (byTag.isEmpty() && byClass.isEmpty() && byTagClass.isEmpty() && inlineStyle.isNullOrBlank()) return emptyMap()
        var out: HashMap<String, String>? = null
        fun addAll(map: Map<String, String>?) {
            if (map.isNullOrEmpty()) return
            val target = out ?: HashMap<String, String>(4).also { out = it }
            target.putAll(map)
        }
        addAll(byTag[tag])
        if (classes.isNotEmpty()) {
            if (byClass.isNotEmpty()) {
                for (c in classes) addAll(byClass[c])
            }
            if (byTagClass.isNotEmpty()) {
                for (c in classes) addAll(byTagClass["$tag.$c"])
            }
        }
        if (!inlineStyle.isNullOrBlank()) addAll(parseDeclarations(inlineStyle))
        return out ?: emptyMap()
    }

    operator fun plus(other: SimpleCss): SimpleCss = SimpleCss(
        merge(byTag, other.byTag),
        merge(byClass, other.byClass),
        merge(byTagClass, other.byTagClass),
    )

    companion object {
        val EMPTY = SimpleCss(emptyMap(), emptyMap(), emptyMap())

        private val KEPT_PROPERTIES = setOf(
            "font-weight", "font-style", "text-decoration", "text-decoration-line", "vertical-align",
            "text-align", "display", "font-family", "visibility", "white-space",
        )
        private val COMMENT = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
        private val SIMPLE_SELECTOR = Regex("^([a-zA-Z][a-zA-Z0-9]*)?((?:\\.[-_a-zA-Z0-9]+)+)?$")

        private const val MAX_NESTING_DEPTH = 16

        fun parse(css: String?): SimpleCss = parse(css, depth = 0)

        private fun parse(
            css: String?,
            depth: Int,
        ): SimpleCss {
            if (css.isNullOrBlank() || depth > MAX_NESTING_DEPTH) return EMPTY
            val byTag = HashMap<String, MutableMap<String, String>>()
            val byClass = HashMap<String, MutableMap<String, String>>()
            val byTagClass = HashMap<String, MutableMap<String, String>>()
            val src = COMMENT.replace(css, " ")
            var i = 0
            while (i < src.length) {
                val open = src.indexOf('{', i)
                if (open < 0) break
                val selectorText = src.substring(i, open).trim()
                val close = findBlockEnd(src, open)
                val body = src.substring(open + 1, (close).coerceAtMost(src.length))
                i = close + 1
                if (selectorText.startsWith("@")) {
                    // @media screen / @supports: descend into nested rules; skip @font-face, @page, etc.
                    if (
                        depth < MAX_NESTING_DEPTH &&
                        (selectorText.startsWith("@media") || selectorText.startsWith("@supports"))
                    ) {
                        val nested = parse(body, depth + 1)
                        merge(byTag, nested.byTag)
                        merge(byClass, nested.byClass)
                        merge(byTagClass, nested.byTagClass)
                    }
                    continue
                }
                val decls = parseDeclarations(body)
                if (decls.isEmpty()) continue
                for (rawSel in selectorText.split(',')) {
                    val sel = rawSel.trim()
                    val m = SIMPLE_SELECTOR.matchEntire(sel) ?: continue
                    val tag = m.groupValues[1].lowercase()
                    val classes = m.groupValues[2].split('.').filter { it.isNotEmpty() }
                    when {
                        classes.isEmpty() && tag.isNotEmpty() -> byTag.getOrPut(tag) { HashMap() }.putAll(decls)
                        classes.isNotEmpty() && tag.isEmpty() ->
                            // `.a.b` is approximated as applying to both classes' elements only when both
                            // are present; for simplicity only single-class selectors are honoured.
                            if (classes.size == 1) byClass.getOrPut(classes[0]) { HashMap() }.putAll(decls)
                        classes.size == 1 -> byTagClass.getOrPut("$tag.${classes[0]}") { HashMap() }.putAll(decls)
                    }
                }
            }
            return SimpleCss(byTag, byClass, byTagClass)
        }

        fun parseDeclarations(body: String): Map<String, String> {
            val out = HashMap<String, String>()
            for (decl in body.split(';')) {
                val colon = decl.indexOf(':')
                if (colon <= 0) continue
                val name = decl.substring(0, colon).trim().lowercase()
                if (name !in KEPT_PROPERTIES) continue
                val value = decl.substring(colon + 1).replace("!important", "").trim().lowercase()
                if (value.isNotEmpty()) out[name] = value
            }
            return out
        }

        private fun findBlockEnd(src: String, open: Int): Int {
            var depth = 0
            for (j in open until src.length) {
                when (src[j]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return j
                    }
                }
            }
            return src.length
        }

        private fun merge(
            a: Map<String, Map<String, String>>,
            b: Map<String, Map<String, String>>,
        ): Map<String, Map<String, String>> {
            if (b.isEmpty()) return a
            if (a.isEmpty()) return b
            val out = HashMap<String, MutableMap<String, String>>()
            a.forEach { (k, v) -> out[k] = HashMap(v) }
            b.forEach { (k, v) -> out.getOrPut(k) { HashMap() }.putAll(v) }
            return out
        }

        private fun merge(into: HashMap<String, MutableMap<String, String>>, from: Map<String, Map<String, String>>) {
            from.forEach { (k, v) -> into.getOrPut(k) { HashMap() }.putAll(v) }
        }
    }
}
