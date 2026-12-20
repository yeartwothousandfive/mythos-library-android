package com.mythos.library.feature.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.logging.LogLevel
import com.mythos.library.core.ui.theme.MythosPalette
import com.mythos.library.feature.reader.engine.Block
import com.mythos.library.feature.reader.engine.BookContent
import com.mythos.library.feature.reader.engine.BookLocations
import com.mythos.library.feature.reader.engine.HighlightAnchorEngine
import com.mythos.library.feature.reader.engine.HighlightSpan
import com.mythos.library.feature.reader.engine.InlineStyle
import com.mythos.library.feature.reader.engine.Locator
import com.mythos.library.feature.reader.engine.NativeBook
import com.mythos.library.feature.reader.engine.NativeBookLoader
import com.mythos.library.feature.reader.engine.RichText
import com.mythos.library.feature.reader.engine.TextRole
import com.mythos.library.feature.reader.engine.VisibleTextSlice
import com.mythos.library.feature.reader.tts.SpokenTextSpan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Fully native Jetpack Compose EPUB / MOBI / AZW3 reader.
 *
 * Books open immediately using lazy per-chapter EPUB parsing and chapter-windowed pagination so
 * only the active chapter is parsed and laid out on open while adjacent chapters pre-paginate in
 * the background. Both paginated and continuous-scroll modes support native long-press word and
 * passage selection without interfering with page-turn gestures.
 */

private data class ParsedPosition(
    val cfi: String?,
    val sectionIndex: Int?,
    val fraction: Double?,
    val anchor: String? = null,
)

private data class OpenedBookState(
    val content: BookContent,
    val initialLocator: Locator,
)

private fun parsePositionJson(raw: String?): ParsedPosition? {
    if (raw.isNullOrBlank()) return null
    val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
    val cfi = (obj["cfi"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    val sectionIndex = (obj["sectionIndex"] as? JsonPrimitive)?.intOrNull
    val fraction = (obj["fraction"] as? JsonPrimitive)?.doubleOrNull
    val anchor = (obj["anchor"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    return ParsedPosition(cfi, sectionIndex, fraction, anchor)
}

private fun resolveLocator(content: BookContent, rawJson: String?): Locator {
    val parsed = parsePositionJson(rawJson) ?: return Locator(0, 0, 0)
    if (!parsed.anchor.isNullOrBlank() && parsed.sectionIndex != null && parsed.sectionIndex in content.chapters.indices) {
        val block = content.blockForAnchor(parsed.sectionIndex, parsed.anchor) ?: 0
        return Locator(parsed.sectionIndex, block, 0)
    }
    return BookLocations.resolvePosition(
        content = content,
        cfi = parsed.cfi,
        sectionIndex = parsed.sectionIndex,
        fraction = parsed.fraction,
    ) ?: Locator(0, 0, 0)
}

private fun emitPosition(
    content: BookContent,
    locator: Locator,
    onPosition: (Locator, String, Double, String) -> Unit,
) {
    val json = BookLocations.encodePosition(content, locator)
    val fraction = content.fractionOf(locator).coerceIn(0.0, 1.0)
    onPosition(locator, json, fraction * 100.0, BookLocations.labelFor(content, locator))
}

/** KB-bounded bitmap cache so large illustrated books cannot exhaust the heap. */
private class BitmapMemoryCache(maxKilobytes: Int) : LruCache<String, Bitmap>(maxKilobytes) {
    override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
}

private fun newBitmapCache(): LruCache<String, Bitmap> = BitmapMemoryCache(32 * 1024)

private fun readerTextSelectionColors(theme: ReaderTheme): TextSelectionColors = when (theme) {
    ReaderTheme.DARK, ReaderTheme.AMOLED -> TextSelectionColors(
        handleColor = MythosPalette.GoldenEmber,
        backgroundColor = MythosPalette.GoldenEmber.copy(alpha = 0.35f),
    )
    ReaderTheme.LIGHT, ReaderTheme.SEPIA -> TextSelectionColors(
        handleColor = MythosPalette.AncientCopper,
        backgroundColor = MythosPalette.GoldenEmber.copy(alpha = 0.42f),
    )
}

@Composable
fun EpubMobiReaderView(
    localFile: File,
    filename: String,
    initialPositionJson: String?,
    jumpPositionJson: String?,
    theme: ReaderTheme,
    fontSizeSp: Int,
    continuousScroll: Boolean = false,
    highlights: List<AnnotationEntity> = emptyList(),
    activeSpokenSpan: SpokenTextSpan? = null,
    chromeVisible: Boolean = true,
    onBookLoaded: (BookContent) -> Unit = {},
    onLocatorChanged: (Locator) -> Unit = {},
    onRelocate: (positionJson: String, percent: Double, label: String) -> Unit,
    onCenterTap: () -> Unit,
    onJumpConsumed: () -> Unit,
    onHighlightSelection: (ReaderHighlightSelection) -> Unit = {},
    onHighlightClick: (highlightId: Long) -> Unit = {},
    onSelectionCopied: () -> Unit = {},
    onLog: (LogLevel, String, Throwable?) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier,
) {
    var openedState by remember(localFile.absolutePath) { mutableStateOf<OpenedBookState?>(null) }
    var loadError by remember(localFile.absolutePath) { mutableStateOf<String?>(null) }
    val bookRef = remember(localFile.absolutePath) { AtomicReference<NativeBook?>(null) }
    val currentInitialPosition by rememberUpdatedState(initialPositionJson)
    val currentOnBookLoaded by rememberUpdatedState(onBookLoaded)
    val currentOnLocatorChanged by rememberUpdatedState(onLocatorChanged)

    LaunchedEffect(localFile.absolutePath) {
        loadError = null
        openedState = null
        bookRef.getAndSet(null)?.let { old -> runCatching { old.close() } }
        var openedBook: NativeBook? = null
        try {
            val (opened, startLocator) = withContext(Dispatchers.IO) {
                val book = NativeBookLoader.open(localFile)
                openedBook = book
                val initial = resolveLocator(book.content, currentInitialPosition)
                book to initial
            }
            ensureActive()
            bookRef.set(opened)
            openedBook = null
            openedState = OpenedBookState(opened.content, startLocator)
            currentOnBookLoaded(opened.content)
            currentOnLocatorChanged(startLocator)
            onLog(
                LogLevel.INFO,
                "Opened native ${opened.content.format} book ($filename): " +
                    "${opened.content.chapters.size} sections, ${opened.content.toc.size} TOC entries",
                null,
            )
        } catch (err: CancellationException) {
            openedBook?.let { leaked -> runCatching { leaked.close() } }
            throw err
        } catch (err: Throwable) {
            openedBook?.let { leaked -> runCatching { leaked.close() } }
            val message = err.localizedMessage ?: err.javaClass.simpleName
            loadError = "Could not open book: $message"
            onLog(LogLevel.ERROR, "Native EPUB/MOBI open failed ($filename): $message", err)
        }
    }

    DisposableEffect(localFile.absolutePath) {
        onDispose {
            bookRef.getAndSet(null)?.let { old -> runCatching { old.close() } }
        }
    }

    val currentOnRelocate by rememberUpdatedState(onRelocate)
    val currentOnJumpConsumed by rememberUpdatedState(onJumpConsumed)
    val currentOnLog by rememberUpdatedState(onLog)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(theme.bgArgb)),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = openedState
        when {
            loadError != null -> {
                Text(
                    text = loadError!!,
                    color = Color(theme.fgArgb),
                    modifier = Modifier.padding(24.dp),
                )
            }
            loaded == null -> {
                CircularProgressIndicator(color = Color(theme.fgArgb))
            }
            else -> {
                var anchorLocator by remember(loaded.content) { mutableStateOf(loaded.initialLocator) }
                val onModePosition: (Locator, String, Double, String) -> Unit = { locator, json, percent, label ->
                    anchorLocator = locator
                    currentOnLocatorChanged(locator)
                    currentOnRelocate(json, percent, label)
                }
                if (continuousScroll) {
                    ContinuousScrollBookReader(
                        content = loaded.content,
                        initialLocator = anchorLocator,
                        jumpPositionJson = jumpPositionJson,
                        theme = theme,
                        fontSizeSp = fontSizeSp,
                        highlights = highlights,
                        activeSpokenSpan = activeSpokenSpan,
                        chromeVisible = chromeVisible,
                        onPosition = onModePosition,
                        onJumpConsumed = { currentOnJumpConsumed() },
                        onCenterTap = onCenterTap,
                        onHighlightSelection = onHighlightSelection,
                        onHighlightClick = onHighlightClick,
                        onSelectionCopied = onSelectionCopied,
                        onLog = { level, msg, err -> currentOnLog(level, msg, err) },
                    )
                } else {
                    PaginatedBookReader(
                        content = loaded.content,
                        initialLocator = anchorLocator,
                        jumpPositionJson = jumpPositionJson,
                        theme = theme,
                        fontSizeSp = fontSizeSp,
                        highlights = highlights,
                        activeSpokenSpan = activeSpokenSpan,
                        chromeVisible = chromeVisible,
                        onPosition = onModePosition,
                        onJumpConsumed = { currentOnJumpConsumed() },
                        onCenterTap = onCenterTap,
                        onHighlightSelection = onHighlightSelection,
                        onHighlightClick = onHighlightClick,
                        onSelectionCopied = onSelectionCopied,
                        onLog = { level, msg, err -> currentOnLog(level, msg, err) },
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Paginated mode (lazy chapter-windowed pagination)
// ---------------------------------------------------------------------------------------------

private data class PageTextSlice(
    val annotated: AnnotatedString,
    val charStart: Int,
    val style: TextStyle,
    val role: TextRole,
    val align: TextAlign,
    val indent: Int,
)

private sealed interface PageItem {
    val blockIndex: Int

    data class Text(val slice: PageTextSlice, override val blockIndex: Int) : PageItem
    data class Image(val key: String, val alt: String?, override val blockIndex: Int) : PageItem
    data class Rule(override val blockIndex: Int) : PageItem
}

private data class ReaderPage(
    val startLocator: Locator,
    val items: List<PageItem>,
)

private sealed interface WindowPage {
    data class Content(val page: ReaderPage) : WindowPage
    data class ChapterEdge(val atEnd: Boolean) : WindowPage
}

private data class PaginationLayoutKey(
    val widthPx: Int,
    val heightPx: Int,
    val fontSizeSp: Int,
    val density: Float,
    val fontScale: Float,
)

private sealed interface NavigationTarget {
    data class ToLocator(val locator: Locator) : NavigationTarget
    data class ToChapterStart(val chapterIndex: Int) : NavigationTarget
    data class ToChapterEnd(val chapterIndex: Int) : NavigationTarget
}

private data class PagerSession(
    val id: Int,
    val chapterIndex: Int,
    val pages: List<ReaderPage>,
    val initialPageInChapter: Int,
    val prevSlotPresent: Boolean,
    val nextSlotPresent: Boolean,
) {
    val contentOffset: Int get() = if (prevSlotPresent) 1 else 0
    val totalWindowPages: Int get() = pages.size + (if (prevSlotPresent) 1 else 0) + (if (nextSlotPresent) 1 else 0)
    val initialPagerIndex: Int get() = (contentOffset + initialPageInChapter).coerceIn(0, (totalWindowPages - 1).coerceAtLeast(0))

    fun windowPageAt(pagerIndex: Int): WindowPage? {
        if (prevSlotPresent && pagerIndex == 0) return WindowPage.ChapterEdge(atEnd = true)
        val contentIndex = pagerIndex - contentOffset
        if (contentIndex in pages.indices) return WindowPage.Content(pages[contentIndex])
        if (nextSlotPresent && pagerIndex == contentOffset + pages.size) return WindowPage.ChapterEdge(atEnd = false)
        return null
    }
}

private data class BlockStyleKey(
    val role: TextRole,
    val headingLevel: Int,
    val align: com.mythos.library.feature.reader.engine.TextAlign,
)

private const val PAGE_HORIZONTAL_PADDING_DP = 22
private const val PAGE_TOP_PADDING_DP = 64
private const val PAGE_BOTTOM_PADDING_DP = 56
private const val PARAGRAPH_SPACING_DP = 10
private const val RULE_HEIGHT_DP = 24
private const val INDENT_STEP_DP = 14
private const val MAX_IMAGE_DIMENSION_PX = 1600
private const val CHAPTER_PAGE_CACHE_SIZE = 24
private const val SCROLL_LOAD_AHEAD_THRESHOLD = 12
private const val SCROLL_LOAD_BEHIND_THRESHOLD = 4

private fun RichText.toAnnotatedString(): AnnotatedString {
    if (styles.isEmpty() && links.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        for (link in links) {
            val start = link.start.coerceIn(0, text.length)
            val end = link.end.coerceIn(start, text.length)
            if (start < end) addStyle(SpanStyle(textDecoration = TextDecoration.Underline), start, end)
        }
        for (styleRange in styles) {
            val span = when (styleRange.style) {
                InlineStyle.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
                InlineStyle.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
                InlineStyle.UNDERLINE -> SpanStyle(textDecoration = TextDecoration.Underline)
                InlineStyle.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                InlineStyle.SUPERSCRIPT -> SpanStyle(baselineShift = BaselineShift.Superscript)
                InlineStyle.SUBSCRIPT -> SpanStyle(baselineShift = BaselineShift.Subscript)
                InlineStyle.MONOSPACE -> SpanStyle(fontFamily = FontFamily.Monospace)
                InlineStyle.SMALL -> null
            } ?: continue
            val start = styleRange.start.coerceIn(0, text.length)
            val end = styleRange.end.coerceIn(start, text.length)
            if (start < end) addStyle(span, start, end)
        }
    }
}

private fun sliceAnnotated(source: AnnotatedString, start: Int, end: Int): AnnotatedString {
    if (start <= 0 && end >= source.length) return source
    val safeStart = start.coerceIn(0, source.length)
    val safeEnd = end.coerceIn(safeStart, source.length)
    if (source.spanStyles.isEmpty()) return AnnotatedString(source.text.substring(safeStart, safeEnd))
    return buildAnnotatedString {
        append(source.text.substring(safeStart, safeEnd))
        for (range in source.spanStyles) {
            val spanStart = maxOf(range.start, safeStart)
            val spanEnd = minOf(range.end, safeEnd)
            if (spanStart < spanEnd) addStyle(range.item, spanStart - safeStart, spanEnd - safeStart)
        }
    }
}

private fun blockTextStyle(block: Block.Text, baseSizeSp: Int): TextStyle {
    val scale = when (block.role) {
        TextRole.HEADING -> when (block.headingLevel) {
            1 -> 1.5f
            2 -> 1.32f
            3 -> 1.18f
            else -> 1.08f
        }
        TextRole.PREFORMATTED -> 0.88f
        TextRole.CAPTION -> 0.9f
        else -> 1f
    }
    val size = (baseSizeSp * scale).coerceAtLeast(10f)
    val lineHeightMultiplier = if (block.role == TextRole.PREFORMATTED) 1.35f else 1.55f
    val textAlign = when (block.align) {
        com.mythos.library.feature.reader.engine.TextAlign.START -> TextAlign.Start
        com.mythos.library.feature.reader.engine.TextAlign.CENTER -> TextAlign.Center
        com.mythos.library.feature.reader.engine.TextAlign.END -> TextAlign.End
        com.mythos.library.feature.reader.engine.TextAlign.JUSTIFY -> TextAlign.Justify
    }
    return TextStyle(
        fontSize = size.sp,
        lineHeight = (size * lineHeightMultiplier).sp,
        fontWeight = if (block.role == TextRole.HEADING) FontWeight.Bold else FontWeight.Normal,
        fontStyle = if (block.role == TextRole.BLOCKQUOTE) FontStyle.Italic else FontStyle.Normal,
        fontFamily = if (block.role == TextRole.PREFORMATTED) FontFamily.Monospace else FontFamily.Serif,
        textAlign = textAlign,
    )
}

private class PageAccumulator(
    private val paragraphSpacingPx: Float,
) {
    val items = ArrayList<PageItem>()
    var usedHeight = 0f
        private set
    private var startLocator: Locator? = null

    fun add(item: PageItem, height: Float, locator: Locator) {
        if (items.isEmpty()) {
            startLocator = locator
        } else {
            usedHeight += paragraphSpacingPx
        }
        items.add(item)
        usedHeight += height
    }

    fun build(): ReaderPage? {
        val start = startLocator ?: return null
        return ReaderPage(start, items.toList())
    }
}

private suspend fun paginateChapter(
    chapterIndex: Int,
    blocks: List<Block>,
    textMeasurer: TextMeasurer,
    widthPx: Int,
    heightPx: Int,
    fontSizeSp: Int,
    density: Density,
): List<ReaderPage> {
    if (widthPx <= 0 || heightPx <= 0 || blocks.isEmpty()) return emptyList()
    val paragraphSpacingPx = with(density) { PARAGRAPH_SPACING_DP.dp.toPx() }
    val ruleHeightPx = with(density) { RULE_HEIGHT_DP.dp.toPx() }
    val indentStepPx = with(density) { INDENT_STEP_DP.dp.toPx() }
    val styleCache = HashMap<BlockStyleKey, TextStyle>()
    val pages = ArrayList<ReaderPage>()
    var current = PageAccumulator(paragraphSpacingPx)

    fun flush() {
        current.build()?.let(pages::add)
        current = PageAccumulator(paragraphSpacingPx)
    }

    for ((blockIndex, block) in blocks.withIndex()) {
        currentCoroutineContext().ensureActive()
        when (block) {
            is Block.Text -> {
                val annotated = block.text.toAnnotatedString()
                if (annotated.isEmpty()) continue
                val style = styleCache.getOrPut(BlockStyleKey(block.role, block.headingLevel, block.align)) {
                    blockTextStyle(block, fontSizeSp)
                }
                val indentPx = (block.indent * indentStepPx).toInt()
                val textWidth = (widthPx - indentPx).coerceAtLeast(1)
                val layout = textMeasurer.measure(
                    text = annotated,
                    style = style,
                    constraints = Constraints(maxWidth = textWidth),
                )
                val lineCount = layout.lineCount
                var line = 0
                while (line < lineCount) {
                    currentCoroutineContext().ensureActive()
                    val spacing = if (current.items.isEmpty()) 0f else paragraphSpacingPx
                    val available = heightPx - current.usedHeight - spacing
                    if (available <= 0f && current.items.isNotEmpty()) {
                        flush()
                        continue
                    }
                    val lineTop = layout.getLineTop(line)
                    var endLine = line + 1
                    while (endLine < lineCount) {
                        val bottom = layout.getLineBottom(endLine)
                        if (bottom - lineTop <= available) endLine++ else break
                    }
                    val firstLineHeight = layout.getLineBottom(line) - lineTop
                    if (endLine == line + 1 && firstLineHeight > available && current.items.isNotEmpty()) {
                        flush()
                        continue
                    }
                    val charStart = layout.getLineStart(line).coerceIn(0, annotated.length)
                    var charEnd = layout.getLineEnd(endLine - 1).coerceIn(charStart, annotated.length)
                    if (charEnd <= charStart) charEnd = minOf(annotated.length, charStart + 1)
                    val sliceHeight = layout.getLineBottom(endLine - 1) - lineTop
                    val item = PageItem.Text(
                        slice = PageTextSlice(
                            annotated = sliceAnnotated(annotated, charStart, charEnd),
                            charStart = charStart,
                            style = style,
                            role = block.role,
                            align = style.textAlign,
                            indent = block.indent,
                        ),
                        blockIndex = blockIndex,
                    )
                    current.add(item, sliceHeight, Locator(chapterIndex, blockIndex, charStart))
                    line = endLine
                    if (line < lineCount) flush()
                }
            }
            is Block.Image -> {
                if (current.items.isNotEmpty()) flush()
                current.add(
                    PageItem.Image(block.key, block.alt, blockIndex),
                    heightPx.toFloat(),
                    Locator(chapterIndex, blockIndex, 0),
                )
                flush()
            }
            is Block.Rule -> {
                val spacing = if (current.items.isEmpty()) 0f else paragraphSpacingPx
                if (current.items.isNotEmpty() && current.usedHeight + spacing + ruleHeightPx > heightPx) {
                    flush()
                }
                current.add(
                    PageItem.Rule(blockIndex),
                    ruleHeightPx,
                    Locator(chapterIndex, blockIndex, 0),
                )
            }
        }
    }
    flush()
    return pages
}

private fun compareLocators(a: Locator, b: Locator): Int {
    if (a.chapter != b.chapter) return a.chapter.compareTo(b.chapter)
    if (a.block != b.block) return a.block.compareTo(b.block)
    return a.charOffset.compareTo(b.charOffset)
}

private fun pageForLocator(pages: List<ReaderPage>, locator: Locator): Int {
    if (pages.isEmpty()) return 0
    var result = 0
    for (index in pages.indices) {
        if (compareLocators(pages[index].startLocator, locator) <= 0) {
            result = index
        } else {
            break
        }
    }
    return result.coerceIn(0, pages.lastIndex)
}

@Composable
private fun PaginatedBookReader(
    content: BookContent,
    initialLocator: Locator,
    jumpPositionJson: String?,
    theme: ReaderTheme,
    fontSizeSp: Int,
    highlights: List<AnnotationEntity>,
    activeSpokenSpan: SpokenTextSpan?,
    chromeVisible: Boolean,
    onPosition: (Locator, String, Double, String) -> Unit,
    onJumpConsumed: () -> Unit,
    onCenterTap: () -> Unit,
    onHighlightSelection: (ReaderHighlightSelection) -> Unit,
    onHighlightClick: (Long) -> Unit,
    onSelectionCopied: () -> Unit,
    onLog: (LogLevel, String, Throwable?) -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(theme.bgArgb)),
    ) {
        val density = LocalDensity.current
        val viewportHeightPx = with(density) { maxHeight.toPx() }
        val contentWidthPx = with(density) {
            (maxWidth - (PAGE_HORIZONTAL_PADDING_DP * 2).dp).coerceAtLeast(0.dp).roundToPx()
        }
        val contentHeightPx = with(density) {
            (maxHeight - (PAGE_TOP_PADDING_DP + PAGE_BOTTOM_PADDING_DP).dp).coerceAtLeast(0.dp).roundToPx()
        }
        val layoutKey = PaginationLayoutKey(
            widthPx = contentWidthPx,
            heightPx = contentHeightPx,
            fontSizeSp = fontSizeSp,
            density = density.density,
            fontScale = density.fontScale,
        )
        val textMeasurer = rememberTextMeasurer(cacheSize = 0)
        val paginationMutex = remember { Mutex() }
        val bitmapCache = remember(content) { newBitmapCache() }
        val chapterCache = remember(content, layoutKey) { LruCache<Int, List<ReaderPage>>(CHAPTER_PAGE_CACHE_SIZE) }
        val coroutineScope = rememberCoroutineScope()
        val focusManager = LocalFocusManager.current
        val selectionColors = remember(theme) { readerTextSelectionColors(theme) }
        val currentOnLog by rememberUpdatedState(onLog)
        val currentOnJumpConsumed by rememberUpdatedState(onJumpConsumed)
        val currentOnPosition by rememberUpdatedState(onPosition)
        val currentOnCenterTap by rememberUpdatedState(onCenterTap)
        val currentOnHighlightSelection by rememberUpdatedState(onHighlightSelection)
        val currentOnHighlightClick by rememberUpdatedState(onHighlightClick)
        val currentOnSelectionCopied by rememberUpdatedState(onSelectionCopied)

        var session by remember(content, layoutKey) { mutableStateOf<PagerSession?>(null) }
        var resolvedPrevChapter by remember(content, layoutKey) { mutableStateOf<Int?>(null) }
        var resolvedNextChapter by remember(content, layoutKey) { mutableStateOf<Int?>(null) }
        var cacheRevision by remember(content, layoutKey) { mutableIntStateOf(0) }
        var nextSessionId by remember(content, layoutKey) { mutableIntStateOf(0) }
        var pendingNavigation by remember(content) {
            mutableStateOf<NavigationTarget>(NavigationTarget.ToLocator(initialLocator))
        }
        var loadRequestNonce by remember(content) { mutableIntStateOf(0) }
        var currentPageInChapter by remember(content, layoutKey) { mutableIntStateOf(0) }
        var isPagerScrolling by remember(content, layoutKey) { mutableStateOf(false) }
        var emptyBook by remember(content, layoutKey) { mutableStateOf(false) }
        var paginationError by remember(content, layoutKey) { mutableStateOf<String?>(null) }

        val selectionHost = rememberReaderSelectionHost(
            onHighlightText = { selectedText, color, openNoteEditor ->
                val active = session ?: return@rememberReaderSelectionHost
                val page = active.pages.getOrNull(currentPageInChapter) ?: return@rememberReaderSelectionHost
                val visibleSlices = page.items.mapNotNull { item ->
                    if (item is PageItem.Text) {
                        VisibleTextSlice(
                            chapterIndex = page.startLocator.chapter,
                            blockIndex = item.blockIndex,
                            charStartInBlock = item.slice.charStart,
                            text = item.slice.annotated.text,
                        )
                    } else {
                        null
                    }
                }
                val anchor = HighlightAnchorEngine.findSelectionAnchor(selectedText, visibleSlices)
                val positionJson = if (anchor != null) {
                    BookLocations.encodeHighlightPosition(
                        content = content,
                        chapterIndex = anchor.chapterIndex,
                        startBlock = anchor.startBlock,
                        startOffset = anchor.startOffset,
                        endBlock = anchor.endBlock,
                        endOffset = anchor.endOffset,
                    )
                } else {
                    BookLocations.encodePosition(content, page.startLocator)
                }
                val locLocator = anchor?.let { Locator(it.chapterIndex, it.startBlock, it.startOffset) } ?: page.startLocator
                currentOnHighlightSelection(
                    ReaderHighlightSelection(
                        selectedText = selectedText,
                        positionJson = positionJson,
                        locationLabel = BookLocations.labelFor(content, locLocator),
                        color = color,
                        openNoteEditor = openNoteEditor,
                    ),
                )
            },
            onCopiedText = { currentOnSelectionCopied() },
        )

        suspend fun ensureChapterPaginated(chapterIndex: Int): List<ReaderPage> {
            chapterCache.get(chapterIndex)?.let { return it }
            val chapter = content.chapters.getOrNull(chapterIndex) ?: return emptyList()
            val blocks = withContext(Dispatchers.IO) { chapter.blocks }
            val computed = try {
                withContext(Dispatchers.Default) {
                    paginationMutex.withLock {
                        paginateChapter(
                            chapterIndex = chapter.index,
                            blocks = blocks,
                            textMeasurer = textMeasurer,
                            widthPx = layoutKey.widthPx,
                            heightPx = layoutKey.heightPx,
                            fontSizeSp = layoutKey.fontSizeSp,
                            density = density,
                        )
                    }
                }
            } catch (err: CancellationException) {
                throw err
            } catch (err: Throwable) {
                currentOnLog(
                    LogLevel.WARN,
                    "Background pagination failed for section ${chapter.index}, retrying on main thread: " +
                        (err.localizedMessage ?: err.javaClass.simpleName),
                    err,
                )
                paginationMutex.withLock {
                    paginateChapter(
                        chapterIndex = chapter.index,
                        blocks = blocks,
                        textMeasurer = textMeasurer,
                        widthPx = layoutKey.widthPx,
                        heightPx = layoutKey.heightPx,
                        fontSizeSp = layoutKey.fontSizeSp,
                        density = density,
                    )
                }
            }
            chapterCache.put(chapterIndex, computed)
            cacheRevision += 1
            return computed
        }

        suspend fun findNonEmptyChapterForward(startIndex: Int): Pair<Int, List<ReaderPage>>? {
            for (idx in startIndex until content.chapters.size) {
                val pages = ensureChapterPaginated(idx)
                if (pages.isNotEmpty()) return idx to pages
            }
            return null
        }

        suspend fun findNonEmptyChapterBackward(startIndex: Int): Pair<Int, List<ReaderPage>>? {
            for (idx in startIndex downTo 0) {
                val pages = ensureChapterPaginated(idx)
                if (pages.isNotEmpty()) return idx to pages
            }
            return null
        }

        LaunchedEffect(content, jumpPositionJson) {
            if (!jumpPositionJson.isNullOrBlank()) {
                val target = withContext(Dispatchers.IO) { resolveLocator(content, jumpPositionJson) }
                pendingNavigation = NavigationTarget.ToLocator(target)
                loadRequestNonce += 1
                currentOnJumpConsumed()
            }
        }

        // Load only the target chapter first so the book opens immediately, then pre-paginate neighbors.
        LaunchedEffect(content, layoutKey, loadRequestNonce) {
            if (layoutKey.widthPx <= 0 || layoutKey.heightPx <= 0) return@LaunchedEffect
            if (content.chapters.isEmpty()) {
                emptyBook = true
                session = null
                return@LaunchedEffect
            }
            paginationError = null
            emptyBook = false
            try {
                val target = pendingNavigation
                val requestedChapter = when (target) {
                    is NavigationTarget.ToLocator -> target.locator.chapter
                    is NavigationTarget.ToChapterStart -> target.chapterIndex
                    is NavigationTarget.ToChapterEnd -> target.chapterIndex
                }.coerceIn(0, content.chapters.lastIndex)

                val directPages = ensureChapterPaginated(requestedChapter)
                val (resolvedChapter, pages, fallbackUsed) = when {
                    directPages.isNotEmpty() -> Triple(requestedChapter, directPages, false)
                    target is NavigationTarget.ToChapterEnd -> {
                        val backward = findNonEmptyChapterBackward(requestedChapter - 1)
                            ?: findNonEmptyChapterForward(requestedChapter + 1)
                        if (backward != null) Triple(backward.first, backward.second, true) else Triple(-1, emptyList(), true)
                    }
                    else -> {
                        val forward = findNonEmptyChapterForward(requestedChapter + 1)
                            ?: findNonEmptyChapterBackward(requestedChapter - 1)
                        if (forward != null) Triple(forward.first, forward.second, true) else Triple(-1, emptyList(), true)
                    }
                }

                if (resolvedChapter < 0 || pages.isEmpty()) {
                    emptyBook = true
                    session = null
                    return@LaunchedEffect
                }

                val targetPage = when {
                    target is NavigationTarget.ToChapterEnd -> pages.lastIndex
                    fallbackUsed || target is NavigationTarget.ToChapterStart -> 0
                    target is NavigationTarget.ToLocator -> pageForLocator(pages, target.locator)
                    else -> 0
                }.coerceIn(0, pages.lastIndex)

                currentPageInChapter = targetPage
                resolvedPrevChapter = (resolvedChapter - 1).takeIf { it >= 0 }
                resolvedNextChapter = (resolvedChapter + 1).takeIf { it < content.chapters.size }
                nextSessionId += 1
                session = PagerSession(
                    id = nextSessionId,
                    chapterIndex = resolvedChapter,
                    pages = pages,
                    initialPageInChapter = targetPage,
                    prevSlotPresent = resolvedChapter > 0,
                    nextSlotPresent = resolvedChapter < content.chapters.lastIndex,
                )
            } catch (err: CancellationException) {
                throw err
            } catch (err: Throwable) {
                val message = err.localizedMessage ?: err.javaClass.simpleName
                paginationError = "Could not lay out book: $message"
                currentOnLog(LogLevel.ERROR, "Pagination failed: $message", err)
            }
        }

        // Pre-paginate adjacent non-empty chapters in the background for seamless chapter turns.
        val activeChapterIndex = session?.chapterIndex
        LaunchedEffect(content, layoutKey, activeChapterIndex) {
            val chapterIdx = activeChapterIndex ?: return@LaunchedEffect
            try {
                val nextMatch = findNonEmptyChapterForward(chapterIdx + 1)
                resolvedNextChapter = nextMatch?.first
                val prevMatch = findNonEmptyChapterBackward(chapterIdx - 1)
                resolvedPrevChapter = prevMatch?.first

                // If all chapters on one side turned out empty, trim the unreachable edge slot once idle.
                val currentSession = session ?: return@LaunchedEffect
                if (currentSession.chapterIndex != chapterIdx) return@LaunchedEffect
                val needPrevTrim = currentSession.prevSlotPresent && prevMatch == null
                val needNextTrim = currentSession.nextSlotPresent && nextMatch == null
                if ((needPrevTrim || needNextTrim) && !isPagerScrolling) {
                    nextSessionId += 1
                    session = currentSession.copy(
                        id = nextSessionId,
                        initialPageInChapter = currentPageInChapter.coerceIn(0, currentSession.pages.lastIndex),
                        prevSlotPresent = prevMatch != null,
                        nextSlotPresent = nextMatch != null,
                    )
                }
            } catch (err: CancellationException) {
                throw err
            } catch (err: Throwable) {
                currentOnLog(
                    LogLevel.WARN,
                    "Background neighbor pagination failed around section $chapterIdx: " +
                        (err.localizedMessage ?: err.javaClass.simpleName),
                    err,
                )
            }
        }

        val activeSession = session
        when {
            paginationError != null -> {
                Text(
                    text = paginationError!!,
                    color = Color(theme.fgArgb),
                    modifier = Modifier.padding(24.dp),
                )
            }
            emptyBook -> {
                Text(
                    text = "This book has no readable content.",
                    color = Color(theme.fgArgb),
                    modifier = Modifier.padding(24.dp),
                )
            }
            activeSession == null -> {
                CircularProgressIndicator(color = Color(theme.fgArgb))
            }
            else -> {
                key(activeSession.id) {
                    val pagerState = rememberPagerState(initialPage = activeSession.initialPagerIndex) {
                        activeSession.totalWindowPages
                    }

                    LaunchedEffect(pagerState) {
                        snapshotFlow { pagerState.isScrollInProgress }.collect { scrolling ->
                            isPagerScrolling = scrolling
                            if (scrolling) focusManager.clearFocus()
                        }
                    }

                    LaunchedEffect(pagerState) {
                        snapshotFlow { pagerState.currentPage }.drop(1).collect {
                            focusManager.clearFocus()
                        }
                    }

                    LaunchedEffect(pagerState, activeSession) {
                        snapshotFlow { pagerState.settledPage }.collect { settledIndex ->
                            when (val windowPage = activeSession.windowPageAt(settledIndex)) {
                                is WindowPage.Content -> {
                                    currentPageInChapter = (settledIndex - activeSession.contentOffset)
                                        .coerceIn(0, activeSession.pages.lastIndex)
                                    pendingNavigation = NavigationTarget.ToLocator(windowPage.page.startLocator)
                                    emitPosition(content, windowPage.page.startLocator, currentOnPosition)
                                }
                                is WindowPage.ChapterEdge -> {
                                    val targetChapter = if (windowPage.atEnd) resolvedPrevChapter else resolvedNextChapter
                                    if (targetChapter == null) {
                                        val fallbackPage = if (windowPage.atEnd) 0 else activeSession.pages.lastIndex
                                        pagerState.scrollToPage(activeSession.contentOffset + fallbackPage)
                                        return@collect
                                    }
                                    val cached = chapterCache.get(targetChapter)
                                    if (cached != null && cached.isNotEmpty()) {
                                        val landingPage = if (windowPage.atEnd) cached.lastIndex else 0
                                        val landingLocator = cached[landingPage].startLocator
                                        currentPageInChapter = landingPage
                                        pendingNavigation = NavigationTarget.ToLocator(landingLocator)
                                        resolvedPrevChapter = if (!windowPage.atEnd) {
                                            activeSession.chapterIndex
                                        } else {
                                            (targetChapter - 1).takeIf { it >= 0 }
                                        }
                                        resolvedNextChapter = if (windowPage.atEnd) {
                                            activeSession.chapterIndex
                                        } else {
                                            (targetChapter + 1).takeIf { it < content.chapters.size }
                                        }
                                        nextSessionId += 1
                                        session = PagerSession(
                                            id = nextSessionId,
                                            chapterIndex = targetChapter,
                                            pages = cached,
                                            initialPageInChapter = landingPage,
                                            prevSlotPresent = targetChapter > 0,
                                            nextSlotPresent = targetChapter < content.chapters.lastIndex,
                                        )
                                    } else {
                                        pendingNavigation = if (windowPage.atEnd) {
                                            NavigationTarget.ToChapterEnd(targetChapter)
                                        } else {
                                            NavigationTarget.ToChapterStart(targetChapter)
                                        }
                                        loadRequestNonce += 1
                                    }
                                }
                                null -> Unit
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .readerTapGesture(key = activeSession.id, textToolbar = selectionHost.toolbar) { xFraction ->
                                when {
                                    xFraction < 0.28f -> {
                                        val target = (pagerState.currentPage - 1).coerceAtLeast(0)
                                        if (target != pagerState.currentPage) {
                                            coroutineScope.launch { pagerState.animateScrollToPage(target) }
                                        }
                                    }
                                    xFraction > 0.72f -> {
                                        val target = (pagerState.currentPage + 1)
                                            .coerceAtMost(activeSession.totalWindowPages - 1)
                                        if (target != pagerState.currentPage) {
                                            coroutineScope.launch { pagerState.animateScrollToPage(target) }
                                        }
                                    }
                                    else -> currentOnCenterTap()
                                }
                            },
                    ) {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize(),
                        ) { pageIndex ->
                            val pageToRender: ReaderPage? = when (val wp = activeSession.windowPageAt(pageIndex)) {
                                is WindowPage.Content -> wp.page
                                is WindowPage.ChapterEdge -> {
                                    // Read cacheRevision so edge pages recompose as soon as neighbor pagination finishes.
                                    val targetChapter = if (cacheRevision >= 0) {
                                        if (wp.atEnd) resolvedPrevChapter else resolvedNextChapter
                                    } else {
                                        null
                                    }
                                    val edgePages = targetChapter?.let { chapterCache.get(it) }
                                    if (!edgePages.isNullOrEmpty()) {
                                        if (wp.atEnd) edgePages.last() else edgePages.first()
                                    } else {
                                        null
                                    }
                                }
                                null -> null
                            }
                            if (pageToRender != null) {
                                val chapterHighlights = remember(content, pageToRender.startLocator.chapter, highlights) {
                                    HighlightAnchorEngine.resolveChapterHighlights(
                                        content = content,
                                        chapterIndex = pageToRender.startLocator.chapter,
                                        highlights = highlights,
                                    )
                                }
                                CompositionLocalProvider(
                                    LocalTextSelectionColors provides selectionColors,
                                    LocalTextToolbar provides selectionHost.toolbar,
                                    LocalClipboardManager provides selectionHost.clipboard,
                                ) {
                                    SelectionContainer(modifier = Modifier.fillMaxSize()) {
                                        PaginatedPageContent(
                                            page = pageToRender,
                                            content = content,
                                            theme = theme,
                                            bitmapCache = bitmapCache,
                                            chapterHighlights = chapterHighlights,
                                            activeSpokenSpan = activeSpokenSpan,
                                            onHighlightClick = { currentOnHighlightClick(it) },
                                        )
                                    }
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color(theme.bgArgb)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(color = Color(theme.fgArgb))
                                }
                            }
                        }

                        SelectionHighlightBar(
                            host = selectionHost,
                            viewportHeightPx = viewportHeightPx,
                            chromeVisible = chromeVisible,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PaginatedPageContent(
    page: ReaderPage,
    content: BookContent,
    theme: ReaderTheme,
    bitmapCache: LruCache<String, Bitmap>,
    chapterHighlights: Map<Int, List<HighlightSpan>>,
    activeSpokenSpan: SpokenTextSpan?,
    onHighlightClick: (Long) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(theme.bgArgb))
            .padding(
                start = PAGE_HORIZONTAL_PADDING_DP.dp,
                end = PAGE_HORIZONTAL_PADDING_DP.dp,
                top = PAGE_TOP_PADDING_DP.dp,
                bottom = PAGE_BOTTOM_PADDING_DP.dp,
            ),
    ) {
        val singleImage = page.items.singleOrNull() as? PageItem.Image
        if (singleImage != null) {
            PageItemView(
                item = singleImage,
                content = content,
                theme = theme,
                bitmapCache = bitmapCache,
                blockHighlights = emptyList(),
                spokenRange = null,
                onHighlightClick = onHighlightClick,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(PARAGRAPH_SPACING_DP.dp),
            ) {
                for (item in page.items) {
                    val spokenRange = activeSpokenSpan?.takeIf {
                        it.chapterIndex == page.startLocator.chapter &&
                            it.blockIndex == item.blockIndex &&
                            it.charEnd > it.charStart
                    }?.let { it.charStart until it.charEnd }
                    PageItemView(
                        item = item,
                        content = content,
                        theme = theme,
                        bitmapCache = bitmapCache,
                        blockHighlights = chapterHighlights[item.blockIndex].orEmpty(),
                        spokenRange = spokenRange,
                        onHighlightClick = onHighlightClick,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun PageItemView(
    item: PageItem,
    content: BookContent,
    theme: ReaderTheme,
    bitmapCache: LruCache<String, Bitmap>,
    blockHighlights: List<HighlightSpan>,
    spokenRange: IntRange?,
    onHighlightClick: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (item) {
        is PageItem.Text -> {
            val displayText = remember(item.slice.annotated, item.slice.charStart, blockHighlights, spokenRange, theme) {
                applyHighlightsToAnnotatedString(
                    source = item.slice.annotated,
                    sliceCharStart = item.slice.charStart,
                    spans = blockHighlights,
                    theme = theme,
                    onHighlightClick = onHighlightClick,
                    spokenRange = spokenRange,
                )
            }
            BasicText(
                text = displayText,
                style = item.slice.style.copy(color = Color(theme.fgArgb)),
                modifier = modifier.padding(start = (item.slice.indent * INDENT_STEP_DP).dp),
            )
        }
        is PageItem.Image -> {
            DisableSelection {
                BookImage(
                    content = content,
                    key = item.key,
                    alt = item.alt,
                    theme = theme,
                    bitmapCache = bitmapCache,
                    modifier = modifier,
                    fitPage = true,
                )
            }
        }
        is PageItem.Rule -> {
            Box(
                modifier = modifier
                    .height(RULE_HEIGHT_DP.dp)
                    .padding(vertical = 8.dp)
                    .fillMaxWidth()
                    .background(Color(theme.fgArgb).copy(alpha = 0.3f)),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Continuous scroll mode (lazy chapter streaming)
// ---------------------------------------------------------------------------------------------

private data class ScrollEntry(
    val chapter: Int,
    val block: Int,
    val blockData: Block,
)

private fun scrollIndexFor(entries: List<ScrollEntry>, locator: Locator): Int {
    if (entries.isEmpty()) return 0
    var result = 0
    for (index in entries.indices) {
        val entry = entries[index]
        val cmp = when {
            entry.chapter != locator.chapter -> entry.chapter.compareTo(locator.chapter)
            else -> entry.block.compareTo(locator.block)
        }
        if (cmp <= 0) result = index else break
    }
    return result.coerceIn(0, entries.lastIndex)
}

private fun entriesForChapter(content: BookContent, chapterIndex: Int): List<ScrollEntry> {
    val chapter = content.chapters.getOrNull(chapterIndex) ?: return emptyList()
    return chapter.blocks.mapIndexed { blockIndex, block ->
        ScrollEntry(chapter.index, blockIndex, block)
    }
}

@Composable
private fun ContinuousScrollBookReader(
    content: BookContent,
    initialLocator: Locator,
    jumpPositionJson: String?,
    theme: ReaderTheme,
    fontSizeSp: Int,
    highlights: List<AnnotationEntity>,
    activeSpokenSpan: SpokenTextSpan?,
    chromeVisible: Boolean,
    onPosition: (Locator, String, Double, String) -> Unit,
    onJumpConsumed: () -> Unit,
    onCenterTap: () -> Unit,
    onHighlightSelection: (ReaderHighlightSelection) -> Unit,
    onHighlightClick: (Long) -> Unit,
    onSelectionCopied: () -> Unit,
    onLog: (LogLevel, String, Throwable?) -> Unit,
) {
    val listState = rememberLazyListState()
    val bitmapCache = remember(content) { newBitmapCache() }
    val selectionColors = remember(theme) { readerTextSelectionColors(theme) }
    val currentOnJumpConsumed by rememberUpdatedState(onJumpConsumed)
    val currentOnPosition by rememberUpdatedState(onPosition)
    val currentOnCenterTap by rememberUpdatedState(onCenterTap)
    val currentOnHighlightSelection by rememberUpdatedState(onHighlightSelection)
    val currentOnHighlightClick by rememberUpdatedState(onHighlightClick)
    val currentOnSelectionCopied by rememberUpdatedState(onSelectionCopied)
    val currentOnLog by rememberUpdatedState(onLog)

    var entries by remember(content) { mutableStateOf<List<ScrollEntry>?>(null) }
    var loadedStartChapter by remember(content) { mutableIntStateOf(0) }
    var loadedEndChapter by remember(content) { mutableIntStateOf(-1) }
    var isExtending by remember(content) { mutableStateOf(false) }
    var currentLocator by remember(content) { mutableStateOf(initialLocator) }
    var pendingJump by remember(content) { mutableStateOf<Locator?>(null) }
    var jumpNonce by remember(content) { mutableIntStateOf(0) }
    var readyForReporting by remember(content) { mutableStateOf(false) }

    val chapterHighlightCache = remember(content, highlights) { HashMap<Int, Map<Int, List<HighlightSpan>>>() }
    val selectionHost = rememberReaderSelectionHost(
        onHighlightText = { selectedText, color, openNoteEditor ->
            val currentList = entries ?: return@rememberReaderSelectionHost
            val visibleSlices = listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                val entry = currentList.getOrNull(info.index) ?: return@mapNotNull null
                val tb = entry.blockData as? Block.Text ?: return@mapNotNull null
                VisibleTextSlice(
                    chapterIndex = entry.chapter,
                    blockIndex = entry.block,
                    charStartInBlock = 0,
                    text = tb.text.text,
                )
            }
            val anchor = HighlightAnchorEngine.findSelectionAnchor(selectedText, visibleSlices)
            val positionJson = if (anchor != null) {
                BookLocations.encodeHighlightPosition(
                    content = content,
                    chapterIndex = anchor.chapterIndex,
                    startBlock = anchor.startBlock,
                    startOffset = anchor.startOffset,
                    endBlock = anchor.endBlock,
                    endOffset = anchor.endOffset,
                )
            } else {
                BookLocations.encodePosition(content, currentLocator)
            }
            val locLocator = anchor?.let { Locator(it.chapterIndex, it.startBlock, it.startOffset) } ?: currentLocator
            currentOnHighlightSelection(
                ReaderHighlightSelection(
                    selectedText = selectedText,
                    positionJson = positionJson,
                    locationLabel = BookLocations.labelFor(content, locLocator),
                    color = color,
                    openNoteEditor = openNoteEditor,
                ),
            )
        },
        onCopiedText = { currentOnSelectionCopied() },
    )

    LaunchedEffect(content, jumpPositionJson) {
        if (!jumpPositionJson.isNullOrBlank()) {
            val resolved = withContext(Dispatchers.IO) { resolveLocator(content, jumpPositionJson) }
            pendingJump = resolved
            jumpNonce += 1
        }
    }

    // Load only the target chapter (+ immediate next chapter) off the main thread for instant open.
    LaunchedEffect(content, jumpNonce) {
        val jump = pendingJump
        val target = jump ?: currentLocator
        val currentList = entries
        if (currentList != null && target.chapter in loadedStartChapter..loadedEndChapter) {
            listState.scrollToItem(scrollIndexFor(currentList, target))
            currentLocator = target
            readyForReporting = true
            if (jump != null) {
                pendingJump = null
                currentOnJumpConsumed()
            }
            return@LaunchedEffect
        }

        readyForReporting = false
        if (content.chapters.isEmpty()) {
            entries = emptyList()
            readyForReporting = true
            if (jump != null) {
                pendingJump = null
                currentOnJumpConsumed()
            }
            return@LaunchedEffect
        }

        val (initialEntries, rangeStart, rangeEnd) = withContext(Dispatchers.IO) {
            val startIdx = target.chapter.coerceIn(0, content.chapters.lastIndex)
            val collected = ArrayList<ScrollEntry>()
            var firstIdx = startIdx
            var lastIdx = startIdx

            // Ensure at least one non-empty chapter is loaded at or after startIdx (or before if needed).
            var cursor = startIdx
            while (cursor < content.chapters.size && collected.isEmpty()) {
                collected.addAll(entriesForChapter(content, cursor))
                lastIdx = cursor
                cursor++
            }
            if (collected.isEmpty()) {
                var back = startIdx - 1
                while (back >= 0 && collected.isEmpty()) {
                    val prev = entriesForChapter(content, back)
                    if (prev.isNotEmpty()) {
                        collected.addAll(prev)
                        firstIdx = back
                        lastIdx = back
                    }
                    back--
                }
            } else if (lastIdx + 1 < content.chapters.size) {
                // Preload one chapter ahead so scrolling past the end of the opening chapter is smooth.
                collected.addAll(entriesForChapter(content, lastIdx + 1))
                lastIdx += 1
            }
            Triple(collected.toList(), firstIdx, lastIdx)
        }

        entries = initialEntries
        loadedStartChapter = rangeStart
        loadedEndChapter = rangeEnd
        if (initialEntries.isNotEmpty()) {
            listState.scrollToItem(scrollIndexFor(initialEntries, target))
        }
        currentLocator = target
        readyForReporting = true
        if (jump != null) {
            pendingJump = null
            currentOnJumpConsumed()
        }
    }

    // Stream subsequent chapters smoothly as the reader approaches the bottom of loaded content.
    LaunchedEffect(content, readyForReporting) {
        if (!readyForReporting) return@LaunchedEffect
        snapshotFlow {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible
        }.distinctUntilChanged().collect { lastVisible ->
            val currentList = entries ?: return@collect
            if (isExtending || loadedEndChapter >= content.chapters.lastIndex) return@collect
            if (lastVisible < currentList.lastIndex - SCROLL_LOAD_AHEAD_THRESHOLD) return@collect
            isExtending = true
            try {
                val (appended, newEnd) = withContext(Dispatchers.IO) {
                    val out = ArrayList<ScrollEntry>()
                    var next = loadedEndChapter + 1
                    while (next < content.chapters.size && out.isEmpty()) {
                        out.addAll(entriesForChapter(content, next))
                        if (out.isEmpty()) next++
                    }
                    out to next.coerceAtMost(content.chapters.lastIndex)
                }
                loadedEndChapter = newEnd
                if (appended.isNotEmpty()) {
                    entries = currentList + appended
                }
            } catch (err: CancellationException) {
                throw err
            } catch (err: Throwable) {
                currentOnLog(LogLevel.WARN, "Failed to load next chapter in scroll mode", err)
            } finally {
                isExtending = false
            }
        }
    }

    // Load preceding chapters when scrolling back to the top once idle, preserving scroll offset.
    LaunchedEffect(content, readyForReporting) {
        if (!readyForReporting) return@LaunchedEffect
        snapshotFlow {
            listState.firstVisibleItemIndex to listState.isScrollInProgress
        }.distinctUntilChanged().collect { (firstVisible, scrolling) ->
            val currentList = entries ?: return@collect
            if (scrolling || isExtending || loadedStartChapter <= 0) return@collect
            if (firstVisible > SCROLL_LOAD_BEHIND_THRESHOLD) return@collect
            isExtending = true
            try {
                val (prepended, newStart) = withContext(Dispatchers.IO) {
                    val out = ArrayList<ScrollEntry>()
                    var prev = loadedStartChapter - 1
                    while (prev >= 0 && out.isEmpty()) {
                        out.addAll(entriesForChapter(content, prev))
                        if (out.isEmpty()) prev--
                    }
                    out to prev.coerceAtLeast(0)
                }
                loadedStartChapter = newStart
                if (prepended.isNotEmpty()) {
                    val anchorIndex = listState.firstVisibleItemIndex
                    val anchorOffset = listState.firstVisibleItemScrollOffset
                    entries = prepended + currentList
                    listState.scrollToItem(anchorIndex + prepended.size, anchorOffset)
                }
            } catch (err: CancellationException) {
                throw err
            } catch (err: Throwable) {
                currentOnLog(LogLevel.WARN, "Failed to load previous chapter in scroll mode", err)
            } finally {
                isExtending = false
            }
        }
    }

    LaunchedEffect(content, readyForReporting) {
        if (!readyForReporting) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex }.distinctUntilChanged().collect { index ->
            if (isExtending) return@collect
            val entry = entries?.getOrNull(index) ?: return@collect
            val locator = Locator(entry.chapter, entry.block, 0)
            currentLocator = locator
            emitPosition(content, locator, currentOnPosition)
        }
    }

    val loadedEntries = entries
    when {
        loadedEntries == null -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color(theme.fgArgb))
            }
        }
        loadedEntries.isEmpty() -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "This book has no readable content.",
                    color = Color(theme.fgArgb),
                    modifier = Modifier.padding(24.dp),
                )
            }
        }
        else -> {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(theme.bgArgb))
                    .readerTapGesture(key = content, textToolbar = selectionHost.toolbar) {
                        currentOnCenterTap()
                    },
            ) {
                val viewportHeightPx = with(LocalDensity.current) { maxHeight.toPx() }
                CompositionLocalProvider(
                    LocalTextSelectionColors provides selectionColors,
                    LocalTextToolbar provides selectionHost.toolbar,
                    LocalClipboardManager provides selectionHost.clipboard,
                ) {
                    SelectionContainer(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = PAGE_HORIZONTAL_PADDING_DP.dp,
                                end = PAGE_HORIZONTAL_PADDING_DP.dp,
                                top = PAGE_TOP_PADDING_DP.dp,
                                bottom = PAGE_BOTTOM_PADDING_DP.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(PARAGRAPH_SPACING_DP.dp),
                        ) {
                            itemsIndexed(
                                items = loadedEntries,
                                key = { _, entry -> "${entry.chapter}:${entry.block}" },
                            ) { _, entry ->
                                when (val block = entry.blockData) {
                                    is Block.Text -> {
                                        val annotated = remember(block.text) { block.text.toAnnotatedString() }
                                        val chapterSpans = chapterHighlightCache.getOrPut(entry.chapter) {
                                            HighlightAnchorEngine.resolveChapterHighlights(
                                                content = content,
                                                chapterIndex = entry.chapter,
                                                highlights = highlights,
                                            )
                                        }
                                        val blockSpans = chapterSpans[entry.block].orEmpty()
                                        val spokenRange = activeSpokenSpan?.takeIf {
                                            it.chapterIndex == entry.chapter &&
                                                it.blockIndex == entry.block &&
                                                it.charEnd > it.charStart
                                        }?.let { it.charStart until it.charEnd }
                                        val displayText = remember(annotated, blockSpans, spokenRange, theme) {
                                            applyHighlightsToAnnotatedString(
                                                source = annotated,
                                                sliceCharStart = 0,
                                                spans = blockSpans,
                                                theme = theme,
                                                onHighlightClick = { currentOnHighlightClick(it) },
                                                spokenRange = spokenRange,
                                            )
                                        }
                                        val style = remember(block, fontSizeSp, theme.fgArgb) {
                                            blockTextStyle(block, fontSizeSp).copy(color = Color(theme.fgArgb))
                                        }
                                        BasicText(
                                            text = displayText,
                                            style = style,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = (block.indent * INDENT_STEP_DP).dp),
                                        )
                                    }
                                    is Block.Image -> {
                                        DisableSelection {
                                            BookImage(
                                                content = content,
                                                key = block.key,
                                                alt = block.alt,
                                                theme = theme,
                                                bitmapCache = bitmapCache,
                                                modifier = Modifier.fillMaxWidth(),
                                                fitPage = false,
                                            )
                                        }
                                    }
                                    is Block.Rule -> {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp)
                                                .height(1.dp)
                                                .background(Color(theme.fgArgb).copy(alpha = 0.3f)),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                SelectionHighlightBar(
                    host = selectionHost,
                    viewportHeightPx = viewportHeightPx,
                    chromeVisible = chromeVisible,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Images
// ---------------------------------------------------------------------------------------------

@Composable
private fun BookImage(
    content: BookContent,
    key: String,
    alt: String?,
    theme: ReaderTheme,
    bitmapCache: LruCache<String, Bitmap>,
    modifier: Modifier = Modifier,
    fitPage: Boolean,
) {
    var bitmap by remember(content, key) { mutableStateOf(bitmapCache.get(key)) }
    LaunchedEffect(content, key) {
        if (bitmap == null) {
            bitmap = loadBookBitmap(content, key, bitmapCache)
        }
    }
    val loaded = bitmap
    if (loaded != null) {
        if (fitPage) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = alt ?: "Illustration",
                contentScale = ContentScale.Fit,
                modifier = modifier,
            )
        } else {
            val ratio = if (loaded.height > 0) {
                (loaded.width.toFloat() / loaded.height.toFloat()).coerceIn(0.1f, 10f)
            } else {
                1f
            }
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = alt ?: "Illustration",
                contentScale = ContentScale.FillWidth,
                modifier = modifier.aspectRatio(ratio),
            )
        }
    } else {
        if (fitPage) {
            Box(modifier = modifier, contentAlignment = Alignment.Center) {
                Text(
                    text = alt?.takeIf { it.isNotBlank() } ?: "Image",
                    color = Color(theme.fgArgb).copy(alpha = 0.6f),
                )
            }
        } else {
            Box(
                modifier = modifier.height(120.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = alt?.takeIf { it.isNotBlank() } ?: "Image",
                    color = Color(theme.fgArgb).copy(alpha = 0.6f),
                )
            }
        }
    }
}

private suspend fun loadBookBitmap(
    content: BookContent,
    key: String,
    cache: LruCache<String, Bitmap>,
): Bitmap? = withContext(Dispatchers.IO) {
    cache.get(key)?.let { return@withContext it }
    val bytes = content.loadResource(key) ?: return@withContext null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
    var sample = 1
    val maxDimension = maxOf(bounds.outWidth, bounds.outHeight)
    if (maxDimension > 0) {
        while (maxDimension / sample > MAX_IMAGE_DIMENSION_PX && sample < 16) {
            sample *= 2
        }
    }
    val bitmap = runCatching {
        BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
    }.getOrNull()
    if (bitmap != null) cache.put(key, bitmap)
    bitmap
}
