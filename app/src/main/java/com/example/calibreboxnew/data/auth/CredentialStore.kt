package com.example.calibreboxnew.data.auth

import android.util.Log
import com.dropbox.core.oauth.DbxCredential

/**
 * Persists the Dropbox OAuth credential (including refresh token) encrypted at rest.
 * Legacy plaintext credentials are migrated and removed on first access.
 */
class CredentialStore(
    private val secureStore: KeyValueStore,
    private val legacyStore: KeyValueStore,
    private val cipher: CredentialCipher
) {

    fun load(): DbxCredential? {
        migrateLegacyIfNeeded()
        val encrypted = secureStore.getString(KEY_CREDENTIAL) ?: return null
        val json = cipher.decrypt(encrypted)
        if (json == null) {
            Log.w(TAG, "Stored Dropbox credential could not be decrypted; clearing it.")
            clear()
            return null
        }
        return try {
            DbxCredential.Reader.readFully(json)
        } catch (e: Exception) {
            Log.w(TAG, "Stored Dropbox credential is malformed; clearing it.", e)
            clear()
            null
        }
    }

    fun save(credential: DbxCredential): Boolean {
        val json = try {
            DbxCredential.Writer.writeToString(credential)
        } catch (e: Exception) {
            Log.e(TAG, "Could not serialize Dropbox credential", e)
            return false
        }
        val encrypted = cipher.encrypt(json) ?: return false
        secureStore.putString(KEY_CREDENTIAL, encrypted)
        legacyStore.putString(LEGACY_KEY_CREDENTIAL, null)
        return true
    }

    fun clear() {
        secureStore.putString(KEY_CREDENTIAL, null)
        legacyStore.putString(LEGACY_KEY_CREDENTIAL, null)
    }

    private fun migrateLegacyIfNeeded() {
        if (secureStore.getString(KEY_CREDENTIAL) != null) return
        val legacy = legacyStore.getString(LEGACY_KEY_CREDENTIAL) ?: return
        val json = legacy
        val encrypted = cipher.encrypt(json)
        if (encrypted != null) {
            secureStore.putString(KEY_CREDENTIAL, encrypted)
            legacyStore.putString(LEGACY_KEY_CREDENTIAL, null)
            Log.i(TAG, "Migrated legacy Dropbox credential to encrypted storage.")
        } else {
            Log.w(TAG, "Could not encrypt legacy Dropbox credential; dropping it.")
            legacyStore.putString(LEGACY_KEY_CREDENTIAL, null)
        }
    }

    companion object {
        private const val TAG = "CredentialStore"
        const val SECURE_PREFS_NAME = "auth_secure"
        const val LEGACY_PREFS_NAME = "DropboxPrefs"
        private const val KEY_CREDENTIAL = "dropbox_credential_encrypted"
        private const val LEGACY_KEY_CREDENTIAL = "dropbox_credential"
    }
}
