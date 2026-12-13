package fr.filebrother.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.dataStore by preferencesDataStore("filebrother")

enum class ThemeMode { System, Light, Dark }
enum class SortMode { Name, Date, Size }

data class ServerConfig(val url: String, val pinSha256: String, val token: String?)

data class UiPrefs(
    val theme: ThemeMode = ThemeMode.System,
    val dynamicColor: Boolean = false,
    val grid: Boolean = false,
    val sort: SortMode = SortMode.Name,
    val lock: Boolean = true,
)

/** Persistent settings. The session token is encrypted with an Android Keystore key. */
class Prefs(private val context: Context) {
    private object K {
        val url = stringPreferencesKey("url")
        val pin = stringPreferencesKey("pin")
        val token = stringPreferencesKey("token_enc")
        val theme = stringPreferencesKey("theme")
        val dynamic = booleanPreferencesKey("dynamic")
        val grid = booleanPreferencesKey("grid")
        val sort = stringPreferencesKey("sort")
        val lock = booleanPreferencesKey("lock")
    }

    suspend fun server(): ServerConfig? {
        val p = context.dataStore.data.first()
        val url = p[K.url] ?: return null
        val pin = p[K.pin] ?: return null
        val token = p[K.token]?.let { runCatching { TokenCrypto.decrypt(it) }.getOrNull() }
        return ServerConfig(url, pin, token)
    }

    suspend fun saveServer(url: String, pin: String, token: String?) {
        context.dataStore.edit {
            it[K.url] = url
            it[K.pin] = pin
            if (token != null) it[K.token] = TokenCrypto.encrypt(token) else it.remove(K.token)
        }
    }

    suspend fun clearToken() = context.dataStore.edit { it.remove(K.token) }

    suspend fun forgetServer() = context.dataStore.edit {
        it.remove(K.url); it.remove(K.pin); it.remove(K.token)
    }

    val ui: Flow<UiPrefs> = context.dataStore.data.map { it.toUi() }

    private fun Preferences.toUi() = UiPrefs(
        theme = this[K.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.System,
        dynamicColor = this[K.dynamic] ?: false,
        grid = this[K.grid] ?: false,
        sort = this[K.sort]?.let { runCatching { SortMode.valueOf(it) }.getOrNull() } ?: SortMode.Name,
        lock = this[K.lock] ?: true,
    )

    suspend fun setTheme(t: ThemeMode) = context.dataStore.edit { it[K.theme] = t.name }
    suspend fun setDynamic(b: Boolean) = context.dataStore.edit { it[K.dynamic] = b }
    suspend fun setGrid(b: Boolean) = context.dataStore.edit { it[K.grid] = b }
    suspend fun setSort(s: SortMode) = context.dataStore.edit { it[K.sort] = s.name }
    suspend fun setLock(b: Boolean) = context.dataStore.edit { it[K.lock] = b }
}

private object TokenCrypto {
    private const val ALIAS = "filebrother_token_key"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(enc: String): String {
        val raw = Base64.decode(enc, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        return String(c.doFinal(raw, 12, raw.size - 12))
    }
}
