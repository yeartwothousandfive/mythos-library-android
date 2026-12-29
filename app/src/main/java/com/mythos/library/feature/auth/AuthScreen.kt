package com.mythos.library.feature.auth

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mythos.library.core.ui.components.MythosBrandLockup
import com.mythos.library.core.ui.components.MythosSurfaceCard
import com.mythos.library.core.ui.components.WakingServerBanner
import com.mythos.library.core.ui.theme.MythosIconSize
import com.mythos.library.core.ui.theme.MythosLayout
import com.mythos.library.core.ui.theme.MythosMotion
import com.mythos.library.core.ui.theme.MythosRadius
import com.mythos.library.core.ui.theme.MythosSpacing
import com.mythos.library.core.ui.theme.MythosThemeDefaults
import com.mythos.library.core.ui.theme.tabularFigures

private val PIN_PAD_ROWS =
    listOf(
        listOf('1', '2', '3'),
        listOf('4', '5', '6'),
        listOf('7', '8', '9'),
    )

@Composable
fun AuthScreen(
    initialServerUrl: String,
    isWakingServer: Boolean,
    onOpenLogs: () -> Unit = {},
    viewModel: AuthViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val reducedMotion = MythosThemeDefaults.reducedMotion
    val colorScheme = MaterialTheme.colorScheme
    val isDark = colorScheme.background.luminance() < 0.5f

    LaunchedEffect(initialServerUrl) {
        viewModel.prefillServerUrl(initialServerUrl)
    }

    val backdropBrush =
        Brush.verticalGradient(
            colors =
                listOf(
                    colorScheme.primary.copy(alpha = if (isDark) 0.12f else 0.08f),
                    colorScheme.tertiary.copy(alpha = if (isDark) 0.07f else 0.03f),
                    Color.Transparent,
                ),
        )

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(colorScheme.background)
                .background(backdropBrush)
                .safeDrawingPadding()
                .imePadding()
                .padding(horizontal = MythosSpacing.lg, vertical = MythosSpacing.md),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier =
                Modifier
                    .widthIn(max = MythosLayout.authCardMaxWidth)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MythosSpacing.lg),
        ) {
            MythosBrandLockup(emblemSize = 84.dp)

            if (isWakingServer) {
                WakingServerBanner(
                    message = "Waking up your Mythos server… this can take up to 45 seconds on free hosting.",
                )
            }

            MythosSurfaceCard(
                shape = RoundedCornerShape(MythosRadius.lg),
                containerColor = colorScheme.surfaceContainerLow,
                borderColor = colorScheme.outlineVariant.copy(alpha = 0.8f),
            ) {
                AnimatedContent(
                    targetState = state.step,
                    transitionSpec = {
                        val enterDuration = if (reducedMotion) 0 else MythosMotion.STANDARD_MS
                        val exitDuration = if (reducedMotion) 0 else MythosMotion.EXIT_MS
                        fadeIn(tween(enterDuration)) togetherWith fadeOut(tween(exitDuration))
                    },
                    label = "AuthStepTransition",
                ) { step ->
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(MythosSpacing.lg),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(MythosSpacing.md),
                    ) {
                        if (step == AuthStep.SERVER_URL) {
                            ServerUrlStepContent(
                                state = state,
                                onServerUrlChanged = viewModel::onServerUrlChanged,
                                onVerifyServer = viewModel::verifyServer,
                            )
                        } else {
                            PinStepContent(
                                state = state,
                                reducedMotion = reducedMotion,
                                onPinDigit = viewModel::onPinDigit,
                                onPinBackspace = viewModel::onPinBackspace,
                                onChangeServer = viewModel::backToServerStep,
                            )
                        }
                    }
                }
            }

            TextButton(
                onClick = onOpenLogs,
                modifier = Modifier.defaultMinSize(minHeight = MythosSpacing.touchTarget),
            ) {
                Icon(
                    imageVector = Icons.Rounded.BugReport,
                    contentDescription = null,
                    modifier = Modifier.size(MythosIconSize.xs),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Diagnostic Logs")
            }
        }
    }
}

@Composable
private fun ServerUrlStepContent(
    state: AuthUiState,
    onServerUrlChanged: (String) -> Unit,
    onVerifyServer: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MythosSpacing.xxs),
    ) {
        Text(
            text = "Connect Your Library",
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Text(
            text = "Enter your personal Mythos Library server URL. Credentials are encrypted with Android Keystore.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }

    OutlinedTextField(
        value = state.serverUrlInput,
        onValueChange = onServerUrlChanged,
        label = { Text("Server URL") },
        placeholder = { Text("https://your-library.onrender.com") },
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.Dns,
                contentDescription = null,
                modifier = Modifier.size(MythosIconSize.md),
            )
        },
        isError = state.errorMessage != null,
        supportingText =
            if (state.errorMessage != null) {
                {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(text = state.errorMessage)
                    }
                }
            } else {
                { Text("HTTPS recommended · saved privately on this device") }
            },
        singleLine = true,
        enabled = !state.isBusy,
        shape = RoundedCornerShape(MythosRadius.md),
        colors =
            OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            ),
        keyboardOptions =
            KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Go,
            ),
        keyboardActions = KeyboardActions(onGo = { onVerifyServer() }),
        modifier = Modifier.fillMaxWidth(),
    )

    Button(
        onClick = onVerifyServer,
        enabled = !state.isBusy && state.serverUrlInput.isNotBlank(),
        shape = RoundedCornerShape(MythosRadius.md),
        modifier =
            Modifier
                .fillMaxWidth()
                .height(52.dp),
    ) {
        if (state.isBusy) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary,
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text("Connecting…", fontWeight = FontWeight.SemiBold)
        } else {
            Text("Connect to Server", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun PinStepContent(
    state: AuthUiState,
    reducedMotion: Boolean,
    onPinDigit: (Char) -> Unit,
    onPinBackspace: () -> Unit,
    onChangeServer: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(MythosRadius.pill),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.CloudDone,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(MythosIconSize.xs),
            )
            Text(
                text = state.verifiedServerUrl,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    Text(
        text = "Enter Your 6-Digit PIN",
        style = MaterialTheme.typography.titleLarge,
        textAlign = TextAlign.Center,
    )

    PinDotsRow(
        enteredLength = state.pin.length,
        hasError = state.errorMessage != null,
        reducedMotion = reducedMotion,
    )

    if (state.errorMessage != null) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = state.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        }
    } else if (state.infoMessage != null) {
        Text(
            text = state.infoMessage,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }

    if (state.isBusy) {
        Box(
            modifier = Modifier.padding(vertical = MythosSpacing.xl),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
    } else {
        NumericPinPad(
            onDigit = onPinDigit,
            onBackspace = onPinBackspace,
        )
    }

    TextButton(
        onClick = onChangeServer,
        enabled = !state.isBusy,
        modifier = Modifier.defaultMinSize(minHeight = MythosSpacing.touchTarget),
    ) {
        Text("Change Server URL")
    }
}

@Composable
private fun PinDotsRow(
    enteredLength: Int,
    hasError: Boolean,
    reducedMotion: Boolean,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier =
            Modifier
                .padding(vertical = MythosSpacing.xs)
                .semantics {
                    contentDescription = "$enteredLength of 6 PIN digits entered"
                },
    ) {
        repeat(6) { index ->
            val filled = index < enteredLength
            val targetColor =
                when {
                    hasError -> MaterialTheme.colorScheme.error
                    filled -> MaterialTheme.colorScheme.primary
                    else -> Color.Transparent
                }
            val dotColor by animateColorAsState(
                targetValue = targetColor,
                animationSpec = tween(if (reducedMotion) 0 else MythosMotion.FAST_MS),
                label = "PinDotColor",
            )
            val borderColor =
                when {
                    hasError -> MaterialTheme.colorScheme.error
                    filled -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.outline
                }
            Box(
                modifier =
                    Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                        .border(1.5.dp, borderColor, CircleShape),
            )
        }
    }
}

@Composable
private fun NumericPinPad(
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Column(
        verticalArrangement = Arrangement.spacedBy(MythosSpacing.sm),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PIN_PAD_ROWS.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(MythosSpacing.md)) {
                row.forEach { digit ->
                    PinPadKey(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onDigit(digit)
                        },
                    ) {
                        Text(
                            text = digit.toString(),
                            style = MaterialTheme.typography.headlineSmall.tabularFigures(),
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(MythosSpacing.md)) {
            Spacer(modifier = Modifier.size(68.dp))
            PinPadKey(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onDigit('0')
                },
            ) {
                Text(
                    text = "0",
                    style = MaterialTheme.typography.headlineSmall.tabularFigures(),
                    fontWeight = FontWeight.Medium,
                )
            }
            PinPadKey(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onBackspace()
                },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Backspace,
                    contentDescription = "Delete digit",
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun PinPadKey(
    onClick: () -> Unit,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier.size(68.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(PaddingValues(0.dp)),
        ) {
            content()
        }
    }
}
