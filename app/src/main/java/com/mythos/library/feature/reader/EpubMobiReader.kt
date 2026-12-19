package com.mythos.library.feature.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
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
import com.mythos.library.core.logging.LogLevel
import com.mythos.library.feature.reader.engine.Block
import com.mythos.library.feature.reader.engine.BookContent
import com.mythos.library.feature.reader.engine.BookLocations
import com.mythos.library.feature.reader.engine.InlineStyle
import com.mythos.library.feature.reader.engine.Locator
import com.mythos.library.feature.reader.engine.NativeBook
import com.mythos.library.feature.reader.engine.NativeBookLoader
import com.mythos.library.feature.reader.engine.RichText
import com.mythos.library.feature.reader.engine.TextRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
 * Replaces the previous foliate-js WebView: books are parsed by the pure-JVM engine
 * ([NativeBookLoader]) and rendered with Compose text, a paginated [HorizontalPager] (tap zones +
 * swipe) or an optional continuous-scroll [LazyColumn]. Reading positions serialize to the same
 * `{ cfi, sectionIndex, fraction }` JSON used by the Mythos Library web reader.
 */

private data class ParsedPosition(
    val cfi: String?,
    val sectionIndex: Int?,
    val fraction: Double?,
)

private fun parsePositionJson(raw: String?): ParsedPosition? {
    if (raw.isNullOrBlank()) return null
    val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
    val cfi = (obj["cfi"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    val sectionIndex = (obj["sectionIndex"] as? JsonPrimitive)?.intOrNull
    val fraction = (obj["fraction"] as? JsonPrimitive)?.doubleOrNull
    return ParsedPosition(cfi, sectionIndex, fraction)
}

private fun resolveLocator(content: BookContent, rawJson: String?): Locator {
    val parsed = parsePositionJson(rawJson) ?: return Locator(0, 0, 0)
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

@Composable
fun EpubMobiReaderView(
    localFile: File,
    filename: String,
    initialPositionJson: String?,
    jumpPositionJson: String?,
    theme: ReaderTheme,
    fontSizeSp: Int,
    continuousScroll: Boolean = false,
    onRelocate: (positionJson: String, percent: Double, label: String) -> Unit,
    onCenterTap: () -> Unit,
    onJumpConsumed: () -> Unit,
    onLog: (LogLevel, String, Throwable?) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier,
) {
    var content by remember(localFile.absolutePath) { mutableStateOf<BookContent?>(null) }
    var loadError by remember(localFile.absolutePath) { mutableStateOf<String?>(null) }
    val bookRef = remember(localFile.absolutePath) { AtomicReference<NativeBook?>(null) }

    LaunchedEffect(localFile.absolutePath) {
        loadError = null
        content = null
        bookRef.getAndSet(null)?.let { old -> runCatching { old.close() } }
        var openedBook: NativeBook? = null
        try {
            withContext(Dispatchers.IO) {
                openedBook = NativeBookLoader.open(localFile)
            }
            val opened = openedBook ?: error("Book parser returned no handle")
            ensureActive()
            bookRef.set(opened)
            openedBook = null
            content = opened.content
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
        val loaded = content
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
                val startLocator = remember(loaded, initialPositionJson) {
                    resolveLocator(loaded, initialPositionJson)
                }
                var anchorLocator by remember(loaded) { mutableStateOf(startLocator) }
                val onModePosition: (Locator, String, Double, String) -> Unit = { locator, json, percent, label ->
                    anchorLocator = locator
                    currentOnRelocate(json, percent, label)
                }
                if (continuousScroll) {
                    ContinuousScrollBookReader(
                        content = loaded,
                        initialLocator = anchorLocator,
                        jumpPositionJson = jumpPositionJson,
                        theme = theme,
                        fontSizeSp = fontSizeSp,
                        onPosition = onModePosition,
                        onJumpConsumed = { currentOnJumpConsumed() },
                        onCenterTap = onCenterTap,
                        onLog = { level, msg, err -> currentOnLog(level, msg, err) },
                    )
                } else {
                    PaginatedBookReader(
                        content = loaded,
                        initialLocator = anchorLocator,
                        jumpPositionJson = jumpPositionJson,
                        theme = theme,
                        fontSizeSp = fontSizeSp,
                        onPosition = onModePosition,
                        onJumpConsumed = { currentOnJumpConsumed() },
                        onCenterTap = onCenterTap,
                        onLog = { level, msg, err -> currentOnLog(level, msg, err) },
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Paginated mode
// ---------------------------------------------------------------------------------------------

private data class PageTextSlice(
    val annotated: AnnotatedString,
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

private const val PAGE_HORIZONTAL_PADDING_DP = 22
private const val PAGE_TOP_PADDING_DP = 64
private const val PAGE_BOTTOM_PADDING_DP = 56
private const val PARAGRAPH_SPACING_DP = 10
private const val RULE_HEIGHT_DP = 24
private const val INDENT_STEP_DP = 14
private const val MAX_IMAGE_DIMENSION_PX = 1600

private fun RichText.toAnnotatedString(): AnnotatedString = buildAnnotatedString {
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

private fun sliceAnnotated(source: AnnotatedString, start: Int, end: Int): AnnotatedString {
    if (start <= 0 && end >= source.length) return source
    val safeStart = start.coerceIn(0, source.length)
    val safeEnd = end.coerceIn(safeStart, source.length)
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
    private val chapterIndex: Int,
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

private suspend fun paginateBook(
    content: BookContent,
    textMeasurer: androidx.compose.ui.text.TextMeasurer,
    widthPx: Int,
    heightPx: Int,
    fontSizeSp: Int,
    density: Density,
): List<ReaderPage> {
    if (widthPx <= 0 || heightPx <= 0) return emptyList()
    val paragraphSpacingPx = with(density) { PARAGRAPH_SPACING_DP.dp.toPx() }
    val ruleHeightPx = with(density) { RULE_HEIGHT_DP.dp.toPx() }
    val indentStepPx = with(density) { INDENT_STEP_DP.dp.toPx() }
    val pages = ArrayList<ReaderPage>()
    var chapterIndex = 0
    var current = PageAccumulator(chapterIndex, paragraphSpacingPx)

    fun flush() {
        current.build()?.let(pages::add)
        current = PageAccumulator(chapterIndex, paragraphSpacingPx)
    }

    for (chapter in content.chapters) {
        currentCoroutineContext().ensureActive()
        if (current.items.isNotEmpty()) flush()
        chapterIndex = chapter.index
        for ((blockIndex, block) in chapter.blocks.withIndex()) {
            currentCoroutineContext().ensureActive()
            when (block) {
                is Block.Text -> {
                    val annotated = block.text.toAnnotatedString()
                    if (annotated.isEmpty()) continue
                    val style = blockTextStyle(block, fontSizeSp)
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
                        if (available <= 0f) {
                            if (current.items.isNotEmpty()) {
                                flush()
                                continue
                            }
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
                                style = style,
                                role = block.role,
                                align = style.textAlign,
                                indent = block.indent,
                            ),
                            blockIndex = blockIndex,
                        )
                        current.add(item, sliceHeight, Locator(chapter.index, blockIndex, charStart))
                        line = endLine
                        if (line < lineCount) flush()
                    }
                }
                is Block.Image -> {
                    if (current.items.isNotEmpty()) flush()
                    current.add(
                        PageItem.Image(block.key, block.alt, blockIndex),
                        heightPx.toFloat(),
                        Locator(chapter.index, blockIndex, 0),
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
                        Locator(chapter.index, blockIndex, 0),
                    )
                }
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
    onPosition: (Locator, String, Double, String) -> Unit,
    onJumpConsumed: () -> Unit,
    onCenterTap: () -> Unit,
    onLog: (LogLevel, String, Throwable?) -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(theme.bgArgb)),
    ) {
        val density = LocalDensity.current
        val contentWidthPx = with(density) {
            (maxWidth - (PAGE_HORIZONTAL_PADDING_DP * 2).dp).coerceAtLeast(0.dp).roundToPx()
        }
        val contentHeightPx = with(density) {
            (maxHeight - (PAGE_TOP_PADDING_DP + PAGE_BOTTOM_PADDING_DP).dp).coerceAtLeast(0.dp).roundToPx()
        }
        val textMeasurer = rememberTextMeasurer()
        val paginationMutex = remember { Mutex() }
        val bitmapCache = remember(content) { newBitmapCache() }
        val coroutineScope = rememberCoroutineScope()
        val currentOnLog by rememberUpdatedState(onLog)
        val currentOnJumpConsumed by rememberUpdatedState(onJumpConsumed)

        var pages by remember(content) { mutableStateOf<List<ReaderPage>?>(null) }
        var paginationError by remember(content) { mutableStateOf<String?>(null) }
        var pageGeneration by remember(content) { mutableIntStateOf(0) }

        LaunchedEffect(content, contentWidthPx, contentHeightPx, fontSizeSp, density.density) {
            if (contentWidthPx <= 0 || contentHeightPx <= 0) {
                pages = emptyList()
                return@LaunchedEffect
            }
            pages = null
            paginationError = null
            val computed: List<ReaderPage>? = try {
                withContext(Dispatchers.Default) {
                    paginationMutex.withLock {
                        paginateBook(content, textMeasurer, contentWidthPx, contentHeightPx, fontSizeSp, density)
                    }
                }
            } catch (err: CancellationException) {
                throw err
            } catch (err: Throwable) {
                currentOnLog(
                    LogLevel.WARN,
                    "Background pagination failed, retrying on main thread: ${err.localizedMessage ?: err.javaClass.simpleName}",
                    err,
                )
                try {
                    paginationMutex.withLock {
                        paginateBook(content, textMeasurer, contentWidthPx, contentHeightPx, fontSizeSp, density)
                    }
                } catch (err2: CancellationException) {
                    throw err2
                } catch (err2: Throwable) {
                    val message = err2.localizedMessage ?: err2.javaClass.simpleName
                    paginationError = "Could not lay out book: $message"
                    currentOnLog(LogLevel.ERROR, "Pagination failed: $message", err2)
                    null
                }
            }
            if (computed != null) {
                pages = computed
                pageGeneration += 1
            }
        }

        val pageCount = pages?.size ?: 0
        val pagerState = rememberPagerState(initialPage = 0) { pageCount }

        var currentLocator by remember(content) { mutableStateOf(initialLocator) }
        var pendingJump by remember(content) { mutableStateOf<Locator?>(null) }
        var jumpNonce by remember(content) { mutableIntStateOf(0) }
        var readyPages by remember(content) { mutableStateOf<List<ReaderPage>?>(null) }

        LaunchedEffect(content, jumpPositionJson) {
            if (!jumpPositionJson.isNullOrBlank()) {
                pendingJump = resolveLocator(content, jumpPositionJson)
                jumpNonce += 1
            }
        }

        LaunchedEffect(pages, pageGeneration, jumpNonce) {
            val pageList = pages ?: return@LaunchedEffect
            if (pageList.isEmpty()) {
                readyPages = pageList
                return@LaunchedEffect
            }
            readyPages = null
            val jump = pendingJump
            val target = jump ?: currentLocator
            pagerState.scrollToPage(pageForLocator(pageList, target))
            currentLocator = target
            readyPages = pageList
            if (jump != null) {
                pendingJump = null
                currentOnJumpConsumed()
            }
        }

        LaunchedEffect(pages, readyPages) {
            val pageList = pages ?: return@LaunchedEffect
            if (readyPages !== pageList || pageList.isEmpty()) return@LaunchedEffect
            snapshotFlow { pagerState.settledPage }.collect { pageIndex ->
                val page = pageList.getOrNull(pageIndex) ?: return@collect
                currentLocator = page.startLocator
                emitPosition(content, page.startLocator, onPosition)
            }
        }

        val pageList = pages
        when {
            paginationError != null -> {
                Text(
                    text = paginationError!!,
                    color = Color(theme.fgArgb),
                    modifier = Modifier.padding(24.dp),
                )
            }
            pageList == null -> {
                CircularProgressIndicator(color = Color(theme.fgArgb))
            }
            pageList.isEmpty() -> {
                Text(
                    text = "This book has no readable content.",
                    color = Color(theme.fgArgb),
                    modifier = Modifier.padding(24.dp),
                )
            }
            else -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(pageList.size) {
                            detectTapGestures { offset ->
                                val width = size.width.toFloat()
                                when {
                                    offset.x < width * 0.28f -> {
                                        val target = (pagerState.currentPage - 1).coerceAtLeast(0)
                                        if (target != pagerState.currentPage) {
                                            coroutineScope.launch { pagerState.animateScrollToPage(target) }
                                        }
                                    }
                                    offset.x > width * 0.72f -> {
                                        val target = (pagerState.currentPage + 1).coerceAtMost(pageList.lastIndex)
                                        if (target != pagerState.currentPage) {
                                            coroutineScope.launch { pagerState.animateScrollToPage(target) }
                                        }
                                    }
                                    else -> onCenterTap()
                                }
                            }
                        },
                ) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                    ) { pageIndex ->
                        val page = pageList.getOrNull(pageIndex) ?: return@HorizontalPager
                        PaginatedPageContent(
                            page = page,
                            content = content,
                            theme = theme,
                            bitmapCache = bitmapCache,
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
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(PARAGRAPH_SPACING_DP.dp),
            ) {
                for (item in page.items) {
                    PageItemView(
                        item = item,
                        content = content,
                        theme = theme,
                        bitmapCache = bitmapCache,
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
    modifier: Modifier = Modifier,
) {
    when (item) {
        is PageItem.Text -> {
            BasicText(
                text = item.slice.annotated,
                style = item.slice.style.copy(color = Color(theme.fgArgb)),
                modifier = modifier.padding(start = (item.slice.indent * INDENT_STEP_DP).dp),
            )
        }
        is PageItem.Image -> {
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
// Continuous scroll mode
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

@Composable
private fun ContinuousScrollBookReader(
    content: BookContent,
    initialLocator: Locator,
    jumpPositionJson: String?,
    theme: ReaderTheme,
    fontSizeSp: Int,
    onPosition: (Locator, String, Double, String) -> Unit,
    onJumpConsumed: () -> Unit,
    onCenterTap: () -> Unit,
    onLog: (LogLevel, String, Throwable?) -> Unit,
) {
    val entries = remember(content) {
        buildList {
            for (chapter in content.chapters) {
                for ((blockIndex, block) in chapter.blocks.withIndex()) {
                    add(ScrollEntry(chapter.index, blockIndex, block))
                }
            }
        }
    }
    val listState = rememberLazyListState()
    val bitmapCache = remember(content) { newBitmapCache() }
    val currentOnJumpConsumed by rememberUpdatedState(onJumpConsumed)

    var currentLocator by remember(content) { mutableStateOf(initialLocator) }
    var pendingJump by remember(content) { mutableStateOf<Locator?>(null) }
    var jumpNonce by remember(content) { mutableIntStateOf(0) }
    var readyEntries by remember(content) { mutableStateOf<List<ScrollEntry>?>(null) }

    LaunchedEffect(content, jumpPositionJson) {
        if (!jumpPositionJson.isNullOrBlank()) {
            pendingJump = resolveLocator(content, jumpPositionJson)
            jumpNonce += 1
        }
    }

    LaunchedEffect(entries, jumpNonce) {
        if (entries.isEmpty()) {
            readyEntries = entries
            return@LaunchedEffect
        }
        readyEntries = null
        val jump = pendingJump
        val target = jump ?: currentLocator
        listState.scrollToItem(scrollIndexFor(entries, target))
        currentLocator = target
        readyEntries = entries
        if (jump != null) {
            pendingJump = null
            currentOnJumpConsumed()
        }
    }

    LaunchedEffect(entries, readyEntries) {
        if (readyEntries !== entries || entries.isEmpty()) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex }.collect { index ->
            val entry = entries.getOrNull(index) ?: return@collect
            val locator = Locator(entry.chapter, entry.block, 0)
            currentLocator = locator
            emitPosition(content, locator, onPosition)
        }
    }

    if (entries.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "This book has no readable content.",
                color = Color(theme.fgArgb),
                modifier = Modifier.padding(24.dp),
            )
        }
        return
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(Color(theme.bgArgb))
            .clickable(onClick = onCenterTap),
        contentPadding = PaddingValues(
            start = PAGE_HORIZONTAL_PADDING_DP.dp,
            end = PAGE_HORIZONTAL_PADDING_DP.dp,
            top = PAGE_TOP_PADDING_DP.dp,
            bottom = PAGE_BOTTOM_PADDING_DP.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(PARAGRAPH_SPACING_DP.dp),
    ) {
        itemsIndexed(
            items = entries,
            key = { _, entry -> "${entry.chapter}:${entry.block}" },
        ) { _, entry ->
            when (val block = entry.blockData) {
                is Block.Text -> {
                    val annotated = remember(block.text) { block.text.toAnnotatedString() }
                    val style = remember(block, fontSizeSp) {
                        blockTextStyle(block, fontSizeSp).copy(color = Color(theme.fgArgb))
                    }
                    BasicText(
                        text = annotated,
                        style = style,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (block.indent * INDENT_STEP_DP).dp),
                    )
                }
                is Block.Image -> {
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
    val bitmap by produceState<Bitmap?>(
        initialValue = bitmapCache.get(key),
        key1 = key,
        key2 = content,
    ) {
        if (value == null) {
            value = loadBookBitmap(content, key, bitmapCache)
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
