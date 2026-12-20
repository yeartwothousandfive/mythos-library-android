package com.mythos.library

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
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

    private var sharedUris by mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        captureShareIntent(intent)

        setContent {
            val session by authStore.sessionFlow.collectAsStateWithLifecycle(initialValue = AuthSession())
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

            MythosTheme(dynamicColor = session.dynamicColorEnabled) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val activeReaderBook = readerBookId
                    val activeReaderFile = readerFileId
                    when {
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
                                incomingShareUris = sharedUris,
                                onConsumeIncomingShares = { sharedUris = emptyList() },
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        captureShareIntent(intent)
    }

    private fun captureShareIntent(intent: Intent?) {
        if (intent == null) return
        val extracted = when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                listOfNotNull(uri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                uris.orEmpty()
            }
            else -> emptyList()
        }
        if (extracted.isNotEmpty()) {
            appLogger.i("Share", "Captured ${extracted.size} incoming shared file(s) via ${intent.action}")
            sharedUris = extracted
        }
    }
}
