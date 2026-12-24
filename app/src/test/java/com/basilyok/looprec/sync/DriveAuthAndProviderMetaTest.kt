package com.basilyok.looprec.sync

import com.basilyok.looprec.data.CryptoBox
import com.basilyok.looprec.data.SecureCredentialsStore
import com.basilyok.looprec.model.TranscriptionProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.URLDecoder
import kotlin.io.path.createTempDirectory

class DriveAuthAndProviderMetaTest {

    private lateinit var tempDir: File
    private lateinit var mockServer: MockWebServer
    private val httpClient = OkHttpClient()

    private val xorCryptoBox = object : CryptoBox {
        override fun encrypt(plaintext: ByteArray) =
            ByteArray(plaintext.size) { (plaintext[it].toInt() xor 0x5A).toByte() }

        override fun decrypt(ciphertext: ByteArray) =
            ByteArray(ciphertext.size) { (ciphertext[it].toInt() xor 0x5A).toByte() }
    }

    @Before
    fun setUp() {
        tempDir = createTempDirectory("looprec_oauth_test").toFile()
        mockServer = MockWebServer()
        mockServer.start()
    }

    @After
    fun tearDown() {
        mockServer.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `all transcription providers expose complete comparative metadata`() {
        assertEquals(4, TranscriptionProvider.entries.size)
        TranscriptionProvider.entries.forEach { provider ->
            assertTrue("${provider.name} accuracyRating", provider.accuracyRating in 1..5)
            assertTrue("${provider.name} diarizationRating", provider.diarizationRating in 1..5)
            assertTrue("${provider.name} modelLabel", provider.modelLabel.isNotBlank())
            assertTrue("${provider.name} bestForTag", provider.bestForTag.isNotBlank())
            assertTrue("${provider.name} approxCostPerHour", provider.approxCostPerHour.isNotBlank())
            assertTrue("${provider.name} approxCostPerMin", provider.approxCostPerMin.isNotBlank())
            assertTrue("${provider.name} freeTierSummary", provider.freeTierSummary.isNotBlank())
            assertTrue("${provider.name} highlightModeLabel", provider.highlightModeLabel.isNotBlank())
            assertTrue("${provider.name} summaryIncludedLabel", provider.summaryIncludedLabel.isNotBlank())
            assertTrue("${provider.name} longClipLabel", provider.longClipLabel.isNotBlank())
        }
    }

    @Test
    fun `secure credentials store persists custom OAuth client secret encrypted`() {
        val file = File(tempDir, "creds.enc")
        val store1 = SecureCredentialsStore(file, xorCryptoBox)
        assertFalse(store1.credentialsFlow.value.hasCustomOAuthClientSecret)

        store1.setCustomOAuthClientSecret("  GOCSPX-secretValue9876  ")
        assertFalse(file.readBytes().decodeToString().contains("GOCSPX-secretValue9876"))
        assertTrue(store1.credentialsFlow.value.hasCustomOAuthClientSecret)
        assertEquals("GOC••••9876", store1.credentialsFlow.value.customOAuthSecretPreview)

        val store2 = SecureCredentialsStore(file, xorCryptoBox)
        assertEquals("GOCSPX-secretValue9876", store2.getCustomOAuthClientSecret())
        assertTrue(store2.credentialsFlow.value.hasCustomOAuthClientSecret)
        assertEquals("GOC••••9876", store2.credentialsFlow.value.customOAuthSecretPreview)

        store2.setCustomOAuthClientSecret("")
        assertFalse(store2.credentialsFlow.value.hasCustomOAuthClientSecret)
        assertEquals("", store2.credentialsFlow.value.customOAuthSecretPreview)
    }

    @Test
    fun `isUnregisteredOrDeveloperError detects Play Services setup errors`() {
        assertTrue(
            GoogleDriveAuthManager.isUnregisteredOrDeveloperError(
                IllegalStateException("8: [8] Unknown error [status=UNREGISTERED_ON_API_CONSOLE].")
            )
        )
        assertTrue(
            GoogleDriveAuthManager.isUnregisteredOrDeveloperError(
                IllegalStateException("10: DEVELOPER_ERROR")
            )
        )
        assertTrue(
            GoogleDriveAuthManager.isUnregisteredOrDeveloperError(
                IllegalStateException("Auth failed status=10")
            )
        )
        assertTrue(
            GoogleDriveAuthManager.isUnregisteredOrDeveloperError(
                IllegalStateException("8: [8] internal error")
            )
        )
        assertFalse(
            GoogleDriveAuthManager.isUnregisteredOrDeveloperError(
                IllegalStateException("User canceled sign-in")
            )
        )
        assertFalse(
            GoogleDriveAuthManager.isUnregisteredOrDeveloperError(
                IllegalStateException("Network timeout")
            )
        )
    }

    @Test
    fun `parseQueryParams decodes code state and error fields`() {
        val okParams = GoogleDriveAuthManager.parseQueryParams(
            "GET /?code=4%2F0abc-def&state=st%3D123&scope=https%3A%2F%2Fwww.googleapis.com%2Fauth%2Fdrive.file HTTP/1.1"
        )
        assertEquals("4/0abc-def", okParams["code"])
        assertEquals("st=123", okParams["state"])
        assertEquals("https://www.googleapis.com/auth/drive.file", okParams["scope"])

        val errParams = GoogleDriveAuthManager.parseQueryParams("GET /?error=access_denied HTTP/1.1")
        assertEquals("access_denied", errParams["error"])

        assertTrue(GoogleDriveAuthManager.parseQueryParams("GET / HTTP/1.1").isEmpty())
        assertTrue(GoogleDriveAuthManager.parseQueryParams("").isEmpty())
    }

    @Test
    fun `loopback PKCE callback exchanges auth code with client_secret and saves refresh token`() = runBlocking {
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"access_token":"ya29.access-xyz","refresh_token":"1//refresh-999","expires_in":3600}""")
        )

        val credsStore = SecureCredentialsStore(File(tempDir, "creds_pkce.enc"), xorCryptoBox)
        credsStore.setCustomOAuthClientSecret("GOCSPX-test-secret")

        val authManager = GoogleDriveAuthManager(
            credentialsStore = credsStore,
            httpClient = httpClient,
            tokenEndpoint = mockServer.url("/token").toString()
        )

        val session = authManager.createLoopbackSession("12345.apps.googleusercontent.com")
        assertTrue(session.redirectUri.startsWith("http://127.0.0.1:"))

        val callbackResult = CompletableDeferred<Result<String>>()
        authManager.setPkceCompletionListener { callbackResult.complete(it) }

        val waiterJob = launch(Dispatchers.IO) {
            authManager.awaitLoopbackCallback(session)
        }

        val callbackUrl = "${session.redirectUri}/?code=auth-code-42&state=${session.state}"
        val browserResponse = httpClient.newCall(Request.Builder().url(callbackUrl).get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            resp.body?.string().orEmpty()
        }
        assertTrue(browserResponse.contains("Google Drive connected!"))

        val result = withTimeout(5_000) { callbackResult.await() }
        waiterJob.join()

        assertTrue(result.isSuccess)
        assertEquals("ya29.access-xyz", result.getOrNull())
        assertEquals("1//refresh-999", credsStore.getCustomOAuthRefreshToken())

        val recorded = mockServer.takeRequest()
        val formParams = parseFormBody(recorded.body.readUtf8())
        assertEquals("12345.apps.googleusercontent.com", formParams["client_id"])
        assertEquals("GOCSPX-test-secret", formParams["client_secret"])
        assertEquals("auth-code-42", formParams["code"])
        assertEquals(session.verifier, formParams["code_verifier"])
        assertEquals(session.redirectUri, formParams["redirect_uri"])
        assertEquals("authorization_code", formParams["grant_type"])
    }

    @Test
    fun `loopback PKCE callback rejects state mismatch without calling token endpoint`() = runBlocking {
        val credsStore = SecureCredentialsStore(File(tempDir, "creds_badstate.enc"), xorCryptoBox)
        val authManager = GoogleDriveAuthManager(
            credentialsStore = credsStore,
            httpClient = httpClient,
            tokenEndpoint = mockServer.url("/token").toString()
        )

        val session = authManager.createLoopbackSession("12345.apps.googleusercontent.com")
        val callbackResult = CompletableDeferred<Result<String>>()
        authManager.setPkceCompletionListener { callbackResult.complete(it) }

        val waiterJob = launch(Dispatchers.IO) {
            authManager.awaitLoopbackCallback(session)
        }

        val callbackUrl = "${session.redirectUri}/?code=auth-code-42&state=wrong-state"
        val browserResponse = httpClient.newCall(Request.Builder().url(callbackUrl).get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            resp.body?.string().orEmpty()
        }
        assertTrue(browserResponse.contains("Authorization incomplete"))

        val result = withTimeout(5_000) { callbackResult.await() }
        waiterJob.join()

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("state verification failed"))
        assertEquals(0, mockServer.requestCount)
    }

    private fun parseFormBody(raw: String): Map<String, String> =
        raw.split('&').mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq < 0) null
            else URLDecoder.decode(part.substring(0, eq), "UTF-8") to URLDecoder.decode(part.substring(eq + 1), "UTF-8")
        }.toMap()
}
