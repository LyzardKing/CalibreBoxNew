package com.example.calibreboxnew.data.auth

import android.content.Context
import android.util.Log
import com.dropbox.core.DbxRequestConfig
import com.dropbox.core.InvalidAccessTokenException
import com.dropbox.core.android.Auth
import com.dropbox.core.oauth.DbxCredential
import com.dropbox.core.oauth.DbxOAuthError
import com.dropbox.core.oauth.DbxOAuthException
import com.dropbox.core.v2.DbxClientV2
import com.example.calibreboxnew.BuildConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface DropboxAuthState {
    data object Loading : DropboxAuthState
    data object SignedOut : DropboxAuthState
    data object SignedIn : DropboxAuthState
    data object Expired : DropboxAuthState
}

/**
 * Single owner of the Dropbox OAuth client. Replaces the old global mutable client so the
 * UI, workers and content provider all share one serialized, refresh-token-aware session.
 */
class DropboxSession(
    private val credentialStore: CredentialStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clientFactory: (DbxRequestConfig, DbxCredential) -> DbxClientV2 = { config, credential ->
        DbxClientV2(config, credential)
    }
) {
    private val mutex = Mutex()
    private var client: DbxClientV2? = null
    private val requestConfig = DbxRequestConfig(TAG)

    private val _authState = MutableStateFlow<DropboxAuthState>(DropboxAuthState.Loading)
    val authState: StateFlow<DropboxAuthState> = _authState.asStateFlow()

    suspend fun restore() = mutex.withLock {
        val credential = withContext(ioDispatcher) { credentialStore.load() }
        if (credential != null) {
            client = clientFactory(requestConfig, credential)
            _authState.value = DropboxAuthState.SignedIn
        } else {
            client = null
            _authState.value = DropboxAuthState.SignedOut
        }
    }

    /** Returns a ready client or null when the user is not signed in. */
    suspend fun client(): DbxClientV2? = mutex.withLock {
        client?.let { return@withLock it }
        val credential = withContext(ioDispatcher) { credentialStore.load() }
        if (credential == null) {
            if (_authState.value == DropboxAuthState.Loading) {
                _authState.value = DropboxAuthState.SignedOut
            }
            return@withLock null
        }
        clientFactory(requestConfig, credential).also {
            client = it
            _authState.value = DropboxAuthState.SignedIn
        }
    }

    suspend fun onOAuthCredential(credential: DbxCredential): Boolean = mutex.withLock {
        val saved = withContext(ioDispatcher) { credentialStore.save(credential) }
        if (!saved) {
            Log.e(TAG, "Failed to store Dropbox credential securely.")
            return@withLock false
        }
        client = clientFactory(requestConfig, credential)
        _authState.value = DropboxAuthState.SignedIn
        true
    }

    suspend fun logout() = mutex.withLock {
        withContext(ioDispatcher) { credentialStore.clear() }
        client = null
        _authState.value = DropboxAuthState.SignedOut
    }

    /** Clears an invalid credential so the UI can ask the user to sign in again. */
    suspend fun markExpired() = mutex.withLock {
        withContext(ioDispatcher) { credentialStore.clear() }
        client = null
        _authState.value = DropboxAuthState.Expired
    }

    fun startLogin(context: Context) {
        Auth.startOAuth2PKCE(context, BuildConfig.DROPBOX_APP_KEY, requestConfig, emptyList())
    }

    /** Only for Dropbox SDK callback use inside ContentProvider (blocking APIs). */
    fun currentClientOrNull(): DbxClientV2? = client

    companion object {
        private const val TAG = "calibre-box"

        fun isPermanentAuthFailure(throwable: Throwable): Boolean {
            var current: Throwable? = throwable
            while (current != null) {
                when (current) {
                    is InvalidAccessTokenException -> return true
                    is DbxOAuthException -> {
                        if (current.dbxOAuthError.error == DbxOAuthError.INVALID_GRANT) return true
                    }
                }
                current = current.cause
            }
            return false
        }
    }
}
