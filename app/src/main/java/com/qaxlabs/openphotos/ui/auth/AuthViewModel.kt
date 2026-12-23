package com.qaxlabs.openphotos.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.qaxlabs.openphotos.data.AuthState
import com.qaxlabs.openphotos.data.TelegramAuthRepository
import com.qaxlabs.openphotos.data.TelegramException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel for the entire auth flow.
 */
@HiltViewModel
class AuthViewModel @Inject constructor(
    private val repository: TelegramAuthRepository,
) : ViewModel() {

    companion object {
        private val API_HASH_REGEX = Regex("^[0-9a-fA-F]{32}$")

        fun isValidApiId(apiIdRaw: String): Boolean {
            val id = apiIdRaw.trim().toIntOrNull() ?: return false
            return id > 0
        }

        fun isValidApiHash(apiHash: String): Boolean {
            return API_HASH_REGEX.matches(apiHash.trim())
        }

        fun isValidOtpCode(code: String): Boolean {
            val trimmed = code.trim()
            return trimmed.length in 5..8 && trimmed.all { it.isDigit() }
        }
    }

    /** Mirrors [TelegramAuthRepository.authState] — the single source of truth. */
    val authState: StateFlow<AuthState> = repository.authState

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _savedApiId = MutableStateFlow("")
    val savedApiId: StateFlow<String> = _savedApiId.asStateFlow()

    private val _savedApiHash = MutableStateFlow("")
    val savedApiHash: StateFlow<String> = _savedApiHash.asStateFlow()

    init {
        loadSavedCredentials()
    }

    fun loadSavedCredentials() {
        viewModelScope.launch {
            _savedApiId.value = repository.getSavedApiId()?.toString().orEmpty()
            _savedApiHash.value = repository.getSavedApiHash().orEmpty()
        }
    }

    // ── Credentials Screen ─────────────────────────────────────────────────

    fun onApiCredentialsSubmitted(apiIdRaw: String, apiHashRaw: String) {
        val trimmedId = apiIdRaw.trim()
        val trimmedHash = apiHashRaw.trim()
        val apiId = trimmedId.toIntOrNull()
        if (apiId == null || apiId <= 0) {
            repository.emitError("api_id must be a valid positive number from my.telegram.org.")
            return
        }
        if (trimmedHash.isEmpty()) {
            repository.emitError("api_hash cannot be empty.")
            return
        }
        if (!isValidApiHash(trimmedHash)) {
            repository.emitError("api_hash must be a 32-character hexadecimal key from my.telegram.org.")
            return
        }
        _savedApiId.value = trimmedId
        _savedApiHash.value = trimmedHash
        launchAuth { repository.initTdLib(apiId, trimmedHash) }
    }

    // ── Phone Screen ───────────────────────────────────────────────────────

    fun onPhoneSubmitted(phone: String) {
        val trimmed = phone.trim()
        if (trimmed.isBlank() || trimmed.count { it.isDigit() } < 6) {
            repository.emitError("Please select your country and enter a valid phone number.")
            return
        }
        viewModelScope.launch {
            _isLoading.value = true
            try {
                repository.setPhoneNumber(trimmed)
            } catch (e: TelegramException) {
                val msg = e.message.orEmpty()
                val upper = msg.uppercase()
                val friendly = if (upper.contains("API_ID") || upper.contains("API_HASH")) {
                    "Telegram rejected your api_id or api_hash ($msg). Tap 'Change API credentials' below to edit them."
                } else {
                    "$msg — If this keeps happening, check your phone number or tap 'Change API credentials' below."
                }
                repository.emitError(friendly)
            } catch (e: Exception) {
                repository.emitError(e.message ?: "Unexpected error")
            } finally {
                _isLoading.value = false
            }
        }
    }

    // ── OTP Screen ─────────────────────────────────────────────────────────

    fun onCodeSubmitted(code: String) {
        val trimmed = code.trim()
        if (trimmed.isBlank()) {
            repository.emitError("Please enter the verification code.")
            return
        }
        if (!isValidOtpCode(trimmed)) {
            repository.emitError("Verification codes must be 5 to 8 digits.")
            return
        }
        launchAuth { repository.submitCode(trimmed) }
    }

    fun onBackToPhoneRequested() {
        repository.resetToPhoneEntry()
    }

    fun onBackToCredentialsRequested() {
        loadSavedCredentials()
        repository.resetToCredentials()
    }

    // ── 2FA Password Screen ────────────────────────────────────────────────

    fun onPasswordSubmitted(password: String) {
        if (password.isEmpty()) {
            repository.emitError("Please enter your cloud password.")
            return
        }
        launchAuth { repository.submitPassword(password) }
    }

    // ── Error handling & session ───────────────────────────────────────────

    fun clearError() = repository.clearError()

    fun logout() {
        launchAuth { repository.logout() }
    }

    // ── Helpers ────────────────────────────────────────────────────────────

    private fun launchAuth(block: suspend () -> Unit) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                block()
            } catch (e: TelegramException) {
                repository.emitError(e.message ?: "Unknown Telegram error")
            } catch (e: Exception) {
                repository.emitError(e.message ?: "Unexpected error")
            } finally {
                _isLoading.value = false
            }
        }
    }
}
