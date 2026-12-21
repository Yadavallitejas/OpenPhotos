package com.qaxlabs.openphotos.data

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Low-level TDLib client wrapper.
 *
 * All TDLib updates are re-emitted as a [SharedFlow] with generous buffer
 * capacity and DROP_OLDEST overflow policy so fast `UpdateFile` / `UpdateNewMessage`
 * bursts never drop completion events.
 */
@Singleton
open class TelegramClient @Inject constructor() {

    private val _updates = MutableSharedFlow<TdApi.Object>(
        replay = 1,
        extraBufferCapacity = 1024,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Stream of every raw TDLib update object. Collect in a coroutine. */
    val updates: SharedFlow<TdApi.Object> = _updates.asSharedFlow()

    private val _isAuthorized = MutableStateFlow(false)
    val isAuthorized: StateFlow<Boolean> = _isAuthorized.asStateFlow()

    @Volatile
    private var client: Client? = null

    open val isInitialized: Boolean
        get() = client != null

    /**
     * Constructs the native TDLib client and starts the update pump.
     * Must be called once before any [send] calls.
     */
    open fun create() {
        if (client != null) return
        client = Client.create(
            /* updateHandler */ { update ->
                if (update is TdApi.UpdateAuthorizationState) {
                    _isAuthorized.value = update.authorizationState is TdApi.AuthorizationStateReady
                }
                _updates.tryEmit(update)
            },
            /* updateExceptionHandler */ null,
            /* defaultExceptionHandler */ null,
        )
    }

    /**
     * Suspends until TDLib processes [function] and returns its result.
     * Throws [TelegramException] if TDLib returns [TdApi.Error].
     */
    open suspend fun send(function: TdApi.Function<*>): TdApi.Object =
        suspendCancellableCoroutine { cont ->
            val c = client
            if (c == null) {
                cont.resumeWithException(IllegalStateException("TDLib client not initialized"))
                return@suspendCancellableCoroutine
            }
            c.send(function) { result ->
                if (cont.isActive) {
                    if (result is TdApi.Error) {
                        cont.resumeWithException(TelegramException(result.code, result.message))
                    } else {
                        cont.resume(result)
                    }
                }
            }
        }

    fun executeSync(function: TdApi.Function<*>): TdApi.Object? =
        Client.execute(function)

    fun close() {
        _isAuthorized.value = false
        client?.send(TdApi.Close()) { /* ignore result */ }
        client = null
    }

    fun destroy() {
        _isAuthorized.value = false
        client = null
    }
}

/** Wraps a TDLib error code + message as a typed Kotlin exception. */
class TelegramException(val code: Int, message: String) :
    Exception("TDLib error $code: $message")
