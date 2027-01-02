package com.mythos.library.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mythos.library.BuildConfig
import com.mythos.library.core.common.deviceDisplayName
import com.mythos.library.core.common.shortMessage
import com.mythos.library.core.crypto.SecureAuthStore
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.logging.LogRedactor
import com.mythos.library.core.network.MobileLoginRequestDto
import com.mythos.library.core.network.MobileLoginResponseDto
import com.mythos.library.core.network.MythosApiService
import com.mythos.library.core.sync.SyncManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import javax.inject.Inject

enum class AuthStep {
    SERVER_URL,
    PIN_UNLOCK,
}

data class AuthUiState(
    val step: AuthStep = AuthStep.SERVER_URL,
    val serverUrlInput: String = "",
    val verifiedServerUrl: String = "",
    val pin: String = "",
    val isBusy: Boolean = false,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
)

@HiltViewModel
class AuthViewModel
    @Inject
    constructor(
        private val api: MythosApiService,
        private val authStore: SecureAuthStore,
        private val syncManager: SyncManager,
        private val json: Json,
        private val logger: AppLogger,
    ) : ViewModel() {
        private val _uiState = MutableStateFlow(AuthUiState())
        val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

        fun prefillServerUrl(savedUrl: String) {
            if (savedUrl.isNotBlank() && _uiState.value.serverUrlInput.isBlank()) {
                _uiState.update {
                    it.copy(
                        serverUrlInput = savedUrl,
                        verifiedServerUrl = savedUrl,
                        step = AuthStep.PIN_UNLOCK,
                    )
                }
            }
        }

        fun onServerUrlChanged(value: String) {
            _uiState.update { it.copy(serverUrlInput = value, errorMessage = null) }
        }

        fun backToServerStep() {
            _uiState.update {
                it.copy(
                    step = AuthStep.SERVER_URL,
                    pin = "",
                    errorMessage = null,
                    infoMessage = null,
                )
            }
        }

        fun verifyServer() {
            if (_uiState.value.isBusy) return
            val normalized = SecureAuthStore.normalizeServerUrl(_uiState.value.serverUrlInput)
            if (normalized == null) {
                _uiState.update {
                    it.copy(
                        errorMessage =
                            "Enter a valid HTTPS Mythos server URL (e.g. https://your-library.onrender.com).",
                    )
                }
                return
            }

            _uiState.update { it.copy(isBusy = true, errorMessage = null, infoMessage = null) }
            viewModelScope.launch {
                logger.i("Auth", "Verifying server ${LogRedactor.formatHostOnly(normalized)}")
                runCatching {
                    api.health("$normalized/health")
                }.onSuccess { response ->
                    val ok = response.isSuccessful && response.body()?.status == "ok"
                    if (ok) {
                        logger.i("Auth", "Server health verified")
                        authStore.saveServerUrl(normalized)
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                serverUrlInput = normalized,
                                verifiedServerUrl = normalized,
                                step = AuthStep.PIN_UNLOCK,
                                infoMessage = "Connected to server. Enter your 6-digit PIN.",
                            )
                        }
                    } else {
                        logger.w("Auth", "Server health check rejected (HTTP ${response.code()})")
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                errorMessage =
                                    "Server responded with HTTP ${response.code()}. " +
                                        "Check the URL and try again.",
                            )
                        }
                    }
                }.onFailure { err ->
                    logger.e("Auth", "Server health check failed: ${err.shortMessage()}", err)
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            errorMessage =
                                "Could not reach server: ${err.localizedMessage ?: "Network error"}",
                        )
                    }
                }
            }
        }

        fun onPinDigit(digit: Char) {
            val current = _uiState.value
            if (current.isBusy || current.pin.length >= 6 || !digit.isDigit()) return
            val nextPin = current.pin + digit
            _uiState.update { it.copy(pin = nextPin, errorMessage = null) }
            if (nextPin.length == 6) {
                submitPin(nextPin)
            }
        }

        fun onPinBackspace() {
            val current = _uiState.value
            if (current.isBusy || current.pin.isEmpty()) return
            _uiState.update { it.copy(pin = it.pin.dropLast(1), errorMessage = null) }
        }

        private fun submitPin(pin: String) {
            if (_uiState.value.isBusy) return
            val serverUrl =
                _uiState.value.verifiedServerUrl.ifBlank {
                    SecureAuthStore.normalizeServerUrl(_uiState.value.serverUrlInput).orEmpty()
                }
            if (serverUrl.isBlank()) {
                backToServerStep()
                return
            }

            _uiState.update { it.copy(isBusy = true, errorMessage = null) }
            viewModelScope.launch {
                val deviceLabel = deviceDisplayName()

                runCatching {
                    api.login(
                        url = "$serverUrl/api/v1/auth/login",
                        body =
                            MobileLoginRequestDto(
                                pin = pin,
                                deviceName = deviceLabel,
                                appVersion = BuildConfig.VERSION_NAME,
                            ),
                    )
                }.onSuccess { response ->
                    val body = response.body()
                    if (response.isSuccessful && body?.ok == true && !body.token.isNullOrBlank()) {
                        logger.i("Auth", "PIN sign-in succeeded (tokenId=${body.tokenId ?: 0L})")
                        if (authStore.isSwitchingServer(serverUrl)) {
                            syncManager.wipeLocalDataForServerSwitch()
                        }
                        authStore.saveCredentials(
                            serverUrl = serverUrl,
                            bearerToken = body.token,
                            tokenId = body.tokenId ?: 0L,
                            deviceName = body.deviceName ?: deviceLabel,
                            expiresAt = body.expiresAt.orEmpty(),
                        )
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                pin = "",
                                infoMessage = null,
                                errorMessage = null,
                            )
                        }
                    } else {
                        val errDto =
                            response.errorBody()?.string()?.let { raw ->
                                runCatching {
                                    json.decodeFromString<MobileLoginResponseDto>(raw)
                                }.getOrNull()
                            }
                        val message =
                            when {
                                response.code() == 429 && (errDto?.lockedSeconds ?: 0) > 0 ->
                                    "Too many attempts. Locked for ${errDto?.lockedSeconds}s."
                                errDto?.attemptsUntilLock != null ->
                                    "Incorrect PIN (${errDto.attemptsUntilLock} attempts left before lockout)."
                                !errDto?.error.isNullOrBlank() -> errDto!!.error!!
                                else -> "Sign in failed (HTTP ${response.code()})."
                            }
                        logger.w("Auth", "PIN sign-in failed (HTTP ${response.code()}): $message")
                        _uiState.update { it.copy(isBusy = false, pin = "", errorMessage = message) }
                    }
                }.onFailure { err ->
                    logger.e("Auth", "PIN sign-in connection failed: ${err.shortMessage()}", err)
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            pin = "",
                            errorMessage =
                                "Connection failed: ${err.localizedMessage ?: "Network error"}",
                        )
                    }
                }
            }
        }
    }
