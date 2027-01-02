package com.mythos.library

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mythos.library.core.crypto.AuthSession
import com.mythos.library.core.crypto.SecureAuthStore
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.network.ServerStatusTracker
import com.mythos.library.core.transfer.IncomingUploadIntentParser
import com.mythos.library.core.transfer.IncomingUploadRequest
import com.mythos.library.core.ui.theme.MythosTheme
import com.mythos.library.feature.auth.AuthScreen
import com.mythos.library.feature.logs.LogsScreen
import com.mythos.library.feature.main.MainShellScreen
import com.mythos.library.feature.reader.ReaderScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.collectLatest
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var authStore: SecureAuthStore

    @Inject
    lateinit var statusTracker: ServerStatusTracker

    @Inject
    lateinit var appLogger: AppLogger

    private var incomingUploads by mutableStateOf<List<IncomingUploadRequest>>(emptyList())

    @Volatile
    private var isSessionLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        splashScreen.setKeepOnScreenCondition { !isSessionLoaded }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            captureIncomingIntent(intent)
        } else {
            incomingUploads = restoreIncomingUploads(savedInstanceState)
        }

        setContent {
            val loadedSession by authStore.sessionFlow.collectAsStateWithLifecycle<AuthSession?>(initialValue = null)
            if (loadedSession != null) {
                isSessionLoaded = true
            }
            val session = loadedSession ?: AuthSession()
            val isWakingServer by statusTracker.isWakingServer.collectAsStateWithLifecycle()
            var readerBookId by rememberSaveable { mutableStateOf<Long?>(null) }
            var readerFileId by rememberSaveable { mutableStateOf<Long?>(null) }
            var readerInitialPositionJson by rememberSaveable { mutableStateOf<String?>(null) }
            var showLogs by rememberSaveable { mutableStateOf(false) }

            LaunchedEffect(Unit) {
                statusTracker.sessionRevoked.collectLatest {
                    appLogger.w("Auth", "Session revoked signal received — closing reader and clearing token")
                    readerBookId = null
                    readerFileId = null
                    readerInitialPositionJson = null
                    authStore.clearTokenOnly()
                }
            }

            val isAuthenticatedState = loadedSession?.isAuthenticated
            LaunchedEffect(incomingUploads, isAuthenticatedState) {
                val isAuthenticated = isAuthenticatedState ?: return@LaunchedEffect
                if (incomingUploads.isNotEmpty()) {
                    if (isAuthenticated) {
                        // Return to MainShellScreen if the user was inside the reader or logs so
                        // the upload confirmation dialog appears immediately.
                        showLogs = false
                        readerBookId = null
                        readerFileId = null
                        readerInitialPositionJson = null
                    } else {
                        Toast
                            .makeText(
                                this@MainActivity,
                                "Sign in to upload the selected book to Mythos Library.",
                                Toast.LENGTH_LONG,
                            ).show()
                    }
                }
            }

            MythosTheme(dynamicColor = session.dynamicColorEnabled) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val activeReaderBook = readerBookId
                    val activeReaderFile = readerFileId
                    when {
                        loadedSession == null -> Unit
                        showLogs -> {
                            LogsScreen(
                                serverUrl = session.serverUrl,
                                onBack = { showLogs = false },
                            )
                        }
                        !session.isAuthenticated -> {
                            AuthScreen(
                                initialServerUrl = session.serverUrl,
                                isWakingServer = isWakingServer,
                                onOpenLogs = { showLogs = true },
                            )
                        }
                        activeReaderBook != null && activeReaderFile != null -> {
                            ReaderScreen(
                                bookId = activeReaderBook,
                                fileId = activeReaderFile,
                                initialTargetPositionJson = readerInitialPositionJson,
                                onClose = {
                                    readerBookId = null
                                    readerFileId = null
                                    readerInitialPositionJson = null
                                },
                            )
                        }
                        else -> {
                            MainShellScreen(
                                session = session,
                                isWakingServer = isWakingServer,
                                incomingUploads = incomingUploads,
                                onConsumeIncomingUploads = { incomingUploads = emptyList() },
                                onOpenReader = { bId, fId, targetPosJson ->
                                    readerBookId = bId
                                    readerFileId = fId
                                    readerInitialPositionJson = targetPosJson
                                },
                                onOpenLogs = { showLogs = true },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        saveIncomingUploads(outState, incomingUploads)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureIncomingIntent(intent)
    }

    private fun captureIncomingIntent(intent: Intent?) {
        val extracted = IncomingUploadIntentParser.extract(intent, packageName)
        if (extracted.isNotEmpty()) {
            appLogger.i("Share", "Captured ${extracted.size} incoming file(s) via ${intent?.action}")
            incomingUploads =
                (incomingUploads + extracted)
                    .distinctBy { it.uri }
                    .take(IncomingUploadIntentParser.MAX_INCOMING_URIS)
        }
    }

    internal companion object {
        private const val STATE_INCOMING_UPLOAD_URIS = "incoming_upload_uris"
        private const val STATE_INCOMING_UPLOAD_MIMES = "incoming_upload_mimes"

        fun saveIncomingUploads(
            outState: Bundle,
            uploads: List<IncomingUploadRequest>,
        ) {
            if (uploads.isEmpty()) return
            outState.putStringArrayList(
                STATE_INCOMING_UPLOAD_URIS,
                ArrayList(uploads.map { it.uri.toString() }),
            )
            outState.putStringArrayList(
                STATE_INCOMING_UPLOAD_MIMES,
                ArrayList(uploads.map { it.mimeType.orEmpty() }),
            )
        }

        fun restoreIncomingUploads(savedInstanceState: Bundle): List<IncomingUploadRequest> {
            val uris = savedInstanceState.getStringArrayList(STATE_INCOMING_UPLOAD_URIS) ?: return emptyList()
            val mimes = savedInstanceState.getStringArrayList(STATE_INCOMING_UPLOAD_MIMES).orEmpty()
            return uris
                .mapIndexedNotNull { idx, rawUri ->
                    if (rawUri.isBlank()) return@mapIndexedNotNull null
                    val parsed = Uri.parse(rawUri)
                    if (!parsed.scheme.equals("content", ignoreCase = true)) return@mapIndexedNotNull null
                    val mime = mimes.getOrNull(idx)?.takeIf { it.isNotBlank() }
                    IncomingUploadRequest(uri = parsed, mimeType = mime)
                }.distinctBy { it.uri }
                .take(IncomingUploadIntentParser.MAX_INCOMING_URIS)
        }
    }
}
