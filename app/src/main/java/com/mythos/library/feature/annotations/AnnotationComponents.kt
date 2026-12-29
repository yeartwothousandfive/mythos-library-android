package com.mythos.library.feature.annotations

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mythos.library.core.annotations.AnnotationHelpers
import com.mythos.library.core.annotations.AnnotationType
import com.mythos.library.core.annotations.HighlightColor
import com.mythos.library.core.annotations.NotebookTypeFilter
import com.mythos.library.core.database.AnnotationEntity
import com.mythos.library.core.database.BookEntity
import com.mythos.library.core.ui.components.ConfirmActionDialog
import com.mythos.library.core.ui.components.EmptyStateCard
import com.mythos.library.core.ui.components.MythosSearchField
import com.mythos.library.core.ui.components.MythosSectionHeader
import com.mythos.library.core.ui.components.toComposeColor
import com.mythos.library.core.ui.theme.tabularFigures

enum class ReaderNotebookTab(
    val label: String,
) {
    BOOKMARKS("Bookmarks"),
    HIGHLIGHTS("Highlights"),
    NOTES("Notes"),
}

sealed interface AnnotationEditorMode {
    data class CreateHighlight(
        val bookId: Long,
        val fileId: Long?,
        val format: String?,
        val quoteText: String?,
        val positionJson: String?,
        val locationLabel: String?,
        val initialColor: HighlightColor = HighlightColor.AMBER,
        val allowLocationEdit: Boolean = false,
    ) : AnnotationEditorMode

    data class EditHighlight(
        val item: AnnotationEntity,
    ) : AnnotationEditorMode

    data class CreateNote(
        val bookId: Long,
        val fileId: Long?,
        val format: String?,
        val positionJson: String?,
        val locationLabel: String?,
    ) : AnnotationEditorMode

    data class EditNote(
        val item: AnnotationEntity,
    ) : AnnotationEditorMode

    data class EditBookmark(
        val item: AnnotationEntity,
    ) : AnnotationEditorMode
}

fun AnnotationEntity.toEditMode(): AnnotationEditorMode =
    when (type) {
        AnnotationType.HIGHLIGHT -> AnnotationEditorMode.EditHighlight(this)
        AnnotationType.NOTE -> AnnotationEditorMode.EditNote(this)
        else -> AnnotationEditorMode.EditBookmark(this)
    }

/**
 * Shared host composable for [AnnotationEditorSheet] and [DeleteAnnotationConfirmDialog],
 * eliminating duplicated sheet/dialog wiring across MainShell and BookDetail screens.
 */
@Composable
fun AnnotationEditorHost(
    editorMode: AnnotationEditorMode?,
    pendingDelete: AnnotationEntity?,
    isSaving: Boolean,
    onDismissEditor: () -> Unit,
    onRequestDelete: (AnnotationEntity) -> Unit,
    onConfirmDelete: (AnnotationEntity) -> Unit,
    onDismissDelete: () -> Unit,
    onSaveNewHighlight: (
        AnnotationEditorMode.CreateHighlight,
        selectedText: String,
        color: HighlightColor,
        note: String?,
        locationLabel: String?,
    ) -> Unit = { _, _, _, _, _ -> },
    onUpdateHighlight: (AnnotationEntity, HighlightColor, String) -> Unit,
    onSaveNewNote: (AnnotationEditorMode.CreateNote, title: String?, body: String) -> Unit = { _, _, _ -> },
    onUpdateNote: (AnnotationEntity, String, String) -> Unit,
    onUpdateBookmark: (AnnotationEntity, String) -> Unit,
) {
    if (editorMode != null) {
        AnnotationEditorSheet(
            mode = editorMode,
            isSaving = isSaving,
            onDismiss = onDismissEditor,
            onSaveNewHighlight = { text, color, note, locLabel ->
                val mode = editorMode as? AnnotationEditorMode.CreateHighlight ?: return@AnnotationEditorSheet
                onSaveNewHighlight(mode, text, color, note, locLabel)
            },
            onUpdateHighlight = onUpdateHighlight,
            onSaveNewNote = { title, body ->
                val mode = editorMode as? AnnotationEditorMode.CreateNote ?: return@AnnotationEditorSheet
                onSaveNewNote(mode, title, body)
            },
            onUpdateNote = onUpdateNote,
            onUpdateBookmark = onUpdateBookmark,
            onRequestDelete = { item ->
                onDismissEditor()
                onRequestDelete(item)
            },
        )
    }

    if (pendingDelete != null) {
        DeleteAnnotationConfirmDialog(
            annotation = pendingDelete,
            onConfirm = {
                onConfirmDelete(pendingDelete)
                onDismissDelete()
            },
            onDismiss = onDismissDelete,
        )
    }
}

@Composable
fun DeleteAnnotationConfirmDialog(
    annotation: AnnotationEntity,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val (title, message, confirmLabel) =
        when (annotation.type) {
            AnnotationType.HIGHLIGHT ->
                Triple(
                    "Delete Highlight?",
                    "Remove this highlight and its commentary permanently?",
                    "Delete",
                )
            AnnotationType.NOTE ->
                Triple(
                    "Delete Note?",
                    "Permanently delete this reading note?",
                    "Delete",
                )
            else ->
                Triple(
                    "Remove Bookmark?",
                    "Remove this bookmark permanently?",
                    "Remove",
                )
        }
    ConfirmActionDialog(
        title = title,
        message = message,
        confirmLabel = confirmLabel,
        isDestructive = true,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HighlightColorPillRow(
    selectedColor: HighlightColor,
    onSelect: (HighlightColor) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HighlightColor.entries.forEach { color ->
            val isSelected = selectedColor == color
            val swatch = color.toComposeColor()
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (isSelected) swatch.copy(alpha = 0.24f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                border =
                    BorderStroke(
                        width = if (isSelected) 2.dp else 1.dp,
                        color = if (isSelected) swatch else MaterialTheme.colorScheme.outlineVariant,
                    ),
                modifier =
                    Modifier
                        .defaultMinSize(minHeight = 40.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(role = Role.RadioButton) { onSelect(color) }
                        .semantics { selected = isSelected },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(swatch),
                    )
                    Text(
                        text = color.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Shared Annotation Editor / Highlight Inspector sheet matching Mythos Web's `#annotation-editor-sheet`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnnotationEditorSheet(
    mode: AnnotationEditorMode,
    isSaving: Boolean = false,
    onDismiss: () -> Unit,
    onSaveNewHighlight: (
        selectedText: String,
        color: HighlightColor,
        note: String?,
        locationLabel: String?,
    ) -> Unit = { _, _, _, _ -> },
    onUpdateHighlight: (item: AnnotationEntity, color: HighlightColor, note: String) -> Unit = { _, _, _ -> },
    onSaveNewNote: (title: String?, body: String) -> Unit = { _, _ -> },
    onUpdateNote: (item: AnnotationEntity, title: String, body: String) -> Unit = { _, _, _ -> },
    onUpdateBookmark: (item: AnnotationEntity, label: String) -> Unit = { _, _ -> },
    onRequestDelete: (item: AnnotationEntity) -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedColor by remember(mode) {
        mutableStateOf(
            when (mode) {
                is AnnotationEditorMode.CreateHighlight -> mode.initialColor
                is AnnotationEditorMode.EditHighlight -> HighlightColor.fromKey(mode.item.color)
                else -> HighlightColor.AMBER
            },
        )
    }
    var quoteInput by remember(mode) {
        mutableStateOf(
            when (mode) {
                is AnnotationEditorMode.CreateHighlight -> mode.quoteText.orEmpty()
                is AnnotationEditorMode.EditHighlight -> mode.item.selectedText.orEmpty()
                else -> ""
            },
        )
    }
    var locationInput by remember(mode) {
        mutableStateOf(
            when (mode) {
                is AnnotationEditorMode.CreateHighlight -> mode.locationLabel.orEmpty()
                else -> ""
            },
        )
    }
    var titleInput by remember(mode) {
        mutableStateOf(
            when (mode) {
                is AnnotationEditorMode.EditNote -> mode.item.title.orEmpty()
                is AnnotationEditorMode.EditBookmark -> mode.item.label.orEmpty()
                else -> ""
            },
        )
    }
    var bodyInput by remember(mode) {
        mutableStateOf(
            when (mode) {
                is AnnotationEditorMode.EditHighlight -> mode.item.note.orEmpty()
                is AnnotationEditorMode.EditNote -> mode.item.body.orEmpty()
                else -> ""
            },
        )
    }

    val sheetTitle =
        when (mode) {
            is AnnotationEditorMode.CreateHighlight ->
                if (mode.quoteText.isNullOrBlank()) "Save Highlighted Quote" else "Highlight with Note"
            is AnnotationEditorMode.EditHighlight -> "Edit Highlight"
            is AnnotationEditorMode.CreateNote -> "Add Note"
            is AnnotationEditorMode.EditNote -> "Edit Note"
            is AnnotationEditorMode.EditBookmark -> "Rename Bookmark"
        }

    val existingItem: AnnotationEntity? =
        when (mode) {
            is AnnotationEditorMode.EditHighlight -> mode.item
            is AnnotationEditorMode.EditNote -> mode.item
            is AnnotationEditorMode.EditBookmark -> mode.item
            else -> null
        }

    val canSubmit =
        !isSaving &&
            when (mode) {
                is AnnotationEditorMode.CreateHighlight -> quoteInput.trim().isNotEmpty()
                is AnnotationEditorMode.EditHighlight -> true
                is AnnotationEditorMode.CreateNote,
                is AnnotationEditorMode.EditNote,
                -> bodyInput.trim().isNotEmpty()
                is AnnotationEditorMode.EditBookmark -> titleInput.trim().isNotEmpty()
            }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = sheetTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close")
                }
            }

            when (mode) {
                is AnnotationEditorMode.CreateHighlight -> {
                    if (!mode.quoteText.isNullOrBlank()) {
                        QuotePreviewBox(text = mode.quoteText, color = selectedColor)
                    } else {
                        OutlinedTextField(
                            value = quoteInput,
                            onValueChange = { quoteInput = it.take(AnnotationType.MAX_SELECTED_TEXT_CHARS) },
                            label = { Text("Passage") },
                            placeholder = { Text("Enter or paste the passage to highlight…") },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Text("Highlight color", style = MaterialTheme.typography.labelLarge)
                    HighlightColorPillRow(selectedColor = selectedColor, onSelect = { selectedColor = it })

                    if (mode.allowLocationEdit) {
                        OutlinedTextField(
                            value = locationInput,
                            onValueChange = { locationInput = it.take(AnnotationType.MAX_LABEL_CHARS) },
                            label = { Text("Chapter / Page (optional)") },
                            placeholder = { Text("e.g. Chapter 4, p. 82") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    OutlinedTextField(
                        value = bodyInput,
                        onValueChange = { bodyInput = it.take(AnnotationType.MAX_NOTE_CHARS) },
                        label = { Text("Note (optional)") },
                        placeholder = { Text("Add your thoughts or commentary…") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                is AnnotationEditorMode.EditHighlight -> {
                    QuotePreviewBox(text = mode.item.selectedText.orEmpty(), color = selectedColor)
                    Text("Highlight color", style = MaterialTheme.typography.labelLarge)
                    HighlightColorPillRow(selectedColor = selectedColor, onSelect = { selectedColor = it })
                    OutlinedTextField(
                        value = bodyInput,
                        onValueChange = { bodyInput = it.take(AnnotationType.MAX_NOTE_CHARS) },
                        label = { Text("Note (optional)") },
                        placeholder = { Text("Add your thoughts or commentary…") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                is AnnotationEditorMode.CreateNote,
                is AnnotationEditorMode.EditNote,
                -> {
                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it.take(AnnotationType.MAX_TITLE_CHARS) },
                        label = { Text("Title (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = bodyInput,
                        onValueChange = { bodyInput = it.take(AnnotationType.MAX_NOTE_CHARS) },
                        label = { Text("Note") },
                        placeholder = { Text("Write thoughts, themes, or reading notes…") },
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                is AnnotationEditorMode.EditBookmark -> {
                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it.take(AnnotationType.MAX_LABEL_CHARS) },
                        label = { Text("Bookmark label") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (existingItem != null) {
                    TextButton(
                        onClick = { onRequestDelete(existingItem) },
                        enabled = !isSaving,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (existingItem.type == AnnotationType.BOOKMARK) "Remove" else "Delete")
                    }
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismiss, enabled = !isSaving) {
                        Text("Cancel")
                    }
                    Button(
                        enabled = canSubmit,
                        onClick = {
                            when (mode) {
                                is AnnotationEditorMode.CreateHighlight -> {
                                    val loc =
                                        if (mode.allowLocationEdit) {
                                            locationInput.trim().ifEmpty { null }
                                        } else {
                                            mode.locationLabel
                                        }
                                    onSaveNewHighlight(
                                        quoteInput.trim(),
                                        selectedColor,
                                        bodyInput.trim().ifEmpty { null },
                                        loc,
                                    )
                                }
                                is AnnotationEditorMode.EditHighlight -> {
                                    onUpdateHighlight(mode.item, selectedColor, bodyInput.trim())
                                }
                                is AnnotationEditorMode.CreateNote -> {
                                    onSaveNewNote(titleInput.trim().ifEmpty { null }, bodyInput.trim())
                                }
                                is AnnotationEditorMode.EditNote -> {
                                    onUpdateNote(mode.item, titleInput.trim(), bodyInput.trim())
                                }
                                is AnnotationEditorMode.EditBookmark -> {
                                    onUpdateBookmark(mode.item, titleInput.trim())
                                }
                            }
                        },
                    ) {
                        Text(if (isSaving) "Saving…" else "Save")
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun QuotePreviewBox(
    text: String,
    color: HighlightColor,
) {
    val accent = color.toComposeColor()
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            Box(
                modifier =
                    Modifier
                        .width(4.dp)
                        .fillMaxHeight()
                        .background(accent),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Serif),
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
}

/**
 * Unified annotation card used in the Reader Notebook sheet, Book Detail Notebook,
 * and Cross-Library Personal Notebook.
 */
@Composable
fun AnnotationCard(
    annotation: AnnotationEntity,
    bookTitle: String? = null,
    onBookClick: (() -> Unit)? = null,
    onJump: (() -> Unit)? = null,
    jumpLabel: String = "Jump",
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isHighlight = annotation.type == AnnotationType.HIGHLIGHT
    val hlColor =
        remember(isHighlight, annotation.color) {
            if (isHighlight) HighlightColor.fromKey(annotation.color) else null
        }
    val hasJumpablePosition =
        remember(annotation.positionJson) {
            AnnotationHelpers.isJumpablePosition(annotation.positionJson)
        }
    val canJump = onJump != null && hasJumpablePosition
    val dateLabel =
        remember(annotation.updatedAt, annotation.createdAt) {
            AnnotationHelpers.formatShortDate(annotation.updatedAt ?: annotation.createdAt)
        }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f)),
    ) {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            if (hlColor != null) {
                Box(
                    modifier =
                        Modifier
                            .width(4.dp)
                            .fillMaxHeight()
                            .background(hlColor.toComposeColor()),
                )
            }
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .then(if (canJump && onJump != null) Modifier.clickable(onClick = onJump) else Modifier)
                        .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Optional book header for Cross-Library Notebook
                if (!bookTitle.isNullOrBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = bookTitle,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .then(
                                        if (onBookClick !=
                                            null
                                        ) {
                                            Modifier.clickable(onClick = onBookClick)
                                        } else {
                                            Modifier
                                        },
                                    ),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        KindBadge(annotation = annotation, hlColor = hlColor)
                    }
                }

                when (annotation.type) {
                    AnnotationType.HIGHLIGHT -> {
                        Text(
                            text = annotation.selectedText.orEmpty(),
                            style =
                                MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = FontFamily.Serif,
                                    fontStyle = FontStyle.Normal,
                                    lineHeight = 22.sp,
                                ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (!annotation.note.isNullOrBlank()) {
                            Text(
                                text = annotation.note,
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    AnnotationType.NOTE -> {
                        if (!annotation.title.isNullOrBlank()) {
                            Text(
                                text = annotation.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(
                            text = annotation.body.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    else -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bookmark,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text =
                                    annotation.label?.takeIf { it.isNotBlank() }
                                        ?: annotation.locationLabel
                                        ?: "Bookmark",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                // Metadata line
                val metaText =
                    remember(annotation, bookTitle, hlColor, dateLabel) {
                        buildList {
                            if (bookTitle.isNullOrBlank() && hlColor != null) add(hlColor.label)
                            val loc = annotation.locationLabel?.takeIf { it.isNotBlank() }
                            if (loc != null &&
                                !(annotation.type == AnnotationType.BOOKMARK && loc == annotation.label)
                            ) {
                                add(loc)
                            }
                            if (!annotation.format.isNullOrBlank()) add(annotation.format.uppercase())
                            if (dateLabel.isNotBlank()) add(dateLabel)
                        }.joinToString(" · ")
                    }
                if (metaText.isNotEmpty()) {
                    Text(
                        text = metaText,
                        style = MaterialTheme.typography.labelSmall.tabularFigures(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                // Action row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (canJump && onJump != null) {
                        TextButton(
                            onClick = onJump,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Rounded.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(jumpLabel, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    TextButton(
                        onClick = onEdit,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (annotation.type == AnnotationType.BOOKMARK) "Rename" else "Edit",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    TextButton(
                        onClick = onDelete,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (annotation.type == AnnotationType.BOOKMARK) "Remove" else "Delete",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun KindBadge(
    annotation: AnnotationEntity,
    hlColor: HighlightColor?,
) {
    val label =
        when (annotation.type) {
            AnnotationType.HIGHLIGHT -> "${hlColor?.label ?: "Amber"} Highlight"
            AnnotationType.NOTE -> "Note"
            else -> "Bookmark"
        }
    val container =
        hlColor?.toComposeColor()?.copy(alpha = 0.2f)
            ?: MaterialTheme.colorScheme.secondaryContainer
    val content =
        if (hlColor !=
            null
        ) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        }

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = container,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = content,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/**
 * In-Reader tabbed Notebook bottom sheet matching Mythos Web's `#annotations-sheet`:
 * Bookmarks, Highlights, and Notes with quick-add forms, jump-to-location, edit, and delete.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderNotebookSheet(
    initialTab: ReaderNotebookTab,
    bookmarks: List<AnnotationEntity>,
    highlights: List<AnnotationEntity>,
    notes: List<AnnotationEntity>,
    currentLocationLabel: String,
    hasCurrentPosition: Boolean,
    onDismiss: () -> Unit,
    onCreateBookmark: (customLabel: String) -> Unit,
    onOpenManualHighlight: () -> Unit,
    onCreateNote: (title: String?, body: String) -> Unit,
    onJumpToAnnotation: (AnnotationEntity) -> Unit,
    onEditAnnotation: (AnnotationEntity) -> Unit,
    onDeleteAnnotation: (AnnotationEntity) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTabIndex by remember(initialTab) { mutableIntStateOf(initialTab.ordinal) }
    var bookmarkLabelInput by remember { mutableStateOf("") }
    var noteTitleInput by remember { mutableStateOf("") }
    var noteBodyInput by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 360.dp, max = 640.dp)
                    .navigationBarsPadding(),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Notebook",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close notebook")
                }
            }

            PrimaryTabRow(selectedTabIndex = selectedTabIndex) {
                ReaderNotebookTab.entries.forEachIndexed { idx, tab ->
                    val count =
                        when (tab) {
                            ReaderNotebookTab.BOOKMARKS -> bookmarks.size
                            ReaderNotebookTab.HIGHLIGHTS -> highlights.size
                            ReaderNotebookTab.NOTES -> notes.size
                        }
                    Tab(
                        selected = selectedTabIndex == idx,
                        onClick = { selectedTabIndex = idx },
                        text = {
                            Text(
                                text = "${tab.label} ($count)",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }

            when (ReaderNotebookTab.entries[selectedTabIndex]) {
                ReaderNotebookTab.BOOKMARKS -> {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = bookmarkLabelInput,
                                    onValueChange = { bookmarkLabelInput = it.take(AnnotationType.MAX_LABEL_CHARS) },
                                    placeholder = { Text("Label for current place (optional)") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                Button(
                                    enabled = hasCurrentPosition,
                                    onClick = {
                                        onCreateBookmark(bookmarkLabelInput.trim())
                                        bookmarkLabelInput = ""
                                    },
                                ) {
                                    Text("Bookmark")
                                }
                            }
                        }

                        if (bookmarks.isEmpty()) {
                            item {
                                EmptyStateCard(
                                    "No bookmarks yet. Tap the bookmark icon in the top bar anytime to save your place.",
                                )
                            }
                        } else {
                            items(bookmarks, key = { "${it.type}_${it.id}" }) { bm ->
                                AnnotationCard(
                                    annotation = bm,
                                    onJump = { onJumpToAnnotation(bm) },
                                    onEdit = { onEditAnnotation(bm) },
                                    onDelete = { onDeleteAnnotation(bm) },
                                )
                            }
                        }
                    }
                }

                ReaderNotebookTab.HIGHLIGHTS -> {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Select text on the page to highlight, or save a passage manually.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                OutlinedButton(onClick = onOpenManualHighlight) {
                                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Quote")
                                }
                            }
                        }

                        if (highlights.isEmpty()) {
                            item {
                                EmptyStateCard(
                                    "No highlights yet. Select a passage on the page or tap \"+ Quote\" to save memorable lines.",
                                )
                            }
                        } else {
                            items(highlights, key = { "${it.type}_${it.id}" }) { hl ->
                                AnnotationCard(
                                    annotation = hl,
                                    onJump = { onJumpToAnnotation(hl) },
                                    onEdit = { onEditAnnotation(hl) },
                                    onDelete = { onDeleteAnnotation(hl) },
                                )
                            }
                        }
                    }
                }

                ReaderNotebookTab.NOTES -> {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = noteTitleInput,
                                    onValueChange = { noteTitleInput = it.take(AnnotationType.MAX_TITLE_CHARS) },
                                    placeholder = { Text("Title (optional)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = noteBodyInput,
                                    onValueChange = { noteBodyInput = it.take(AnnotationType.MAX_NOTE_CHARS) },
                                    placeholder = { Text("Write a note anchored to your current location…") },
                                    minLines = 3,
                                    maxLines = 6,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text =
                                            if (hasCurrentPosition && currentLocationLabel.isNotBlank()) {
                                                "Anchored to: $currentLocationLabel"
                                            } else {
                                                "Book-level note"
                                            },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Button(
                                        enabled = noteBodyInput.trim().isNotEmpty(),
                                        onClick = {
                                            onCreateNote(noteTitleInput.trim().ifEmpty { null }, noteBodyInput.trim())
                                            noteTitleInput = ""
                                            noteBodyInput = ""
                                        },
                                    ) {
                                        Text("Save Note")
                                    }
                                }
                                HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
                            }
                        }

                        if (notes.isEmpty()) {
                            item {
                                EmptyStateCard(
                                    "No notes yet. Capture chapter reflections or questions above.",
                                )
                            }
                        } else {
                            items(notes, key = { "${it.type}_${it.id}" }) { note ->
                                AnnotationCard(
                                    annotation = note,
                                    onJump = { onJumpToAnnotation(note) },
                                    onEdit = { onEditAnnotation(note) },
                                    onDelete = { onDeleteAnnotation(note) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Book Detail screen Notebook section matching Mythos Web `templates/books/show.php`:
 * Tabbed Highlights / Notes / Bookmarks + Markdown export + add manual highlight/note + edit/delete/jump.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailNotebookSection(
    annotations: List<AnnotationEntity>,
    onExportMarkdown: () -> Unit,
    onAddManualHighlight: () -> Unit,
    onAddNote: () -> Unit,
    onJumpToAnnotation: (AnnotationEntity) -> Unit,
    onEditAnnotation: (AnnotationEntity) -> Unit,
    onDeleteAnnotation: (AnnotationEntity) -> Unit,
) {
    val grouped = remember(annotations) { annotations.groupBy { it.type } }
    val highlights = grouped[AnnotationType.HIGHLIGHT].orEmpty()
    val notes = grouped[AnnotationType.NOTE].orEmpty()
    val bookmarks = grouped[AnnotationType.BOOKMARK].orEmpty()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0=Highlights, 1=Notes, 2=Bookmarks

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MythosSectionHeader(
            title = "Notebook",
            count = annotations.size,
            subtitle = "Highlights, personal notes, and saved bookmarks",
            trailing =
                if (annotations.isNotEmpty()) {
                    {
                        OutlinedButton(
                            onClick = onExportMarkdown,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Markdown", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                } else {
                    null
                },
        )

        PrimaryTabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text("Highlights (${highlights.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text("Notes (${notes.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
            Tab(
                selected = selectedTab == 2,
                onClick = { selectedTab = 2 },
                text = { Text("Bookmarks (${bookmarks.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }

        when (selectedTab) {
            0 -> {
                if (highlights.isEmpty()) {
                    EmptyStateCard(
                        title = "No Highlights Yet",
                        message = "Select text in the reader or save a memorable quote below.",
                        icon = Icons.Rounded.FormatQuote,
                    )
                } else {
                    highlights.forEach { hl ->
                        AnnotationCard(
                            annotation = hl,
                            onJump = { onJumpToAnnotation(hl) },
                            onEdit = { onEditAnnotation(hl) },
                            onDelete = { onDeleteAnnotation(hl) },
                        )
                    }
                }
                OutlinedButton(
                    onClick = onAddManualHighlight,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save Quote / Highlight")
                }
            }

            1 -> {
                if (notes.isEmpty()) {
                    EmptyStateCard(
                        title = "No Notes Yet",
                        message = "Write a quick thought, theme, or review for this book below.",
                        icon = Icons.Rounded.EditNote,
                    )
                } else {
                    notes.forEach { note ->
                        AnnotationCard(
                            annotation = note,
                            onJump = { onJumpToAnnotation(note) },
                            onEdit = { onEditAnnotation(note) },
                            onDelete = { onDeleteAnnotation(note) },
                        )
                    }
                }
                OutlinedButton(
                    onClick = onAddNote,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add a Note")
                }
            }

            2 -> {
                if (bookmarks.isEmpty()) {
                    EmptyStateCard(
                        title = "No Bookmarks Yet",
                        message = "Tap the bookmark icon while reading to mark your place.",
                        icon = Icons.Rounded.BookmarkBorder,
                    )
                } else {
                    bookmarks.forEach { bm ->
                        AnnotationCard(
                            annotation = bm,
                            onJump = { onJumpToAnnotation(bm) },
                            onEdit = { onEditAnnotation(bm) },
                            onDelete = { onDeleteAnnotation(bm) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Full Cross-Library Personal Notebook matching Mythos Web `templates/annotations/index.php`:
 * Type filter pills with counts, multi-word search, Book filter dropdown, Color filter chips,
 * and rich cards with Open in Reader, Edit, and Delete actions.
 */
@Composable
fun PersonalNotebookSection(
    annotations: List<AnnotationEntity>,
    booksById: Map<Long, BookEntity>,
    onOpenBook: (Long) -> Unit,
    onOpenInReader: (AnnotationEntity) -> Unit,
    onEditAnnotation: (AnnotationEntity) -> Unit,
    onDeleteAnnotation: (AnnotationEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    var typeFilter by rememberSaveable { mutableStateOf(NotebookTypeFilter.ALL) }
    var colorFilter by rememberSaveable { mutableStateOf<HighlightColor?>(null) }
    var bookIdFilter by rememberSaveable { mutableStateOf<Long?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var bookMenuExpanded by remember { mutableStateOf(false) }

    val countsByType = remember(annotations) { annotations.groupingBy { it.type }.eachCount() }
    val highlightCount = countsByType[AnnotationType.HIGHLIGHT] ?: 0
    val noteCount = countsByType[AnnotationType.NOTE] ?: 0
    val bookmarkCount = countsByType[AnnotationType.BOOKMARK] ?: 0

    val booksWithAnnotations =
        remember(annotations, booksById) {
            annotations
                .groupingBy { it.bookId }
                .eachCount()
                .entries
                .mapNotNull { (bid, cnt) ->
                    val title = booksById[bid]?.title ?: return@mapNotNull null
                    Triple(bid, title, cnt)
                }.sortedBy { it.second.lowercase() }
        }

    val filtered =
        remember(annotations, booksById, typeFilter, colorFilter, bookIdFilter, searchQuery) {
            AnnotationHelpers.filterAnnotations(
                items = annotations,
                booksById = booksById,
                typeFilter = typeFilter,
                colorFilter = colorFilter,
                bookIdFilter = bookIdFilter,
                query = searchQuery,
            )
        }

    val hasActiveFilter =
        typeFilter != NotebookTypeFilter.ALL ||
            colorFilter != null ||
            bookIdFilter != null ||
            searchQuery.isNotBlank()

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Type filter chips with counts
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(NotebookTypeFilter.entries) { filter ->
                    val count =
                        when (filter) {
                            NotebookTypeFilter.ALL -> annotations.size
                            NotebookTypeFilter.HIGHLIGHT -> highlightCount
                            NotebookTypeFilter.NOTE -> noteCount
                            NotebookTypeFilter.BOOKMARK -> bookmarkCount
                        }
                    FilterChip(
                        selected = typeFilter == filter,
                        onClick = {
                            typeFilter = filter
                            if (filter != NotebookTypeFilter.ALL && filter != NotebookTypeFilter.HIGHLIGHT) {
                                colorFilter = null
                            }
                        },
                        label = { Text("${filter.label} ($count)") },
                    )
                }
            }
        }

        // Search + Book Filter + Reset
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MythosSearchField(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    placeholder = "Search passages, notes, bookmarks, or books…",
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (booksWithAnnotations.isNotEmpty()) {
                        Box {
                            val selectedBookTitle = bookIdFilter?.let { booksById[it]?.title }
                            FilterChip(
                                selected = bookIdFilter != null,
                                onClick = { bookMenuExpanded = true },
                                leadingIcon = {
                                    Icon(
                                        Icons.Rounded.FilterList,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                label = {
                                    Text(
                                        text = selectedBookTitle ?: "All Books",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                            DropdownMenu(
                                expanded = bookMenuExpanded,
                                onDismissRequest = { bookMenuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("All Books (${annotations.size})") },
                                    onClick = {
                                        bookIdFilter = null
                                        bookMenuExpanded = false
                                    },
                                )
                                booksWithAnnotations.forEach { (bid, title, cnt) ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                "$title ($cnt)",
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        onClick = {
                                            bookIdFilter = bid
                                            bookMenuExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (hasActiveFilter) {
                        TextButton(
                            onClick = {
                                typeFilter = NotebookTypeFilter.ALL
                                colorFilter = null
                                bookIdFilter = null
                                searchQuery = ""
                            },
                        ) {
                            Text("Reset")
                        }
                    }
                }

                // Highlight color filter chips (when All or Highlights selected)
                if (typeFilter == NotebookTypeFilter.ALL || typeFilter == NotebookTypeFilter.HIGHLIGHT) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            FilterChip(
                                selected = colorFilter == null,
                                onClick = { colorFilter = null },
                                label = { Text("Any color") },
                            )
                        }
                        items(HighlightColor.entries) { c ->
                            FilterChip(
                                selected = colorFilter == c,
                                onClick = {
                                    colorFilter = if (colorFilter == c) null else c
                                    if (colorFilter != null) typeFilter = NotebookTypeFilter.HIGHLIGHT
                                },
                                leadingIcon = {
                                    Box(
                                        modifier =
                                            Modifier
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(c.toComposeColor()),
                                    )
                                },
                                label = { Text(c.label) },
                            )
                        }
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                EmptyStateCard(
                    title = if (hasActiveFilter) "No Matching Entries" else "Your Notebook Is Empty",
                    message =
                        if (hasActiveFilter) {
                            "Try adjusting your search words, color filter, or book filter."
                        } else {
                            "Highlight passages while reading, bookmark pages, or jot down notes and they will appear here."
                        },
                    icon = Icons.Rounded.FormatQuote,
                    actionLabel = if (hasActiveFilter) "Reset Filters" else null,
                    onAction =
                        if (hasActiveFilter) {
                            {
                                typeFilter = NotebookTypeFilter.ALL
                                colorFilter = null
                                bookIdFilter = null
                                searchQuery = ""
                            }
                        } else {
                            null
                        },
                )
            }
        } else {
            items(filtered, key = { "${it.type}_${it.id}" }) { ann ->
                val bookTitle = booksById[ann.bookId]?.title ?: "Book #${ann.bookId}"
                AnnotationCard(
                    annotation = ann,
                    bookTitle = bookTitle,
                    onBookClick = { onOpenBook(ann.bookId) },
                    onJump = { onOpenInReader(ann) },
                    jumpLabel = "Open in Reader",
                    onEdit = { onEditAnnotation(ann) },
                    onDelete = { onDeleteAnnotation(ann) },
                )
            }
        }
    }
}
