package com.basilyok.looprec.sync

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import com.basilyok.looprec.BuildConfig
import com.basilyok.looprec.data.LoopSettingsRepository
import com.basilyok.looprec.data.SecureCredentialsStore
import com.basilyok.looprec.transcription.TranscriptionHttp
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

class DriveAuthRequiredException(message: String) : IOException(message)

sealed interface DriveAuthOutcome {
    data class Authorized(val accessToken: String) : DriveAuthOutcome
    data class NeedsResolution(val pendingIntent: PendingIntent) : DriveAuthOutcome
    data class LaunchBrowserOAuth(val browserIntent: Intent) : DriveAuthOutcome
    data class Failed(val message: String) : DriveAuthOutcome
}

/**
 * Manages Google Drive `drive.file` OAuth access tokens via:
 * 1. Primary: Google Play Services [Identity.getAuthorizationClient] (zero secrets in app).
 * 2. Optional fallback: Custom OAuth Client ID (BuildConfig or Settings override) with PKCE
 *    redirecting to `com.basilyok.looprec:/oauth2redirect`.
 */
class GoogleDriveAuthManager(
    private val context: Context,
    private val settingsRepository: LoopSettingsRepository,
    private val credentialsStore: SecureCredentialsStore,
    private val httpClient: OkHttpClient = TranscriptionHttp.sharedClient
) {
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile
    private var lastAccessToken: String? = null
    @Volatile
    private var lastTokenExpiryMs: Long = 0L
    @Volatile
    private var pendingPkceVerifier: String? = null
    @Volatile
    private var pendingPkceClientId: String? = null
    @Volatile
    private var onPkceCallback: ((Result<String>) -> Unit)? = null

    suspend fun requestInteractiveConsent(): DriveAuthOutcome {
        val customClientId = resolveCustomClientId()
        // If the user explicitly supplied a custom client ID AND already prefers browser PKCE
        // or Play Services fails, try Play Services first for native Android UX.
        val psOutcome = runCatching {
            val request = buildPlayServicesAuthRequest()
            val result = Identity.getAuthorizationClient(context).authorize(request).await()
            if (result.hasResolution()) {
                val pending = result.pendingIntent
                    ?: return DriveAuthOutcome.Failed("Google authorization requires consent, but no prompt was returned.")
                DriveAuthOutcome.NeedsResolution(pending)
            } else {
                val token = result.accessToken
                if (token.isNullOrBlank()) {
                    DriveAuthOutcome.Failed("No access token returned by Google Play Services.")
                } else {
                    lastAccessToken = token
                    lastTokenExpiryMs = System.currentTimeMillis() + 50L * 60_000L
                    DriveAuthOutcome.Authorized(token)
                }
            }
        }

        val outcome = psOutcome.getOrNull()
        if (outcome is DriveAuthOutcome.Authorized || outcome is DriveAuthOutcome.NeedsResolution) {
            return outcome
        }

        val errorMsg = psOutcome.exceptionOrNull()?.message ?: "Google Play Services auth failed."
        if (customClientId.isNotBlank()) {
            return DriveAuthOutcome.LaunchBrowserOAuth(buildPkceBrowserIntent(customClientId))
        }
        return DriveAuthOutcome.Failed(
            "Google Drive sign-in is not yet configured for this build ($errorMsg). " +
                "Open the Setup Guide in Settings to register the app SHA-1 or enter a custom OAuth Client ID."
        )
    }

    fun handleConsentResult(intent: Intent?): DriveAuthOutcome {
        if (intent == null) {
            return DriveAuthOutcome.Failed("Google Drive authorization was canceled.")
        }
        return runCatching {
            val result = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(intent)
            val token = result.accessToken
            if (token.isNullOrBlank()) {
                DriveAuthOutcome.Failed("Authorization completed without an access token.")
            } else {
                lastAccessToken = token
                lastTokenExpiryMs = System.currentTimeMillis() + 50L * 60_000L
                DriveAuthOutcome.Authorized(token)
            }
        }.getOrElse { err ->
            DriveAuthOutcome.Failed(err.message ?: "Failed to complete Google Drive authorization.")
        }
    }

    fun setPkceCompletionListener(listener: ((Result<String>) -> Unit)?) {
        onPkceCallback = listener
    }

    suspend fun completePkceAuth(redirectUri: Uri) {
        val error = redirectUri.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            val res = Result.failure<String>(IOException("OAuth canceled or denied: $error"))
            onPkceCallback?.invoke(res)
            return
        }
        val code = redirectUri.getQueryParameter("code")
        val verifier = pendingPkceVerifier
        val clientId = pendingPkceClientId ?: resolveCustomClientId()
        pendingPkceVerifier = null

        if (code.isNullOrBlank() || verifier.isNullOrBlank() || clientId.isBlank()) {
            onPkceCallback?.invoke(Result.failure(IOException("Invalid OAuth redirect state.")))
            return
        }

        val tokenResult = withContext(Dispatchers.IO) {
            runCatching {
                val form = FormBody.Builder()
                    .add("client_id", clientId)
                    .add("code", code)
                    .add("code_verifier", verifier)
                    .add("redirect_uri", REDIRECT_URI)
                    .add("grant_type", "authorization_code")
                    .build()
                val req = Request.Builder().url(TOKEN_ENDPOINT).post(form).build()
                val body = httpClient.newCall(req).execute().use { resp ->
                    TranscriptionHttp.requireSuccessfulBody(resp, "Google OAuth")
                }
                val obj = json.parseToJsonElement(body).jsonObject
                val accessToken = obj["access_token"]?.jsonPrimitive?.content
                    ?: throw IOException("OAuth token response missing access_token.")
                val refreshToken = obj["refresh_token"]?.jsonPrimitive?.content.orEmpty()
                val expiresIn = obj["expires_in"]?.jsonPrimitive?.content?.toLongOrNull() ?: 3600L
                if (refreshToken.isNotBlank()) {
                    credentialsStore.setCustomOAuthTokens(refreshToken)
                }
                lastAccessToken = accessToken
                lastTokenExpiryMs = System.currentTimeMillis() + (expiresIn - 120L).coerceAtLeast(60L) * 1_000L
                accessToken
            }
        }
        onPkceCallback?.invoke(tokenResult)
    }

    suspend fun getAccessTokenSilently(forceRefresh: Boolean = false): String {
        val now = System.currentTimeMillis()
        val cached = lastAccessToken
        if (!forceRefresh && !cached.isNullOrBlank() && now < lastTokenExpiryMs) {
            return cached
        }

        // Try custom OAuth refresh token first if present
        val refreshToken = credentialsStore.getCustomOAuthRefreshToken()
        val customClientId = resolveCustomClientId()
        if (refreshToken.isNotBlank() && customClientId.isNotBlank()) {
            val refreshed = runCatching {
                refreshViaCustomOAuth(customClientId, refreshToken)
            }.getOrNull()
            if (!refreshed.isNullOrBlank()) return refreshed
        }

        // Otherwise ask Play Services AuthorizationClient silently
        return runCatching {
            val client = Identity.getAuthorizationClient(context)
            if (forceRefresh && !cached.isNullOrBlank()) {
                withContext(Dispatchers.IO) {
                    @Suppress("DEPRECATION")
                    runCatching { GoogleAuthUtil.clearToken(context, cached) }
                }
            }
            val result = client.authorize(buildPlayServicesAuthRequest()).await()
            if (result.hasResolution()) {
                throw DriveAuthRequiredException("Google Drive access expired. Tap Reconnect in Settings.")
            }
            val token = result.accessToken
                ?: throw DriveAuthRequiredException("Unable to refresh Google Drive access token.")
            lastAccessToken = token
            lastTokenExpiryMs = System.currentTimeMillis() + 50L * 60_000L
            token
        }.getOrElse { err ->
            if (err is DriveAuthRequiredException) throw err
            throw DriveAuthRequiredException(err.message ?: "Google Drive sign-in required.")
        }
    }

    suspend fun fetchAccountEmail(accessToken: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("https://www.googleapis.com/drive/v3/about?fields=user(emailAddress)")
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()
            val body = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string().orEmpty()
            }
            json.parseToJsonElement(body).jsonObject["user"]?.jsonObject
                ?.get("emailAddress")?.jsonPrimitive?.content
        }.getOrNull()
    }

    suspend fun disconnect() {
        val token = lastAccessToken
        lastAccessToken = null
        lastTokenExpiryMs = 0L
        if (!token.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                runCatching { GoogleAuthUtil.clearToken(context, token) }
            }
        }
        credentialsStore.clearCustomOAuthTokens()
        settingsRepository.setGoogleDriveSyncEnabled(false)
        settingsRepository.setGoogleDriveAccountEmail("")
    }

    suspend fun startBrowserPkceDirectly(): DriveAuthOutcome {
        val clientId = resolveCustomClientId()
        if (clientId.isBlank()) {
            return DriveAuthOutcome.Failed("Enter a Google OAuth Client ID first.")
        }
        return DriveAuthOutcome.LaunchBrowserOAuth(buildPkceBrowserIntent(clientId))
    }

    private suspend fun refreshViaCustomOAuth(clientId: String, refreshToken: String): String =
        withContext(Dispatchers.IO) {
            val form = FormBody.Builder()
                .add("client_id", clientId)
                .add("refresh_token", refreshToken)
                .add("grant_type", "refresh_token")
                .build()
            val req = Request.Builder().url(TOKEN_ENDPOINT).post(form).build()
            val body = httpClient.newCall(req).execute().use { resp ->
                TranscriptionHttp.requireSuccessfulBody(resp, "Google OAuth refresh")
            }
            val obj = json.parseToJsonElement(body).jsonObject
            val accessToken = obj["access_token"]?.jsonPrimitive?.content
                ?: throw DriveAuthRequiredException("OAuth refresh missing access_token.")
            val expiresIn = obj["expires_in"]?.jsonPrimitive?.content?.toLongOrNull() ?: 3600L
            lastAccessToken = accessToken
            lastTokenExpiryMs = System.currentTimeMillis() + (expiresIn - 120L).coerceAtLeast(60L) * 1_000L
            accessToken
        }

    private suspend fun resolveCustomClientId(): String {
        val settingsId = settingsRepository.settingsFlow.first().customGoogleOAuthClientId.trim()
        return settingsId.ifEmpty { BuildConfig.GOOGLE_OAUTH_CLIENT_ID.trim() }
    }

    private fun buildPlayServicesAuthRequest(): AuthorizationRequest {
        return AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
            .build()
    }

    private fun buildPkceBrowserIntent(clientId: String): Intent {
        val verifierBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val verifier = Base64.encodeToString(verifierBytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val challengeBytes = MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray())
        val challenge = Base64.encodeToString(challengeBytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        pendingPkceVerifier = verifier
        pendingPkceClientId = clientId

        val authUri = Uri.parse(AUTH_ENDPOINT).buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", DRIVE_FILE_SCOPE)
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "consent")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()
        return Intent(Intent.ACTION_VIEW, authUri)
    }

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val REDIRECT_URI = "com.basilyok.looprec:/oauth2redirect"
        private const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
    }
}
