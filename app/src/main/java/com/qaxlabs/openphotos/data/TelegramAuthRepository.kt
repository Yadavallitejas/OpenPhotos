package com.qaxlabs.openphotos.data

import android.content.Context
import android.os.Build
import android.util.Log
import com.qaxlabs.openphotos.BuildConfig
import com.qaxlabs.openphotos.data.db.UnifiedMediaDao
import com.qaxlabs.openphotos.data.db.UploadedItemDao
import com.qaxlabs.openphotos.data.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

// ── Auth State ────────────────────────────────────────────────────────────────

/**
 * Represents every possible state the MTProto auth flow can be in.
 * The UI layer observes this and navigates / renders accordingly.
 */
sealed class AuthState {
    /** TDLib client is starting; waiting for the first update from TDLib. */
    object Initializing : AuthState()

    /**
     * TDLib needs api_id / api_hash but none are saved yet (first run).
     * Navigate to the API credentials screen.
     */
    object WaitingCredentials : AuthState()

    /** Credentials accepted; TDLib is waiting for the user's phone number. */
    object WaitingPhoneNumber : AuthState()

    /** Phone submitted; TDLib is waiting for the OTP code. */
    object WaitingCode : AuthState()

    /**
     * OTP accepted but this account has 2FA enabled.
     * TDLib is waiting for the cloud password.
     */
    object WaitingPassword : AuthState()

    /** Full authentication complete. [phoneNumber] is E.164 ("+…"). */
    data class Authenticated(val phoneNumber: String) : AuthState()

    /** A recoverable error. The UI should surface [message] and stay on its screen. */
    data class Error(val message: String) : AuthState()
}

// ── Repository ────────────────────────────────────────────────────────────────

/**
 * Single source of truth for the Telegram authentication domain.
 *
 * ARCHITECTURE CONTRACT (tech_stack.md §3):
 * This is the ONLY class permitted to call [TelegramClient] (and therefore
 * TDLib) directly. ViewModels interact exclusively through this interface.
 */
@Singleton
class TelegramAuthRepository @Inject constructor(
    private val client: TelegramClient,
    private val secureStore: SecureStore,
    private val indexRepository: IndexRepository,
    private val vaultChannelRepository: VaultChannelRepository,
    private val dao: UploadedItemDao,
    private val unifiedMediaDao: UnifiedMediaDao,
    private val uploadRepository: UploadRepository,
    private val backupPreferences: BackupPreferences,
    private val workScheduler: WorkScheduler,
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
) {
    companion object {
        private const val TAG = "TelegramAuthRepository"
    }

    private val _authState = MutableStateFlow<AuthState>(AuthState.Initializing)
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private val authMutex = Mutex()
    private var hasSentParameters = false
    private var manualCredentialsPending = false
    private var lastScreenState: AuthState = AuthState.Initializing

    init {
        scope.launch {
            // Collect every TDLib update and forward auth-state changes first
            // so no initial update (e.g. WaitTdlibParameters) is dropped.
            launch {
                client.updates.collect { update ->
                    if (update is TdApi.UpdateAuthorizationState) {
                        handleAuthorizationState(update.authorizationState)
                    }
                }
            }

            // Start the TDLib client; updates begin flowing immediately.
            client.create()

            // Actively query TDLib for its current authorization state on launch
            runCatching {
                val state = client.send(TdApi.GetAuthorizationState())
                if (state is TdApi.AuthorizationState) {
                    handleAuthorizationState(state)
                }
            }.onFailure { e ->
                Log.w(TAG, "Failed to query initial authorization state: ${e.message}")
            }
        }
    }

    // ── Internal state machine ─────────────────────────────────────────────

    private suspend fun handleAuthorizationState(state: TdApi.AuthorizationState) = authMutex.withLock {
        handleAuthorizationStateUnlocked(state)
    }

    private suspend fun handleAuthorizationStateUnlocked(state: TdApi.AuthorizationState) {
        Log.d(TAG, "Handling TDLib AuthorizationState: ${state.javaClass.simpleName}")
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                if (hasSentParameters) return

                if (manualCredentialsPending) {
                    lastScreenState = AuthState.WaitingCredentials
                    _authState.value = AuthState.WaitingCredentials
                    return
                }

                // Try to auto-initialise from saved credentials (subsequent launches).
                val savedId   = secureStore.getApiId()
                val savedHash = secureStore.getApiHash()
                if (savedId != null && savedHash != null) {
                    hasSentParameters = true
                    // Stay in Initializing — the next state update will navigate the UI.
                    runCatching { performInitTdLib(savedId, savedHash) }
                        .onFailure { error ->
                            Log.e(TAG, "Auto-initialization failed: ${error.message}", error)
                            hasSentParameters = false
                            lastScreenState = AuthState.WaitingCredentials
                            _authState.value = AuthState.WaitingCredentials
                        }
                } else {
                    // First run — ask the user for credentials.
                    lastScreenState = AuthState.WaitingCredentials
                    _authState.value = AuthState.WaitingCredentials
                }
            }

            is TdApi.AuthorizationStateWaitPhoneNumber -> {
                if (manualCredentialsPending) return
                hasSentParameters = true
                lastScreenState = AuthState.WaitingPhoneNumber
                _authState.value = AuthState.WaitingPhoneNumber
            }

            is TdApi.AuthorizationStateWaitCode -> {
                if (manualCredentialsPending) return
                lastScreenState = AuthState.WaitingCode
                _authState.value = AuthState.WaitingCode
            }

            is TdApi.AuthorizationStateWaitPassword -> {
                if (manualCredentialsPending) return
                lastScreenState = AuthState.WaitingPassword
                _authState.value = AuthState.WaitingPassword
            }

            is TdApi.AuthorizationStateReady -> {
                manualCredentialsPending = false
                if (_authState.value is AuthState.Authenticated) return

                val cachedPhone = secureStore.getPhoneNumber() ?: "unknown"
                _authState.value = AuthState.Authenticated(cachedPhone)

                // Fetch real phone number asynchronously
                scope.launch {
                    val phone = try {
                        val me = client.send(TdApi.GetMe()) as TdApi.User
                        "+${me.phoneNumber}"
                    } catch (_: Exception) {
                        cachedPhone
                    }
                    secureStore.setPhoneNumber(phone)
                    if (phone != cachedPhone) {
                        _authState.value = AuthState.Authenticated(phone)
                    }

                    vaultChannelRepository.getOrCreateVaultChannel()
                    indexRepository.syncFromRemote()
                    if (backupPreferences.isAutoBackupEnabled()) {
                        runCatching { workScheduler.schedule() }
                    }
                }
            }

            is TdApi.AuthorizationStateLoggingOut,
            is TdApi.AuthorizationStateClosing -> {
                if (!manualCredentialsPending) {
                    _authState.value = AuthState.Initializing
                }
            }

            is TdApi.AuthorizationStateClosed -> {
                hasSentParameters = false
                if (!manualCredentialsPending) {
                    _authState.value = AuthState.Initializing
                }
                // Recreate the client after a clean close (e.g. logout or credential edit).
                client.destroy()
                client.create()
            }

            else -> {
                Log.w(TAG, "Unrecognized authorization state: ${state.javaClass.simpleName}")
            }
        }
    }

    // ── Public API called by AuthViewModel ────────────────────────────────

    suspend fun getSavedApiId(): Int? = secureStore.getApiId()

    suspend fun getSavedApiHash(): String? = secureStore.getApiHash()

    /**
     * Sets TDLib parameters and persists the credentials.
     * Re-initializes TDLib cleanly if parameters had already been applied earlier.
     */
    suspend fun initTdLib(apiId: Int, apiHash: String) = authMutex.withLock {
        manualCredentialsPending = false
        val currentState = runCatching { client.send(TdApi.GetAuthorizationState()) }.getOrNull()
        if (currentState != null && currentState !is TdApi.AuthorizationStateWaitTdlibParameters) {
            restartTdlibToWaitParametersLocked()
        }
        hasSentParameters = true
        try {
            performInitTdLib(apiId, apiHash)
        } catch (e: Exception) {
            hasSentParameters = false
            throw e
        }
    }

    private suspend fun restartTdlibToWaitParametersLocked() {
        val waitParamsDeferred = scope.async {
            withTimeoutOrNull(4_000L) {
                client.updates
                    .filterIsInstance<TdApi.UpdateAuthorizationState>()
                    .first { it.authorizationState is TdApi.AuthorizationStateWaitTdlibParameters }
            }
        }
        runCatching { client.close() }
        val arrived = waitParamsDeferred.await()
        if (arrived == null) {
            client.destroy()
            client.create()
            withTimeoutOrNull(2_000L) {
                client.updates
                    .filterIsInstance<TdApi.UpdateAuthorizationState>()
                    .first { it.authorizationState is TdApi.AuthorizationStateWaitTdlibParameters }
            }
        }
    }

    /**
     * Updates stored credentials in SecureStore and re-initializes TDLib parameters.
     */
    suspend fun updateCredentials(apiId: Int, apiHash: String) = authMutex.withLock {
        secureStore.setApiCredentials(apiId, apiHash)
        hasSentParameters = true
        try {
            performInitTdLib(apiId, apiHash)
        } catch (e: Exception) {
            hasSentParameters = false
            _authState.value = AuthState.WaitingCredentials
            throw e
        }
    }

    private suspend fun performInitTdLib(apiId: Int, apiHash: String) {
        secureStore.setApiCredentials(apiId, apiHash)

        val dbKey = secureStore.tdlibDatabaseKey()
        val dbDir = context.filesDir.absolutePath + "/tdlib"

        val params = TdApi.SetTdlibParameters().also { p ->
            p.useTestDc             = false
            p.databaseDirectory     = dbDir
            p.filesDirectory        = dbDir
            p.databaseEncryptionKey = dbKey
            p.useFileDatabase       = true
            p.useChatInfoDatabase   = true
            p.useMessageDatabase    = true
            p.useSecretChats        = false
            p.apiId                 = apiId
            p.apiHash               = apiHash
            p.systemLanguageCode    = Locale.getDefault().toLanguageTag()
            p.deviceModel           = Build.MODEL
            p.systemVersion         = Build.VERSION.RELEASE
            p.applicationVersion    = BuildConfig.VERSION_NAME
        }

        client.send(params)

        // Actively query TDLib for the updated authorization state immediately after parameters are applied
        runCatching {
            val currentState = client.send(TdApi.GetAuthorizationState())
            if (currentState is TdApi.AuthorizationState) {
                handleAuthorizationStateUnlocked(currentState)
            }
        }.onFailure { e ->
            Log.w(TAG, "GetAuthorizationState after SetTdlibParameters failed: ${e.message}")
        }
    }

    /** Submits the user's phone number (E.164 recommended, TDLib is lenient). */
    suspend fun setPhoneNumber(phone: String) {
        client.send(TdApi.SetAuthenticationPhoneNumber(phone, null))
    }

    /** Submits the OTP received via Telegram app or SMS. */
    suspend fun submitCode(code: String) {
        client.send(TdApi.CheckAuthenticationCode(code))
    }

    /** Submits the 2FA cloud password (only required when [AuthState.WaitingPassword]). */
    suspend fun submitPassword(password: String) {
        client.send(TdApi.CheckAuthenticationPassword(password))
    }

    /** Resets the auth flow to the phone number entry stage. */
    fun resetToPhoneEntry() {
        manualCredentialsPending = false
        lastScreenState = AuthState.WaitingPhoneNumber
        _authState.value = AuthState.WaitingPhoneNumber
    }

    /**
     * Resets the auth flow back to API credentials so users can fix an invalid api_id/api_hash
     * without uninstalling the app, closing TDLib cleanly in the background.
     */
    fun resetToCredentials() {
        scope.launch {
            authMutex.withLock {
                manualCredentialsPending = true
                hasSentParameters = false
                lastScreenState = AuthState.WaitingCredentials
                _authState.value = AuthState.WaitingCredentials
                val curState = runCatching { client.send(TdApi.GetAuthorizationState()) }.getOrNull()
                if (curState != null && curState !is TdApi.AuthorizationStateWaitTdlibParameters) {
                    runCatching { client.close() }
                }
            }
        }
    }

    /** Emits an [AuthState.Error] without touching TDLib (e.g. for local validation). */
    fun emitError(message: String) {
        if (_authState.value !is AuthState.Error && _authState.value !is AuthState.Initializing) {
            lastScreenState = _authState.value
        }
        _authState.value = AuthState.Error(message)
    }

    /** Clears the current error and restores the active onboarding step cleanly. */
    fun clearError() {
        if (_authState.value is AuthState.Error) {
            val restore = lastScreenState
            if (restore != AuthState.Initializing) {
                _authState.value = restore
                return
            }
        }
        scope.launch {
            try {
                val result = client.send(TdApi.GetAuthorizationState())
                handleAuthorizationState(result as TdApi.AuthorizationState)
            } catch (_: Exception) { }
        }
    }

    /**
     * Logs out of Telegram and clears saved session credentials (FR-AUTH-4).
     *
     * Sends TDLib's LogOut request, waits for TDLib to transition to
     * [TdApi.AuthorizationStateClosed], and then clears all local database records,
     * upload queue, and encrypted preferences. Recreates a clean [TelegramClient]
     * instance so the app returns to a clean login state.
     */
    suspend fun logout() {
        _authState.value = AuthState.Initializing
        try {
            // Register update listener before sending LogOut to avoid missing the state transition.
            val closedDeferred = scope.async {
                withTimeoutOrNull(10_000L) {
                    client.updates
                        .filterIsInstance<TdApi.UpdateAuthorizationState>()
                        .first { it.authorizationState is TdApi.AuthorizationStateClosed }
                }
            }

            try {
                client.send(TdApi.LogOut())
            } catch (e: Exception) {
                Log.w(TAG, "LogOut request failed: ${e.message}")
            }

            closedDeferred.await()
        } catch (e: Exception) {
            Log.e(TAG, "Error during logout flow: ${e.message}")
        } finally {
            uploadRepository.clearQueue()
            dao.clearAll()
            unifiedMediaDao.clearAll()
            vaultChannelRepository.clearCachedChannelId()
            secureStore.clear()

            client.destroy()
            client.create()
        }
    }
}
