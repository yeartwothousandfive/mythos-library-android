package com.mythos.library.feature.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mythos.library.core.annotations.HighlightColor
import com.mythos.library.core.ui.theme.MythosPalette
import com.mythos.library.feature.reader.engine.HighlightSpan

/**
 * Payload emitted by a reader engine when the user triggers a highlight action from selected text.
 */
data class ReaderHighlightSelection(
    val selectedText: String,
    val positionJson: String,
    val locationLabel: String,
    val color: HighlightColor,
    val openNoteEditor: Boolean,
)

fun HighlightColor.toComposeColor(): Color = Color(swatchArgb)

fun HighlightColor.inlineHighlightBackground(theme: ReaderTheme): Color {
    val alpha = when (theme) {
        ReaderTheme.DARK, ReaderTheme.AMOLED -> 0.34f
        ReaderTheme.LIGHT, ReaderTheme.SEPIA -> 0.36f
    }
    return Color(swatchArgb).copy(alpha = alpha)
}

/**
 * Overlays saved inline highlight spans onto [source] without affecting text layout metrics.
 * Tapping a highlighted span invokes [onHighlightClick] via [LinkAnnotation.Clickable] and
 * consumes the tap so page-turn / chrome-toggle gestures do not fire underneath.
 */
fun applyHighlightsToAnnotatedString(
    source: AnnotatedString,
    sliceCharStart: Int,
    spans: List<HighlightSpan>,
    theme: ReaderTheme,
    onHighlightClick: (Long) -> Unit,
    spokenRange: IntRange? = null,
): AnnotatedString {
    if (source.isEmpty()) return source
    val sliceCharEnd = sliceCharStart + source.length
    val overlapping = spans.filter { it.end > sliceCharStart && it.start < sliceCharEnd }
    val hasSpokenOverlap = spokenRange != null &&
        spokenRange.first < sliceCharEnd &&
        spokenRange.last >= sliceCharStart
    if (overlapping.isEmpty() && !hasSpokenOverlap) return source

    val spokenBg = when (theme) {
        ReaderTheme.DARK, ReaderTheme.AMOLED -> MythosPalette.GoldenEmber.copy(alpha = 0.28f)
        ReaderTheme.LIGHT, ReaderTheme.SEPIA -> MythosPalette.AncientCopper.copy(alpha = 0.22f)
    }

    return buildAnnotatedString {
        append(source)
        if (hasSpokenOverlap && spokenRange != null) {
            val localStart = (spokenRange.first - sliceCharStart).coerceIn(0, source.length)
            val localEnd = ((spokenRange.last + 1) - sliceCharStart).coerceIn(localStart, source.length)
            if (localEnd > localStart) {
                addStyle(
                    style = SpanStyle(background = spokenBg),
                    start = localStart,
                    end = localEnd,
                )
            }
        }
        for (span in overlapping) {
            val localStart = (span.start - sliceCharStart).coerceIn(0, source.length)
            val localEnd = (span.end - sliceCharStart).coerceIn(localStart, source.length)
            if (localEnd <= localStart) continue
            addLink(
                clickable = LinkAnnotation.Clickable(
                    tag = "hl-${span.highlightId}",
                    styles = TextLinkStyles(
                        style = SpanStyle(
                            background = span.color.inlineHighlightBackground(theme),
                        ),
                    ),
                    linkInteractionListener = { onHighlightClick(span.highlightId) },
                ),
                start = localStart,
                end = localEnd,
            )
        }
    }
}

/**
 * Recognizes a quick, stationary tap without interfering with SelectionContainer long-press word
 * selection, selection handle dragging, inline highlight clicks, or dismissing an active selection.
 */
fun Modifier.readerTapGesture(
    key: Any?,
    textToolbar: TextToolbar,
    onTap: (xFraction: Float) -> Unit,
): Modifier = pointerInput(key, textToolbar) {
    awaitEachGesture {
        val down = awaitFirstDown(
            requireUnconsumed = false,
            pass = PointerEventPass.Initial,
        )
        val hadSelection = textToolbar.status == TextToolbarStatus.Shown
        val up = waitForUpOrCancellation(pass = PointerEventPass.Main)
        if (up != null && !up.isConsumed && !hadSelection && textToolbar.status != TextToolbarStatus.Shown) {
            val distance = (up.position - down.position).getDistance()
            val duration = up.uptimeMillis - down.uptimeMillis
            if (distance <= viewConfiguration.touchSlop && duration < viewConfiguration.longPressTimeoutMillis) {
                val width = size.width.toFloat().coerceAtLeast(1f)
                onTap(up.position.x / width)
            }
        }
    }
}

data class ActiveSelectionMenu(
    val rect: Rect,
    val onCopyRequested: (() -> Unit)?,
    val onSelectAllRequested: (() -> Unit)?,
)

class ReaderSelectionToolbar : TextToolbar {
    var activeMenu by mutableStateOf<ActiveSelectionMenu?>(null)
        private set

    override val status: TextToolbarStatus
        get() = if (activeMenu != null) TextToolbarStatus.Shown else TextToolbarStatus.Hidden

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        activeMenu = ActiveSelectionMenu(
            rect = rect,
            onCopyRequested = onCopyRequested,
            onSelectAllRequested = onSelectAllRequested,
        )
    }

    override fun hide() {
        activeMenu = null
    }
}

internal sealed interface PendingSelectionAction {
    data class Highlight(val color: HighlightColor, val openNoteEditor: Boolean) : PendingSelectionAction
    data object Copy : PendingSelectionAction
}

/**
 * Intercepts [SelectionContainer]'s copy callback so Highlight / Note actions can read the exact
 * selected text without clobbering the user's Android clipboard, while Copy forwards normally.
 */
class SelectionCaptureClipboard(
    private val delegate: ClipboardManager,
    private val onCaptured: (String) -> Unit,
) : ClipboardManager by delegate {

    @Volatile
    var forwardNextToSystem: Boolean = false

    override fun setText(annotatedString: AnnotatedString) {
        val text = annotatedString.text
        if (forwardNextToSystem) {
            forwardNextToSystem = false
            delegate.setText(annotatedString)
        }
        onCaptured(text)
    }

    override fun setClip(clipEntry: ClipEntry?) {
        val text = clipEntry?.clipData
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.text
            ?.toString()
        if (forwardNextToSystem) {
            forwardNextToSystem = false
            delegate.setClip(clipEntry)
        }
        if (!text.isNullOrEmpty()) {
            onCaptured(text)
        }
    }
}

class ReaderSelectionHost internal constructor(
    val toolbar: ReaderSelectionToolbar,
    val clipboard: SelectionCaptureClipboard,
    private val setPendingAction: (PendingSelectionAction?) -> Unit,
) {
    fun triggerHighlight(color: HighlightColor, openNoteEditor: Boolean) {
        val copyAction = toolbar.activeMenu?.onCopyRequested
        if (copyAction == null) {
            toolbar.hide()
            return
        }
        setPendingAction(PendingSelectionAction.Highlight(color, openNoteEditor))
        clipboard.forwardNextToSystem = false
        try {
            copyAction.invoke()
        } finally {
            setPendingAction(null)
            clipboard.forwardNextToSystem = false
        }
    }

    fun triggerCopy() {
        val copyAction = toolbar.activeMenu?.onCopyRequested
        if (copyAction == null) {
            toolbar.hide()
            return
        }
        setPendingAction(PendingSelectionAction.Copy)
        clipboard.forwardNextToSystem = true
        try {
            copyAction.invoke()
        } finally {
            setPendingAction(null)
            clipboard.forwardNextToSystem = false
        }
    }
}

@Composable
fun rememberReaderSelectionHost(
    onHighlightText: (selectedText: String, color: HighlightColor, openNoteEditor: Boolean) -> Unit,
    onCopiedText: (selectedText: String) -> Unit,
): ReaderSelectionHost {
    val systemClipboard = LocalClipboardManager.current
    val currentOnHighlight by rememberUpdatedState(onHighlightText)
    val currentOnCopied by rememberUpdatedState(onCopiedText)

    return remember(systemClipboard) {
        var pending: PendingSelectionAction? = null
        val toolbar = ReaderSelectionToolbar()
        val clipboard = SelectionCaptureClipboard(systemClipboard) { capturedText ->
            val trimmed = capturedText.trim()
            val action = pending
            pending = null
            if (trimmed.isEmpty()) return@SelectionCaptureClipboard
            when (action) {
                is PendingSelectionAction.Highlight -> {
                    currentOnHighlight(trimmed, action.color, action.openNoteEditor)
                }
                PendingSelectionAction.Copy -> {
                    currentOnCopied(trimmed)
                }
                null -> Unit
            }
        }
        ReaderSelectionHost(
            toolbar = toolbar,
            clipboard = clipboard,
            setPendingAction = { pending = it },
        )
    }
}

/**
 * Floating docked selection highlight toolbar matching Mythos Web's touch selection bar:
 * docks at the bottom by default, or flips to the top when the selection sits in the lower 35%
 * of the viewport so Android selection handles remain unobstructed.
 */
@Composable
fun BoxScope.SelectionHighlightBar(
    host: ReaderSelectionHost,
    viewportHeightPx: Float,
    chromeVisible: Boolean,
) {
    val menu = host.toolbar.activeMenu
    val dockTop = menu != null && viewportHeightPx > 0f && menu.rect.bottom > viewportHeightPx * 0.65f
    val alignment = if (dockTop) Alignment.TopCenter else Alignment.BottomCenter

    AnimatedVisibility(
        visible = menu != null,
        enter = fadeIn() + slideInVertically { if (dockTop) -it / 2 else it / 2 },
        exit = fadeOut() + slideOutVertically { if (dockTop) -it / 2 else it / 2 },
        modifier = Modifier
            .align(alignment)
            .then(
                if (dockTop) {
                    Modifier
                        .statusBarsPadding()
                        .padding(top = if (chromeVisible) 68.dp else 14.dp)
                } else {
                    Modifier
                        .navigationBarsPadding()
                        .padding(bottom = if (chromeVisible) 68.dp else 18.dp)
                },
            )
            .padding(horizontal = 12.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 8.dp,
            shadowElevation = 10.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HighlightColor.entries.forEach { hlColor ->
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(hlColor.toComposeColor())
                            .border(
                                width = 1.5.dp,
                                color = Color.White.copy(alpha = 0.35f),
                                shape = CircleShape,
                            )
                            .semantics { contentDescription = "Highlight ${hlColor.label}" }
                            .clickable(role = Role.Button) {
                                host.triggerHighlight(hlColor, openNoteEditor = false)
                            },
                    )
                }

                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(20.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(role = Role.Button) {
                            host.triggerHighlight(HighlightColor.AMBER, openNoteEditor = true)
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.EditNote,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Note",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(role = Role.Button) {
                            host.triggerCopy()
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Copy",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
