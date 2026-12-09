package com.michaelp.doable.auth

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Home Assistant's standard OAuth2 login (the same flow the Companion app uses).
 *
 * The client id is a web page that lists the app's redirect, because Home Assistant
 * follows IndieAuth. See docs/PLAN.md, "Authentication".
 */
class AuthRepository(
    context: Context,
    private val http: OkHttpClient,
    private val crypto: TokenCrypto = TokenCrypto(),
) {
    private val prefs = context.getSharedPreferences("auth", Context.MODE_PRIVATE)
    private val refreshLock = Mutex()

    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<AuthState> = _state

    @Volatile private var accessToken: String? = null
    @Volatile private var accessExpiresAt: Long = 0

    sealed interface AuthState {
        data object SignedOut : AuthState
        data class SignedIn(val baseUrl: String) : AuthState
    }

    class AuthException(message: String, val revoked: Boolean = false) : IOException(message)

    private fun loadState(): AuthState {
        val base = prefs.getString(KEY_BASE, null)
        val refresh = prefs.getString(KEY_REFRESH, null)
        return if (base != null && refresh != null) AuthState.SignedIn(base) else AuthState.SignedOut
    }

    val baseUrl: String? get() = (state.value as? AuthState.SignedIn)?.baseUrl

    /**
     * Normalises what the person typed into an https base URL, or null if it can't be one.
     * Plain http is refused: the password would cross the network unencrypted.
     */
    fun normaliseBaseUrl(input: String): String? {
        var text = input.trim().trimEnd('/')
        if (text.isEmpty()) return null
        if (text.startsWith("http://", ignoreCase = true)) return null
        if (!text.startsWith("https://", ignoreCase = true)) text = "https://$text"
        val url = text.toHttpUrlOrNull() ?: return null
        if (!url.isHttps) return null
        return url.newBuilder().query(null).fragment(null).build().toString().trimEnd('/')
    }

    /** The URL to open in a browser tab. Remembers state to check the answer against. */
    fun startLogin(baseUrl: String): Uri {
        val state = randomHex(16)
        // PKCE (RFC 7636): another app that catches doable://auth-callback can't use the code
        // without this verifier. HA 2026.10+ checks it; older versions ignore both values.
        val verifier = randomHex(32)
        prefs.edit {
            putString(KEY_PENDING_BASE, baseUrl)
            putString(KEY_PENDING_STATE, state)
            putString(KEY_PENDING_VERIFIER, verifier)
        }
        return Uri.parse("$baseUrl/auth/authorize").buildUpon()
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("client_id", CLIENT_ID)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", codeChallenge(verifier))
            .appendQueryParameter("code_challenge_method", "S256")
            .build()
    }

    /** Handles doable://auth-callback?code=...&state=... */
    suspend fun finishLogin(callback: Uri) {
        val code = callback.getQueryParameter("code") ?: throw AuthException("Login was cancelled")
        val expected = prefs.getString(KEY_PENDING_STATE, null)
        val base = prefs.getString(KEY_PENDING_BASE, null)
        val verifier = prefs.getString(KEY_PENDING_VERIFIER, null)
        if (expected == null || base == null || verifier == null || callback.getQueryParameter("state") != expected) {
            throw AuthException("Login answer did not match. Please try again.")
        }
        val body = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("client_id", CLIENT_ID)
            .add("code_verifier", verifier)
            .build()
        val json = tokenRequest(base, body)
        val refresh = json["refresh_token"]?.jsonPrimitive?.content
            ?: throw AuthException("Home Assistant sent no refresh token")
        prefs.edit {
            putString(KEY_BASE, base)
            putString(KEY_REFRESH, crypto.encrypt(refresh))
            remove(KEY_PENDING_BASE)
            remove(KEY_PENDING_STATE)
            remove(KEY_PENDING_VERIFIER)
        }
        storeAccess(json)
        _state.value = AuthState.SignedIn(base)
    }

    /** A valid access token, refreshed when it is about to expire. */
    suspend fun accessToken(): String = refreshLock.withLock {
        val now = System.currentTimeMillis()
        accessToken?.let { if (now < accessExpiresAt - 60_000) return it }
        val base = baseUrl ?: throw AuthException("Not signed in", revoked = true)
        val refresh = prefs.getString(KEY_REFRESH, null)?.let(crypto::decrypt)
            ?: throw AuthException("Not signed in", revoked = true)
        val body = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refresh)
            .add("client_id", CLIENT_ID)
            .build()
        val json = tokenRequest(base, body)
        storeAccess(json)
        accessToken!!
    }

    /** Forget the token cached in memory, e.g. after the server refused it. */
    fun invalidateAccessToken() {
        accessToken = null
        accessExpiresAt = 0
    }

    suspend fun signOut() {
        val base = baseUrl
        val refresh = prefs.getString(KEY_REFRESH, null)?.let(crypto::decrypt)
        if (base != null && refresh != null) {
            // RFC 7009 revocation at /auth/revoke; action=revoke on /auth/token is deprecated in HA.
            runCatching { revoke(base, refresh) }
        }
        prefs.edit { clear() }
        invalidateAccessToken()
        _state.value = AuthState.SignedOut
    }

    private fun storeAccess(json: Map<String, kotlinx.serialization.json.JsonElement>) {
        accessToken = json["access_token"]?.jsonPrimitive?.content
            ?: throw AuthException("Home Assistant sent no access token")
        val seconds = json["expires_in"]?.jsonPrimitive?.long ?: 1800
        accessExpiresAt = System.currentTimeMillis() + seconds * 1000
    }

    private suspend fun revoke(base: String, refresh: String) = withContext(Dispatchers.IO) {
        val body = FormBody.Builder().add("token", refresh).build()
        http.newCall(Request.Builder().url("$base/auth/revoke").post(body).build()).execute().close()
    }

    private suspend fun tokenRequest(base: String, body: FormBody) = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("$base/auth/token").post(body).build()
        http.newCall(request).execute().use { response ->
            val text = response.body.string()
            if (loginRefused(response.code, text)) {
                // invalid_grant: the refresh token was revoked from the HA profile page.
                throw AuthException("Home Assistant refused the login", revoked = true)
            }
            if (!response.isSuccessful) throw AuthException("Home Assistant answered ${response.code}")
            if (text.isBlank()) emptyMap() else Json.parseToJsonElement(text).jsonObject
        }
    }

    companion object {
        const val CLIENT_ID = "https://michael-pocock.github.io/Do-able/"
        const val REDIRECT_URI = "doable://auth-callback"
        private const val KEY_BASE = "base_url"
        private const val KEY_REFRESH = "refresh_token"
        private const val KEY_PENDING_BASE = "pending_base"
        private const val KEY_PENDING_STATE = "pending_state"
        private const val KEY_PENDING_VERIFIER = "pending_verifier"

        /**
         * True only when Home Assistant itself refused the login: an OAuth error answer
         * (invalid_grant for a revoked token, access_denied for a switched-off user, ...).
         * A 400 or 403 page from nginx, a geo-block or an IP ban is not one, so it must not
         * make the person sign in again.
         */
        internal fun loginRefused(code: Int, body: String): Boolean {
            if (code != 400 && code != 401 && code != 403) return false
            val error = runCatching {
                (Json.parseToJsonElement(body).jsonObject["error"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            }.getOrNull() ?: return false
            return error in REFUSED
        }

        private val REFUSED = setOf("invalid_grant", "access_denied", "invalid_client", "unauthorized_client", "invalid_request")

        private fun randomHex(bytes: Int): String =
            ByteArray(bytes).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

        /** The S256 challenge for a PKCE verifier: base64url of its SHA-256, without padding. */
        internal fun codeChallenge(verifier: String): String {
            val hash = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(hash)
        }
    }
}
