package com.mythos.library.feature.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.logging.LogLevel
import com.mythos.library.feature.reader.engine.HighlightAnchorEngine
import com.mythos.library.feature.reader.tts.SpokenTextSpan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.util.zip.ZipFile

object ReaderHelpers {
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif")
    private val NUMBER_TOKEN_REGEX = Regex("(\\d+|\\D+)")

    fun isComicImageEntry(name: String): Boolean {
        if (name.endsWith("/") || name.startsWith("__MACOSX/") || name.contains("/._")) return false
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in IMAGE_EXTENSIONS
    }

    /**
     * Natural numeric comparator so comic pages sort as 1, 2, 10 rather than 1, 10, 2.
     */
    val naturalOrderComparator: Comparator<String> = Comparator { a, b ->
        val aParts = NUMBER_TOKEN_REGEX.findAll(a.lowercase()).map { it.value }.toList()
        val bParts = NUMBER_TOKEN_REGEX.findAll(b.lowercase()).map { it.value }.toList()
        val limit = minOf(aParts.size, bParts.size)
        for (i in 0 until limit) {
            val pa = aParts[i]
            val pb = bParts[i]
            val na = pa.toLongOrNull()
            val nb = pb.toLongOrNull()
            val cmp = if (na != null && nb != null) na.compareTo(nb) else pa.compareTo(pb)
            if (cmp != 0) return@Comparator cmp
        }
        aParts.size.compareTo(bParts.size)
    }

    fun parsePdfStartPage(posJson: String?): Int {
        if (posJson.isNullOrBlank()) return 1
        val obj = runCatching { Json.decodeFromString<JsonObject>(posJson) }.getOrNull() ?: return 1
        return ((obj["page"] as? JsonPrimitive)?.intOrNull ?: 1).coerceAtLeast(1)
    }

    fun parseCbzStartIndex(posJson: String?): Int {
        if (posJson.isNullOrBlank()) return 0
        val obj = runCatching { Json.decodeFromString<JsonObject>(posJson) }.getOrNull() ?: return 0
        return ((obj["index"] as? JsonPrimitive)?.intOrNull
            ?: (obj["sectionIndex"] as? JsonPrimitive)?.intOrNull
            ?: 0).coerceAtLeast(0)
    }

    fun parseTxtStartParagraph(posJson: String?, totalParagraphs: Int): Int {
        if (posJson.isNullOrBlank() || totalParagraphs <= 0) return 0
        val obj = runCatching { Json.decodeFromString<JsonObject>(posJson) }.getOrNull() ?: return 0
        val direct = (obj["paraIndex"] as? JsonPrimitive)?.intOrNull
        if (direct != null) return direct.coerceIn(0, totalParagraphs - 1)
        val fraction = (obj["fraction"] as? JsonPrimitive)?.doubleOrNull
        if (fraction != null) return (fraction * (totalParagraphs - 1)).toInt().coerceIn(0, totalParagraphs - 1)
        return 0
    }
}

@Composable
fun PdfBookReaderView(
    localFile: File,
    initialPositionJson: String?,
    jumpPositionJson: String?,
    theme: ReaderTheme,
    onPageMeta: (totalPages: Int, currentIndex: Int) -> Unit = { _, _ -> },
    onRelocate: (positionJson: String, percent: Double, label: String) -> Unit,
    onCenterTap: () -> Unit,
    onJumpConsumed: () -> Unit,
    onLog: (LogLevel, String, Throwable?) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier,
) {
    val renderMutex = remember { Mutex() }
    val bitmapCache = remember(localFile.absolutePath) { LruCache<Int, Bitmap>(5) }
    var renderer by remember(localFile.absolutePath) { mutableStateOf<PdfRenderer?>(null) }
    var descriptor by remember(localFile.absolutePath) { mutableStateOf<ParcelFileDescriptor?>(null) }
    var pageCount by remember(localFile.absolutePath) { mutableIntStateOf(0) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    DisposableEffect(localFile.absolutePath) {
        runCatching {
            val pfd = ParcelFileDescriptor.open(localFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val pdf = PdfRenderer(pfd)
            descriptor = pfd
            renderer = pdf
            pageCount = pdf.pageCount
            onLog(LogLevel.INFO, "Opened PDF (${pdf.pageCount} pages)", null)
        }.onFailure { err ->
            onLog(LogLevel.ERROR, "Could not open PDF (${localFile.name}): ${err.localizedMessage ?: err.javaClass.simpleName}", err)
            errorMsg = "Could not open PDF: ${err.localizedMessage}"
        }
        onDispose {
            bitmapCache.evictAll()
            runCatching { renderer?.close() }
            runCatching { descriptor?.close() }
        }
    }

    if (errorMsg != null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(text = errorMsg!!, color = Color(theme.fgArgb), modifier = Modifier.padding(24.dp))
        }
        return
    }

    if (pageCount <= 0) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val initialPageIndex = (ReaderHelpers.parsePdfStartPage(initialPositionJson) - 1).coerceIn(0, pageCount - 1)
    val pagerState = rememberPagerState(initialPage = initialPageIndex, pageCount = { pageCount })

    LaunchedEffect(jumpPositionJson) {
        if (!jumpPositionJson.isNullOrBlank()) {
            val targetIdx = (ReaderHelpers.parsePdfStartPage(jumpPositionJson) - 1).coerceIn(0, pageCount - 1)
            pagerState.scrollToPage(targetIdx)
            onJumpConsumed()
        }
    }

    LaunchedEffect(pagerState, pageCount) {
        snapshotFlow { pagerState.currentPage }.distinctUntilChanged().collect { idx ->
            val pageNum = idx + 1
            val pct = if (pageCount > 1) (idx.toDouble() / (pageCount - 1)) * 100.0 else 100.0
            onPageMeta(pageCount, idx)
            onRelocate("""{"page":$pageNum,"zoom":1.0}""", pct, "Page $pageNum / $pageCount")
        }
    }

    val colorFilter = remember(theme) {
        when (theme) {
            ReaderTheme.DARK, ReaderTheme.AMOLED -> ColorFilter.colorMatrix(
                ColorMatrix(
                    floatArrayOf(
                        -1f, 0f, 0f, 0f, 235f,
                        0f, -1f, 0f, 0f, 230f,
                        0f, 0f, -1f, 0f, 220f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
            ReaderTheme.SEPIA -> ColorFilter.colorMatrix(
                ColorMatrix(
                    floatArrayOf(
                        0.96f, 0f, 0f, 0f, 0f,
                        0f, 0.92f, 0f, 0f, 0f,
                        0f, 0f, 0.82f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
            ReaderTheme.LIGHT -> null
        }
    }

    HorizontalPager(
        state = pagerState,
        modifier = modifier
            .fillMaxSize()
            .background(Color(theme.bgArgb)),
    ) { pageIndex ->
        var bitmap by remember(pageIndex) { mutableStateOf(bitmapCache.get(pageIndex)) }
        var scale by remember(pageIndex) { mutableFloatStateOf(1f) }
        var offset by remember(pageIndex) { mutableStateOf(Offset.Zero) }

        LaunchedEffect(pageIndex, renderer) {
            if (bitmap == null && renderer != null) {
                bitmap = withContext(Dispatchers.IO) {
                    renderMutex.withLock {
                        bitmapCache.get(pageIndex) ?: runCatching {
                            renderer!!.openPage(pageIndex).use { page ->
                                val targetWidth = (page.width * 2).coerceIn(720, 2048)
                                val targetHeight = ((page.height.toFloat() / page.width.toFloat()) * targetWidth).toInt().coerceAtLeast(1)
                                val bmp = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                                Canvas(bmp).drawColor(AndroidColor.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                bitmapCache.put(pageIndex, bmp)
                                bmp
                            }
                        }.onFailure { err ->
                            onLog(LogLevel.WARN, "PDF page render failed (page=${pageIndex + 1}): ${err.localizedMessage ?: err.javaClass.simpleName}", err)
                        }.getOrNull()
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { onCenterTap() },
                        onDoubleTap = {
                            scale = if (scale > 1.2f) 1f else 2.2f
                            if (scale == 1f) offset = Offset.Zero
                        },
                    )
                }
                .pointerInput(scale) {
                    if (scale > 1f) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 4f)
                            offset = if (scale == 1f) Offset.Zero else offset + pan
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val rendered = bitmap
            if (rendered != null) {
                Image(
                    bitmap = rendered.asImageBitmap(),
                    contentDescription = "Page ${pageIndex + 1}",
                    contentScale = ContentScale.Fit,
                    colorFilter = colorFilter,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                )
            } else {
                CircularProgressIndicator()
            }
        }
    }
}

@Composable
fun CbzBookReaderView(
    localFile: File,
    initialPositionJson: String?,
    jumpPositionJson: String?,
    rtl: Boolean,
    theme: ReaderTheme,
    onPageMeta: (totalPages: Int, currentIndex: Int) -> Unit = { _, _ -> },
    onRelocate: (positionJson: String, percent: Double, label: String) -> Unit,
    onCenterTap: () -> Unit,
    onJumpConsumed: () -> Unit,
    onLog: (LogLevel, String, Throwable?) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier,
) {
    var zipFile by remember(localFile.absolutePath) { mutableStateOf<ZipFile?>(null) }
    var entryNames by remember(localFile.absolutePath) { mutableStateOf<List<String>>(emptyList()) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    DisposableEffect(localFile.absolutePath) {
        runCatching {
            val zf = ZipFile(localFile)
            val entries = zf.entries().asSequence()
                .map { it.name }
                .filter(ReaderHelpers::isComicImageEntry)
                .sortedWith(ReaderHelpers.naturalOrderComparator)
                .toList()
            zipFile = zf
            entryNames = entries
            if (entries.isEmpty()) {
                onLog(LogLevel.WARN, "CBZ archive '${localFile.name}' contained no readable images", null)
                errorMsg = "No readable image pages found in CBZ archive."
            } else {
                onLog(LogLevel.INFO, "Opened CBZ archive (${entries.size} pages)", null)
            }
        }.onFailure { err ->
            onLog(LogLevel.ERROR, "Could not open CBZ archive (${localFile.name}): ${err.localizedMessage ?: err.javaClass.simpleName}", err)
            errorMsg = "Could not open CBZ archive: ${err.localizedMessage}"
        }
        onDispose {
            runCatching { zipFile?.close() }
        }
    }

    if (errorMsg != null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(text = errorMsg!!, color = Color(theme.fgArgb), modifier = Modifier.padding(24.dp))
        }
        return
    }
    if (entryNames.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val initialIdx = ReaderHelpers.parseCbzStartIndex(initialPositionJson).coerceIn(0, entryNames.lastIndex)
    val pagerState = rememberPagerState(initialPage = initialIdx, pageCount = { entryNames.size })

    LaunchedEffect(jumpPositionJson) {
        if (!jumpPositionJson.isNullOrBlank()) {
            val idx = ReaderHelpers.parseCbzStartIndex(jumpPositionJson).coerceIn(0, entryNames.lastIndex)
            pagerState.scrollToPage(idx)
            onJumpConsumed()
        }
    }

    LaunchedEffect(pagerState, entryNames.size) {
        snapshotFlow { pagerState.currentPage }.distinctUntilChanged().collect { idx ->
            val fraction = if (entryNames.size > 1) idx.toDouble() / (entryNames.size - 1) else 1.0
            onPageMeta(entryNames.size, idx)
            onRelocate(
                """{"index":$idx,"fraction":$fraction}""",
                fraction * 100.0,
                "Page ${idx + 1} / ${entryNames.size}",
            )
        }
    }

    HorizontalPager(
        state = pagerState,
        reverseLayout = rtl,
        modifier = modifier
            .fillMaxSize()
            .background(Color(theme.bgArgb)),
    ) { pageIndex ->
        var pageBitmap by remember(pageIndex, entryNames[pageIndex]) { mutableStateOf<Bitmap?>(null) }

        LaunchedEffect(pageIndex, zipFile) {
            val zf = zipFile ?: return@LaunchedEffect
            pageBitmap = withContext(Dispatchers.IO) {
                runCatching {
                    val entry = zf.getEntry(entryNames[pageIndex]) ?: return@runCatching null
                    val bytes = zf.getInputStream(entry).use { it.readBytes() }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 2048) {
                        sample *= 2
                    }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                }.onFailure { err ->
                    onLog(LogLevel.WARN, "CBZ page decode failed (page=${pageIndex + 1}): ${err.localizedMessage ?: err.javaClass.simpleName}", err)
                }.getOrNull()
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(onClick = onCenterTap),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = pageBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Page ${pageIndex + 1}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                CircularProgressIndicator()
            }
        }
    }
}

@Composable
fun TxtBookReaderView(
    localFile: File,
    initialPositionJson: String?,
    jumpPositionJson: String?,
    theme: ReaderTheme,
    fontSizeSp: Int,
    highlights: List<AnnotationEntity> = emptyList(),
    activeSpokenSpan: SpokenTextSpan? = null,
    chromeVisible: Boolean = true,
    onTxtLoaded: (List<String>) -> Unit = {},
    onPageMeta: (totalPages: Int, currentIndex: Int) -> Unit = { _, _ -> },
    onRelocate: (positionJson: String, percent: Double, label: String) -> Unit,
    onCenterTap: () -> Unit,
    onJumpConsumed: () -> Unit,
    onHighlightSelection: (ReaderHighlightSelection) -> Unit = {},
    onHighlightClick: (highlightId: Long) -> Unit = {},
    onSelectionCopied: () -> Unit = {},
    onLog: (LogLevel, String, Throwable?) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier,
) {
    var paragraphs by remember(localFile.absolutePath) { mutableStateOf<List<String>>(emptyList()) }
    var loaded by remember(localFile.absolutePath) { mutableStateOf(false) }
    val currentOnTxtLoaded by rememberUpdatedState(onTxtLoaded)

    LaunchedEffect(localFile.absolutePath) {
        paragraphs = withContext(Dispatchers.IO) {
            val raw = runCatching { localFile.readText(Charsets.UTF_8) }
                .onFailure { err ->
                    onLog(LogLevel.ERROR, "Failed to read TXT file (${localFile.name}): ${err.localizedMessage ?: err.javaClass.simpleName}", err)
                }
                .getOrDefault("")
            val parsed = raw.replace("\r\n", "\n")
                .split(Regex("\n{2,}"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { listOf(raw.ifBlank { "(Empty text file)" }) }
            onLog(LogLevel.DEBUG, "Loaded TXT book (${parsed.size} paragraphs)", null)
            parsed
        }
        currentOnTxtLoaded(paragraphs)
        loaded = true
    }

    if (!loaded) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val startIdx = ReaderHelpers.parseTxtStartParagraph(initialPositionJson, paragraphs.size)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startIdx)
    val currentOnHighlightSelection by rememberUpdatedState(onHighlightSelection)
    val currentOnHighlightClick by rememberUpdatedState(onHighlightClick)
    val currentOnSelectionCopied by rememberUpdatedState(onSelectionCopied)
    val currentOnCenterTap by rememberUpdatedState(onCenterTap)

    val highlightsByPara = remember(paragraphs, highlights) {
        HighlightAnchorEngine.resolveTxtHighlights(paragraphs, highlights)
    }

    val selectionHost = rememberReaderSelectionHost(
        onHighlightText = { selectedText, color, openNoteEditor ->
            val visibleParas = listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                val text = paragraphs.getOrNull(info.index) ?: return@mapNotNull null
                info.index to text
            }
            val anchor = HighlightAnchorEngine.findTxtSelectionAnchor(selectedText, visibleParas)
            val paraIdx = anchor?.paraIndex ?: listState.firstVisibleItemIndex.coerceIn(0, (paragraphs.size - 1).coerceAtLeast(0))
            val posJson = if (anchor != null) {
                HighlightAnchorEngine.encodeTxtHighlightPosition(
                    paraIndex = anchor.paraIndex,
                    startOffset = anchor.startOffset,
                    endOffset = anchor.endOffset,
                    totalParagraphs = paragraphs.size,
                )
            } else {
                val frac = if (paragraphs.size > 1) paraIdx.toDouble() / (paragraphs.size - 1) else 1.0
                """{"paraIndex":$paraIdx,"fraction":$frac}"""
            }
            currentOnHighlightSelection(
                ReaderHighlightSelection(
                    selectedText = selectedText,
                    positionJson = posJson,
                    locationLabel = "Para ${paraIdx + 1} / ${paragraphs.size}",
                    color = color,
                    openNoteEditor = openNoteEditor,
                ),
            )
        },
        onCopiedText = { currentOnSelectionCopied() },
    )

    LaunchedEffect(jumpPositionJson) {
        if (!jumpPositionJson.isNullOrBlank()) {
            val target = ReaderHelpers.parseTxtStartParagraph(jumpPositionJson, paragraphs.size)
            listState.scrollToItem(target)
            onJumpConsumed()
        }
    }

    LaunchedEffect(listState, paragraphs.size) {
        snapshotFlow { listState.firstVisibleItemIndex }.distinctUntilChanged().collect { paraIdx ->
            val fraction = if (paragraphs.size > 1) paraIdx.toDouble() / (paragraphs.size - 1) else 1.0
            onPageMeta(paragraphs.size, paraIdx)
            onRelocate(
                """{"paraIndex":$paraIdx,"fraction":$fraction}""",
                fraction * 100.0,
                "Para ${paraIdx + 1} / ${paragraphs.size}",
            )
        }
    }

    val textStyle = remember(fontSizeSp, theme.fgArgb) {
        TextStyle(
            color = Color(theme.fgArgb),
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp * 1.65f).sp,
            fontFamily = FontFamily.Serif,
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color(theme.bgArgb))
            .readerTapGesture(key = localFile.absolutePath, textToolbar = selectionHost.toolbar) {
                currentOnCenterTap()
            },
    ) {
        val viewportHeightPx = with(LocalDensity.current) { maxHeight.toPx() }
        CompositionLocalProvider(
            LocalTextToolbar provides selectionHost.toolbar,
            LocalClipboardManager provides selectionHost.clipboard,
        ) {
            SelectionContainer(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 72.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(paragraphs) { idx, para ->
                        val paraSpans = highlightsByPara[idx].orEmpty()
                        val spokenRange = activeSpokenSpan?.takeIf {
                            it.blockIndex == idx && it.charEnd > it.charStart
                        }?.let { it.charStart until it.charEnd }
                        val displayText = remember(para, paraSpans, spokenRange, theme) {
                            applyHighlightsToAnnotatedString(
                                source = AnnotatedString(para),
                                sliceCharStart = 0,
                                spans = paraSpans,
                                theme = theme,
                                onHighlightClick = { currentOnHighlightClick(it) },
                                spokenRange = spokenRange,
                            )
                        }
                        BasicText(
                            text = displayText,
                            style = textStyle,
                            modifier = Modifier.fillMaxWidth(),
                        )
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
