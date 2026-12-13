package fr.filebrother.data

import android.net.Uri
import android.os.Build
import fr.filebrother.data.net.Api
import fr.filebrother.data.net.findPinMismatch
import fr.filebrother.data.net.pinnedClientBuilder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Interceptor
import java.io.IOException

sealed interface AppState {
    data object Loading : AppState
    /** No server yet: ask URL + password, then show the certificate. */
    data object Setup : AppState
    /** Server known and pinned, but no valid token: ask the password only. */
    data class Login(val url: String, val pin: String) : AppState
    /** The server presented a different certificate than the pinned one. */
    data class CertChanged(val url: String, val oldPin: String, val newPin: String) : AppState
    data class Ready(val api: Api, val config: ServerConfig) : AppState
}

/** Items picked for a move, waiting for the user to choose the destination. */
data class PendingMove(val paths: List<String>)

/**
 * Owns the connection to the server. Every request goes through a client that
 * pins the accepted certificate and adds the bearer token; a 401 or a pin
 * mismatch anywhere in the app flips [state] so the UI can react.
 */
class Session(private val prefs: Prefs) {
    private val _state = MutableStateFlow<AppState>(AppState.Loading)
    val state: StateFlow<AppState> = _state.asStateFlow()

    /** Files shared into the app from another app, waiting for a destination folder. */
    val pendingShare = MutableStateFlow<List<Uri>>(emptyList())
    val pendingMove = MutableStateFlow<PendingMove?>(null)

    private val mutex = Mutex()

    suspend fun load() = mutex.withLock {
        val cfg = prefs.server()
        _state.value = when {
            cfg == null -> AppState.Setup
            cfg.token == null -> AppState.Login(cfg.url, cfg.pinSha256)
            else -> AppState.Ready(buildApi(cfg), cfg)
        }
    }

    /** Returns a ready API, loading saved settings if needed (used by background workers). */
    suspend fun api(): Api? {
        if (_state.value is AppState.Loading) load()
        return (_state.value as? AppState.Ready)?.api
    }

    fun buildApi(cfg: ServerConfig): Api {
        val auth = Interceptor { chain ->
            val req = chain.request().newBuilder().apply {
                cfg.token?.let { header("Authorization", "Bearer $it") }
            }.build()
            val resp = try {
                chain.proceed(req)
            } catch (e: IOException) {
                e.findPinMismatch()?.let { onPinMismatch(cfg, it.presentedSha256) }
                throw e
            }
            if (resp.code == 401 && cfg.token != null) onUnauthorized(cfg)
            resp
        }
        val client = pinnedClientBuilder(cfg.pinSha256).addInterceptor(auth).build()
        return Api(cfg.url, client)
    }

    private fun onPinMismatch(cfg: ServerConfig, presented: String) {
        val cur = _state.value
        if (cur is AppState.Ready && cur.config == cfg) {
            _state.value = AppState.CertChanged(cfg.url, cfg.pinSha256, presented)
        }
    }

    private fun onUnauthorized(cfg: ServerConfig) {
        val cur = _state.value
        if (cur is AppState.Ready && cur.config == cfg) {
            _state.value = AppState.Login(cfg.url, cfg.pinSha256)
            kotlinx.coroutines.runBlocking { prefs.clearToken() }
        }
    }

    /** Logs in against a pinned server and stores everything on success. */
    suspend fun login(url: String, pin: String, password: String) {
        val anon = buildApi(ServerConfig(url, pin, null))
        val token = anon.login(password, "${Build.MANUFACTURER} ${Build.MODEL}")
        val cfg = ServerConfig(url, pin, token)
        prefs.saveServer(url, pin, token)
        mutex.withLock { _state.value = AppState.Ready(buildApi(cfg), cfg) }
    }

    /** Accepts a changed certificate; the stored token is kept if still valid. */
    suspend fun trustNewCertificate(url: String, newPin: String) {
        val token = prefs.server()?.token
        prefs.saveServer(url, newPin, token)
        load()
    }

    suspend fun forget() {
        (_state.value as? AppState.Ready)?.api?.logout()
        prefs.forgetServer()
        _state.value = AppState.Setup
    }

    fun startOver() {
        _state.value = AppState.Setup
    }
}
