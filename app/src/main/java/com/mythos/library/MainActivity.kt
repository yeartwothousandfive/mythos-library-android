package com.mythos.library

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mythos.library.core.crypto.AuthSession
import com.mythos.library.core.crypto.SecureAuthStore
import com.mythos.library.core.network.ServerStatusTracker
import com.mythos.library.core.ui.theme.MythosTheme
import com.mythos.library.feature.auth.AuthScreen
import com.mythos.library.feature.main.MainShellScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.collectLatest
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var authStore: SecureAuthStore

    @Inject
    lateinit var statusTracker: ServerStatusTracker

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val session by authStore.sessionFlow.collectAsStateWithLifecycle(initialValue = AuthSession())
            val isWakingServer by statusTracker.isWakingServer.collectAsStateWithLifecycle()

            LaunchedEffect(Unit) {
                statusTracker.sessionRevoked.collectLatest {
                    authStore.clearTokenOnly()
                }
            }

            MythosTheme(dynamicColor = session.dynamicColorEnabled) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    if (session.isAuthenticated) {
                        MainShellScreen(
                            session = session,
                            isWakingServer = isWakingServer,
                        )
                    } else {
                        AuthScreen(
                            initialServerUrl = session.serverUrl,
                            isWakingServer = isWakingServer,
                        )
                    }
                }
            }
        }
    }
}
