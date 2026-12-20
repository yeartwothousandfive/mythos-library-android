package com.mythos.library.feature.reader.tts

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun ManageVoicesOverlay(
    voiceRepository: VoiceModelRepository,
    selectedVoiceId: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val installStates by voiceRepository.installStates.collectAsStateWithLifecycle()
    val systemVoices by voiceRepository.systemVoices.collectAsStateWithLifecycle()
    val samplePlayingId by voiceRepository.samplePlayingVoiceId.collectAsStateWithLifecycle()
    val sampleLoadingId by voiceRepository.sampleLoadingVoiceId.collectAsStateWithLifecycle()
    val sampleError by voiceRepository.sampleError.collectAsStateWithLifecycle()

    var pendingRemoveVoice by remember { mutableStateOf<NarratorVoice?>(null) }

    LaunchedEffect(sampleError) {
        sampleError?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            voiceRepository.consumeSampleError()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            voiceRepository.stopSample()
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Top bar matching clean rounded-back + centered serif title
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Surface(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .size(42.dp)
                        .align(Alignment.CenterStart),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                Text(
                    text = "Manage voices",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                    ),
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "intro") {
                    Text(
                        text = "Voices are downloaded, not built in, so the app stays small. Once installed they read aloud with no connection at all.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }

                item(key = "header_neural") {
                    Text(
                        text = "INDIVIDUAL VOICES",
                        style = MaterialTheme.typography.labelMedium,
                        letterSpacing = 1.2.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                    )
                }

                items(
                    items = NarratorVoiceCatalog.NEURAL_VOICES,
                    key = { it.id },
                ) { voice ->
                    val installState = installStates[voice.id] ?: VoiceInstallState.NotInstalled
                    val isSelected = selectedVoiceId == voice.id && installState is VoiceInstallState.Installed
                    NeuralVoiceCard(
                        voice = voice,
                        installState = installState,
                        isSelected = isSelected,
                        isSamplePlaying = samplePlayingId == voice.id,
                        isSampleLoading = sampleLoadingId == voice.id,
                        onCardClick = {
                            if (installState is VoiceInstallState.Installed) {
                                scope.launch {
                                    voiceRepository.selectVoice(voice.id)
                                    Toast.makeText(
                                        context,
                                        "Narrator set to ${voice.displayName}",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            } else if (installState is VoiceInstallState.NotInstalled || installState is VoiceInstallState.Failed) {
                                voiceRepository.installVoice(voice.id)
                            }
                        },
                        onInstallClick = { voiceRepository.installVoice(voice.id) },
                        onCancelClick = { voiceRepository.cancelInstall(voice.id) },
                        onRemoveClick = { pendingRemoveVoice = voice },
                        onSampleClick = { voiceRepository.playSample(voice) },
                    )
                }

                item(key = "header_device") {
                    Text(
                        text = "DEVICE VOICES",
                        style = MaterialTheme.typography.labelMedium,
                        letterSpacing = 1.2.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 16.dp),
                    )
                }

                items(
                    items = systemVoices,
                    key = { it.id },
                ) { voice ->
                    val isSelected = selectedVoiceId == voice.id
                    SystemVoiceCard(
                        voice = voice,
                        isSelected = isSelected,
                        isSamplePlaying = samplePlayingId == voice.id,
                        isSampleLoading = sampleLoadingId == voice.id,
                        onSelectClick = {
                            scope.launch {
                                voiceRepository.selectVoice(voice.id)
                                Toast.makeText(
                                    context,
                                    "Narrator set to ${voice.displayName}",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        onSampleClick = { voiceRepository.playSample(voice) },
                    )
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(20.dp))
                }
            }
        }
    }

    val toRemove = pendingRemoveVoice
    if (toRemove != null) {
        AlertDialog(
            onDismissRequest = { pendingRemoveVoice = null },
            title = { Text("Remove ${toRemove.displayName}?") },
            text = {
                Text("This deletes the downloaded offline narrator files from your device. You can re-download it anytime.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        voiceRepository.removeVoice(toRemove.id)
                        pendingRemoveVoice = null
                    },
                ) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoveVoice = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun NeuralVoiceCard(
    voice: NarratorVoice,
    installState: VoiceInstallState,
    isSelected: Boolean,
    isSamplePlaying: Boolean,
    isSampleLoading: Boolean,
    onCardClick: () -> Unit,
    onInstallClick: () -> Unit,
    onCancelClick: () -> Unit,
    onRemoveClick: () -> Unit,
    onSampleClick: () -> Unit,
) {
    val isInstalled = installState is VoiceInstallState.Installed
    val borderColor = if (isSelected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
    }
    val borderWidth = if (isSelected) 1.5.dp else 1.dp

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(borderWidth, borderColor),
        tonalElevation = if (isSelected) 2.dp else 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onCardClick)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Status emblem circle (filled check if installed, sparkle if downloadable)
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(
                            if (isInstalled) {
                                MaterialTheme.colorScheme.primary.copy(alpha = if (isSelected) 0.22f else 0.14f)
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isInstalled) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Installed",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = "Downloadable voice",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = voice.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = voice.quality.badge,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        if (isSelected) {
                            Surface(
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    text = "ACTIVE",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(3.dp))

                    val sizeSubtitle = when (installState) {
                        is VoiceInstallState.Installed -> {
                            val mb = installState.sizeBytes.toDouble() / (1024.0 * 1024.0)
                            String.format(Locale.US, "Installed · %.1f MB", mb)
                        }
                        is VoiceInstallState.Downloading -> {
                            val pct = (installState.progress * 100f).toInt()
                            "Downloading · $pct%"
                        }
                        VoiceInstallState.Extracting -> "Extracting voice model..."
                        is VoiceInstallState.Failed -> "Download failed · tap Install to retry"
                        VoiceInstallState.NotInstalled -> {
                            String.format(Locale.US, "%.1f MB download", voice.downloadSizeMb)
                        }
                    }
                    Text(
                        text = sizeSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (installState is VoiceInstallState.Failed) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontWeight = FontWeight.Medium,
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = "${voice.accentAndGender}. ${voice.description}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                when (installState) {
                    is VoiceInstallState.Installed -> {
                        OutlinedButton(
                            onClick = onRemoveClick,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text("Remove", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    is VoiceInstallState.Downloading, VoiceInstallState.Extracting -> {
                        OutlinedButton(
                            onClick = onCancelClick,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text("Cancel")
                        }
                    }
                    VoiceInstallState.NotInstalled, is VoiceInstallState.Failed -> {
                        OutlinedButton(
                            onClick = onInstallClick,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text("Install", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            if (installState is VoiceInstallState.Downloading) {
                LinearProgressIndicator(
                    progress = { installState.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 10.dp),
                )
            } else if (installState is VoiceInstallState.Extracting) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 10.dp),
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onSampleClick)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isSampleLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        imageVector = if (isSamplePlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = when {
                        isSampleLoading -> "Loading sample..."
                        isSamplePlaying -> "Stop sample"
                        else -> "Listen to a sample"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun SystemVoiceCard(
    voice: NarratorVoice,
    isSelected: Boolean,
    isSamplePlaying: Boolean,
    isSampleLoading: Boolean,
    onSelectClick: () -> Unit,
    onSampleClick: () -> Unit,
) {
    val borderColor = if (isSelected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onSelectClick)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isSelected) Icons.Rounded.Check else Icons.Rounded.RecordVoiceOver,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = voice.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isSelected) {
                            Surface(
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    text = "ACTIVE",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = "${voice.accentAndGender} · ${voice.description}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onSampleClick)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isSampleLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        imageVector = if (isSamplePlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = if (isSamplePlaying) "Stop sample" else "Listen to a sample",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
