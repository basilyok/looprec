package com.basilyok.looprec.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.basilyok.looprec.model.TranscriptionProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class SecureCredentials(
    val deepgramApiKey: String = "",
    val assemblyAiApiKey: String = "",
    val openAiApiKey: String = "",
    val geminiApiKey: String = "",
    val customOAuthClientSecret: String = "",
    val customOAuthRefreshToken: String = ""
)

data class CredentialsSummary(
    val hasDeepgramKey: Boolean = false,
    val deepgramPreview: String = "",
    val hasAssemblyAiKey: Boolean = false,
    val assemblyAiPreview: String = "",
    val hasOpenAiKey: Boolean = false,
    val openAiPreview: String = "",
    val hasGeminiKey: Boolean = false,
    val geminiPreview: String = "",
    val hasCustomOAuthRefreshToken: Boolean = false,
    val hasCustomOAuthClientSecret: Boolean = false,
    val customOAuthSecretPreview: String = ""
) {
    fun hasKey(provider: TranscriptionProvider): Boolean = when (provider) {
        TranscriptionProvider.DEEPGRAM -> hasDeepgramKey
        TranscriptionProvider.ASSEMBLY_AI -> hasAssemblyAiKey
        TranscriptionProvider.OPENAI -> hasOpenAiKey
        TranscriptionProvider.GEMINI -> hasGeminiKey
    }

    fun preview(provider: TranscriptionProvider): String = when (provider) {
        TranscriptionProvider.DEEPGRAM -> deepgramPreview
        TranscriptionProvider.ASSEMBLY_AI -> assemblyAiPreview
        TranscriptionProvider.OPENAI -> openAiPreview
        TranscriptionProvider.GEMINI -> geminiPreview
    }
}

/**
 * Abstract encryption primitive so JVM unit tests can validate persistence without Android Keystore.
 */
interface CryptoBox {
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray): ByteArray
}

class AndroidKeystoreCryptoBox(
    private val keyAlias: String = KEY_ALIAS
) : CryptoBox {

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        require(iv.size == GCM_IV_LENGTH) { "Unexpected GCM IV length: ${iv.size}" }
        val encrypted = cipher.doFinal(plaintext)
        return ByteArray(iv.size + encrypted.size).apply {
            System.arraycopy(iv, 0, this, 0, iv.size)
            System.arraycopy(encrypted, 0, this, iv.size, encrypted.size)
        }
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        require(ciphertext.size > GCM_IV_LENGTH) { "Encrypted payload is too short" }
        val iv = ciphertext.copyOfRange(0, GCM_IV_LENGTH)
        val body = ciphertext.copyOfRange(GCM_IV_LENGTH, ciphertext.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(body)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "looprec_credentials_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128
    }
}

/**
 * Local-only encrypted API key and OAuth refresh token store.
 * Credentials are NEVER included in cloud backups or logged.
 */
class SecureCredentialsStore internal constructor(
    private val storageFile: File,
    private val cryptoBox: CryptoBox
) {
    constructor(context: Context) : this(
        storageFile = File(context.filesDir, FILE_NAME),
        cryptoBox = AndroidKeystoreCryptoBox()
    )

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var cached: SecureCredentials = loadLocked()

    private val _credentialsFlow = MutableStateFlow(toSummary(cached))
    val credentialsFlow: StateFlow<CredentialsSummary> = _credentialsFlow.asStateFlow()

    fun getApiKey(provider: TranscriptionProvider): String = synchronized(lock) {
        when (provider) {
            TranscriptionProvider.DEEPGRAM -> cached.deepgramApiKey
            TranscriptionProvider.ASSEMBLY_AI -> cached.assemblyAiApiKey
            TranscriptionProvider.OPENAI -> cached.openAiApiKey
            TranscriptionProvider.GEMINI -> cached.geminiApiKey
        }
    }

    fun setApiKey(provider: TranscriptionProvider, rawKey: String) {
        val cleaned = rawKey.trim()
        synchronized(lock) {
            cached = when (provider) {
                TranscriptionProvider.DEEPGRAM -> cached.copy(deepgramApiKey = cleaned)
                TranscriptionProvider.ASSEMBLY_AI -> cached.copy(assemblyAiApiKey = cleaned)
                TranscriptionProvider.OPENAI -> cached.copy(openAiApiKey = cleaned)
                TranscriptionProvider.GEMINI -> cached.copy(geminiApiKey = cleaned)
            }
            saveLocked(cached)
            _credentialsFlow.value = toSummary(cached)
        }
    }

    fun getCustomOAuthRefreshToken(): String = synchronized(lock) { cached.customOAuthRefreshToken }

    fun getCustomOAuthClientSecret(): String = synchronized(lock) { cached.customOAuthClientSecret }

    fun setCustomOAuthClientSecret(secret: String) {
        synchronized(lock) {
            cached = cached.copy(customOAuthClientSecret = secret.trim())
            saveLocked(cached)
            _credentialsFlow.value = toSummary(cached)
        }
    }

    fun setCustomOAuthTokens(refreshToken: String, clientSecret: String = cached.customOAuthClientSecret) {
        synchronized(lock) {
            cached = cached.copy(
                customOAuthRefreshToken = refreshToken.trim(),
                customOAuthClientSecret = clientSecret.trim()
            )
            saveLocked(cached)
            _credentialsFlow.value = toSummary(cached)
        }
    }

    fun clearCustomOAuthTokens() {
        synchronized(lock) {
            cached = cached.copy(
                customOAuthRefreshToken = "",
                customOAuthClientSecret = ""
            )
            saveLocked(cached)
            _credentialsFlow.value = toSummary(cached)
        }
    }

    private fun loadLocked(): SecureCredentials {
        if (!storageFile.exists() || storageFile.length() == 0L) return SecureCredentials()
        return runCatching {
            val encrypted = storageFile.readBytes()
            val plain = cryptoBox.decrypt(encrypted).decodeToString()
            json.decodeFromString<SecureCredentials>(plain)
        }.getOrElse {
            SecureCredentials()
        }
    }

    private fun saveLocked(creds: SecureCredentials) {
        storageFile.parentFile?.mkdirs()
        val plaintext = json.encodeToString(creds).encodeToByteArray()
        val encrypted = cryptoBox.encrypt(plaintext)
        val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
        tmp.writeBytes(encrypted)
        if (!tmp.renameTo(storageFile)) {
            storageFile.writeBytes(encrypted)
            tmp.delete()
        }
    }

    private fun toSummary(creds: SecureCredentials): CredentialsSummary = CredentialsSummary(
        hasDeepgramKey = creds.deepgramApiKey.isNotBlank(),
        deepgramPreview = maskKey(creds.deepgramApiKey),
        hasAssemblyAiKey = creds.assemblyAiApiKey.isNotBlank(),
        assemblyAiPreview = maskKey(creds.assemblyAiApiKey),
        hasOpenAiKey = creds.openAiApiKey.isNotBlank(),
        openAiPreview = maskKey(creds.openAiApiKey),
        hasGeminiKey = creds.geminiApiKey.isNotBlank(),
        geminiPreview = maskKey(creds.geminiApiKey),
        hasCustomOAuthRefreshToken = creds.customOAuthRefreshToken.isNotBlank(),
        hasCustomOAuthClientSecret = creds.customOAuthClientSecret.isNotBlank(),
        customOAuthSecretPreview = maskKey(creds.customOAuthClientSecret)
    )

    companion object {
        private const val FILE_NAME = "secure_credentials.enc"

        internal fun maskKey(key: String): String {
            val trimmed = key.trim()
            if (trimmed.isEmpty()) return ""
            return if (trimmed.length <= 8) {
                "••••${trimmed.takeLast(2)}"
            } else {
                "${trimmed.take(3)}••••${trimmed.takeLast(4)}"
            }
        }
    }
}
