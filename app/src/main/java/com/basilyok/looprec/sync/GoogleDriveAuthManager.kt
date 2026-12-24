package com.basilyok.looprec.sync

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.basilyok.looprec.BuildConfig
import com.basilyok.looprec.data.LoopSettingsRepository
import com.basilyok.looprec.data.SecureCredentialsStore
import com.basilyok.looprec.transcription.TranscriptionHttp
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

class DriveAuthRequiredException(message: String) : IOException(message)

sealed interface DriveAuthOutcome {
    data class Authorized(val accessToken: String) : DriveAuthOutcome
    data class NeedsResolution(val pendingIntent: PendingIntent) : DriveAuthOutcome
    data class LaunchBrowserOAuth(val browserIntent: Intent) : DriveAuthOutcome
    data class SetupRequired(val reason: String) : DriveAuthOutcome
    data class Failed(val message: String) : DriveAuthOutcome
}

/**
 * Manages Google Drive `drive.file` OAuth access tokens via:
 * 1. Primary when configured: Custom Desktop OAuth Client ID + Loopback PKCE (`http://127.0.0.1:<port>`)
 *    in the system browser (requires zero SHA-1 registration and works reliably across Android versions).
 * 2. Fallback / default when no custom client ID is set: Google Play Services [Identity.getAuthorizationClient].
 *    If Play Services reports `UNREGISTERED_ON_API_CONSOLE` or `DEVELOPER_ERROR`, emits [DriveAuthOutcome.SetupRequired]
 *    so the UI opens the guided setup dialog immediately instead of failing with a cryptic snackbar.
 */
class GoogleDriveAuthManager(
    private val context: Context?,
    private val settingsRepository: LoopSettingsRepository?,
    private val credentialsStore: SecureCredentialsStore,
    private val httpClient: OkHttpClient = TranscriptionHttp.sharedClient,
    private val tokenEndpoint: String = TOKEN_ENDPOINT
) {
    internal constructor(
        credentialsStore: SecureCredentialsStore,
        httpClient: OkHttpClient,
        tokenEndpoint: String
    ) : this(
        context = null,
        settingsRepository = null,
        credentialsStore = credentialsStore,
        httpClient = httpClient,
        tokenEndpoint = tokenEndpoint
    )
    private val json = Json { ignoreUnknownKeys = true }
    private val authScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastAccessToken: String? = null
    @Volatile
    private var lastTokenExpiryMs: Long = 0L
    @Volatile
    private var activeLoopbackServer: ServerSocket? = null
    @Volatile
    private var onPkceCallback: ((Result<String>) -> Unit)? = null

    private fun requireContext(): Context =
        checkNotNull(context) { "Android Context is required for Play Services authorization." }

    private fun requireSettings(): LoopSettingsRepository =
        checkNotNull(settingsRepository) { "LoopSettingsRepository is required for this operation." }

    suspend fun requestInteractiveConsent(): DriveAuthOutcome {
        val customClientId = resolveCustomClientId()
        // If user configured a custom Desktop OAuth Client ID, go straight to browser loopback PKCE
        // instead of failing in Play Services AuthorizationClient.
        if (customClientId.isNotBlank()) {
            return startLoopbackPkceFlow(customClientId)
        }

        val psOutcome = runCatching {
            val request = buildPlayServicesAuthRequest()
            val result = Identity.getAuthorizationClient(requireContext()).authorize(request).await()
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

        val error = psOutcome.exceptionOrNull()
        if (error != null && isUnregisteredOrDeveloperError(error)) {
            return DriveAuthOutcome.SetupRequired(UNREGISTERED_SETUP_MESSAGE)
        }
        val errorMsg = error?.message ?: "Google Play Services auth failed."
        return DriveAuthOutcome.Failed(
            "Google Drive sign-in failed ($errorMsg). Open the Setup Guide in Settings to connect using a Desktop OAuth Client ID or register this app's SHA-1."
        )
    }

    fun handleConsentResult(intent: Intent?): DriveAuthOutcome {
        if (intent == null) {
            return DriveAuthOutcome.Failed("Google Drive authorization was canceled.")
        }
        return runCatching {
            val result = Identity.getAuthorizationClient(requireContext()).getAuthorizationResultFromIntent(intent)
            val token = result.accessToken
            if (token.isNullOrBlank()) {
                DriveAuthOutcome.Failed("Authorization completed without an access token.")
            } else {
                lastAccessToken = token
                lastTokenExpiryMs = System.currentTimeMillis() + 50L * 60_000L
                DriveAuthOutcome.Authorized(token)
            }
        }.getOrElse { err ->
            if (isUnregisteredOrDeveloperError(err)) {
                DriveAuthOutcome.SetupRequired(UNREGISTERED_SETUP_MESSAGE)
            } else {
                DriveAuthOutcome.Failed(err.message ?: "Failed to complete Google Drive authorization.")
            }
        }
    }

    fun setPkceCompletionListener(listener: ((Result<String>) -> Unit)?) {
        onPkceCallback = listener
    }

    suspend fun startBrowserPkceDirectly(clientIdOverride: String? = null): DriveAuthOutcome {
        val clientId = clientIdOverride?.trim()?.takeIf { it.isNotBlank() } ?: resolveCustomClientId()
        if (clientId.isBlank()) {
            return DriveAuthOutcome.SetupRequired("Enter a Google Desktop OAuth Client ID to sign in via browser.")
        }
        return startLoopbackPkceFlow(clientId)
    }

    private fun startLoopbackPkceFlow(clientId: String): DriveAuthOutcome {
        closeActiveLoopbackServer()
        val session = runCatching { createLoopbackSession(clientId) }.getOrElse { err ->
            return DriveAuthOutcome.Failed("Could not start local OAuth callback listener: ${err.message}")
        }
        activeLoopbackServer = session.serverSocket

        authScope.launch {
            awaitLoopbackCallback(session)
        }

        val authUri = Uri.parse(AUTH_ENDPOINT).buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", session.redirectUri)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", DRIVE_FILE_SCOPE)
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "consent")
            .appendQueryParameter("state", session.state)
            .appendQueryParameter("code_challenge", session.challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()
        return DriveAuthOutcome.LaunchBrowserOAuth(Intent(Intent.ACTION_VIEW, authUri))
    }

    internal data class LoopbackSession(
        val clientId: String,
        val serverSocket: ServerSocket,
        val redirectUri: String,
        val verifier: String,
        val challenge: String,
        val state: String
    )

    internal fun createLoopbackSession(clientId: String): LoopbackSession {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).apply {
            soTimeout = LOOPBACK_TIMEOUT_MS
        }
        val verifierBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(verifierBytes)
        val challengeBytes = MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray())
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(challengeBytes)
        val stateBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val state = Base64.getUrlEncoder().withoutPadding().encodeToString(stateBytes)
        return LoopbackSession(
            clientId = clientId,
            serverSocket = server,
            redirectUri = "http://127.0.0.1:${server.localPort}",
            verifier = verifier,
            challenge = challenge,
            state = state
        )
    }

    internal suspend fun awaitLoopbackCallback(session: LoopbackSession) = withContext(Dispatchers.IO) {
        val outcome = runCatching {
            session.serverSocket.use { server ->
                val socket = server.accept()
                socket.use { clientSocket ->
                    clientSocket.soTimeout = 10_000
                    val reader = BufferedReader(InputStreamReader(clientSocket.getInputStream()))
                    val requestLine = reader.readLine().orEmpty()
                    // Drain headers so the browser closes the request cleanly
                    while (true) {
                        val header = reader.readLine()
                        if (header.isNullOrEmpty()) break
                    }
                    val params = parseQueryParams(requestLine)
                    val oauthError = params["error"]
                    val returnedState = params["state"]
                    val code = params["code"]

                    val isSuccess = oauthError.isNullOrBlank() &&
                        !code.isNullOrBlank() &&
                        returnedState == session.state
                    val html = if (isSuccess) SUCCESS_HTML else ERROR_HTML
                    val htmlBytes = html.encodeToByteArray()
                    val httpResp = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: text/html; charset=UTF-8\r\n")
                        append("Content-Length: ").append(htmlBytes.size).append("\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    clientSocket.getOutputStream().apply {
                        write(httpResp.encodeToByteArray())
                        write(htmlBytes)
                        flush()
                    }

                    if (!oauthError.isNullOrBlank()) {
                        throw IOException("Google OAuth canceled or denied: $oauthError")
                    }
                    if (returnedState != session.state) {
                        throw IOException("Google OAuth state verification failed.")
                    }
                    if (code.isNullOrBlank()) {
                        throw IOException("Google OAuth callback did not contain an authorization code.")
                    }
                    exchangeAuthCode(
                        clientId = session.clientId,
                        code = code,
                        verifier = session.verifier,
                        redirectUri = session.redirectUri
                    )
                }
            }
        }
        if (activeLoopbackServer === session.serverSocket) {
            activeLoopbackServer = null
        }
        onPkceCallback?.invoke(outcome)
    }

    internal suspend fun exchangeAuthCode(
        clientId: String,
        code: String,
        verifier: String,
        redirectUri: String
    ): String = withContext(Dispatchers.IO) {
        val formBuilder = FormBody.Builder()
            .add("client_id", clientId)
            .add("code", code)
            .add("code_verifier", verifier)
            .add("redirect_uri", redirectUri)
            .add("grant_type", "authorization_code")

        val clientSecret = credentialsStore.getCustomOAuthClientSecret().trim()
        if (clientSecret.isNotBlank()) {
            formBuilder.add("client_secret", clientSecret)
        }

        val req = Request.Builder().url(tokenEndpoint).post(formBuilder.build()).build()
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

    private fun closeActiveLoopbackServer() {
        val prev = activeLoopbackServer
        activeLoopbackServer = null
        if (prev != null) {
            runCatching { prev.close() }
        }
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
            val ctx = requireContext()
            val client = Identity.getAuthorizationClient(ctx)
            if (forceRefresh && !cached.isNullOrBlank()) {
                withContext(Dispatchers.IO) {
                    @Suppress("DEPRECATION")
                    runCatching { GoogleAuthUtil.clearToken(ctx, cached) }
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
        closeActiveLoopbackServer()
        val token = lastAccessToken
        lastAccessToken = null
        lastTokenExpiryMs = 0L
        if (!token.isNullOrBlank()) {
            context?.let { ctx ->
                withContext(Dispatchers.IO) {
                    @Suppress("DEPRECATION")
                    runCatching { GoogleAuthUtil.clearToken(ctx, token) }
                }
            }
        }
        credentialsStore.clearCustomOAuthTokens()
        requireSettings().setGoogleDriveSyncEnabled(false)
        requireSettings().setGoogleDriveAccountEmail("")
    }

    private suspend fun refreshViaCustomOAuth(clientId: String, refreshToken: String): String =
        withContext(Dispatchers.IO) {
            val formBuilder = FormBody.Builder()
                .add("client_id", clientId)
                .add("refresh_token", refreshToken)
                .add("grant_type", "refresh_token")

            val clientSecret = credentialsStore.getCustomOAuthClientSecret().trim()
            if (clientSecret.isNotBlank()) {
                formBuilder.add("client_secret", clientSecret)
            }

            val req = Request.Builder().url(tokenEndpoint).post(formBuilder.build()).build()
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
        val settingsId = requireSettings().settingsFlow.first().customGoogleOAuthClientId.trim()
        return settingsId.ifEmpty { BuildConfig.GOOGLE_OAUTH_CLIENT_ID.trim() }
    }

    private fun buildPlayServicesAuthRequest(): AuthorizationRequest {
        return AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
            .build()
    }

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val RETURN_APP_DEEP_LINK = "com.basilyok.looprec://oauth2redirect?done=1"
        private const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        private const val LOOPBACK_TIMEOUT_MS = 180_000

        private const val UNREGISTERED_SETUP_MESSAGE =
            "Google Play Services reported UNREGISTERED_ON_API_CONSOLE. " +
                "Use Option 1 (Desktop App OAuth — works immediately in your browser with no SHA-1 needed) " +
                "or verify Option 2 (Android OAuth client package & SHA-1 in Google Cloud Console)."

        private const val SUCCESS_HTML =
            "<!doctype html><html><head><meta charset='utf-8'>" +
                "<meta name='viewport' content='width=device-width,initial-scale=1'>" +
                "<meta http-equiv='refresh' content='0;url=$RETURN_APP_DEEP_LINK'>" +
                "<title>LoopRec</title></head>" +
                "<body style='font-family:sans-serif;text-align:center;padding:48px 24px;'>" +
                "<h2>Google Drive connected!</h2>" +
                "<p>Returning to LoopRec…</p>" +
                "<p><a href='$RETURN_APP_DEEP_LINK' style='display:inline-block;padding:12px 20px;" +
                "background:#10b981;color:#fff;text-decoration:none;border-radius:8px;'>Open LoopRec</a></p>" +
                "</body></html>"

        private const val ERROR_HTML =
            "<!doctype html><html><head><meta charset='utf-8'>" +
                "<meta name='viewport' content='width=device-width,initial-scale=1'>" +
                "<title>LoopRec</title></head>" +
                "<body style='font-family:sans-serif;text-align:center;padding:48px 24px;'>" +
                "<h2>Authorization incomplete</h2>" +
                "<p>You can close this tab and return to LoopRec to try again.</p>" +
                "<p><a href='$RETURN_APP_DEEP_LINK'>Return to LoopRec</a></p>" +
                "</body></html>"

        internal fun isUnregisteredOrDeveloperError(err: Throwable): Boolean {
            val msg = (err.message.orEmpty() + " " + err.cause?.message.orEmpty()).uppercase()
            return msg.contains("UNREGISTERED_ON_API_CONSOLE") ||
                msg.contains("DEVELOPER_ERROR") ||
                msg.contains("STATUS=10") ||
                msg.contains("8: [8]") ||
                msg.contains("10: ")
        }

        internal fun parseQueryParams(requestLine: String): Map<String, String> {
            val path = requestLine.split(' ').getOrNull(1) ?: return emptyMap()
            val queryIdx = path.indexOf('?')
            if (queryIdx < 0 || queryIdx + 1 >= path.length) return emptyMap()
            val query = path.substring(queryIdx + 1).substringBefore('#')
            return query.split('&').mapNotNull { pair ->
                if (pair.isEmpty()) return@mapNotNull null
                val eq = pair.indexOf('=')
                if (eq < 0) {
                    URLDecoder.decode(pair, "UTF-8") to ""
                } else {
                    val key = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                    val value = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                    key to value
                }
            }.toMap()
        }
    }
}
