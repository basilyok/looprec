package com.basilyok.looprec.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import com.basilyok.looprec.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

@Serializable
internal data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val name: String = "",
    val body: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GitHubReleaseAssetDto> = emptyList()
)

@Serializable
internal data class GitHubReleaseAssetDto(
    val name: String = "",
    @SerialName("content_type") val contentType: String = "",
    val size: Long = 0L,
    val digest: String? = null,
    @SerialName("browser_download_url") val browserDownloadUrl: String = ""
)

data class AppUpdateInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkAssetName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val expectedSha256Hex: String?
)

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data class Checking(val manual: Boolean) : UpdateUiState
    data class Available(
        val info: AppUpdateInfo,
        val showPromptDialog: Boolean
    ) : UpdateUiState
    data class Downloading(
        val info: AppUpdateInfo,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : UpdateUiState {
        val progressFraction: Float?
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                null
            }
    }
    data class ReadyToInstall(
        val info: AppUpdateInfo,
        val apkFile: File,
        val awaitingInstallPermission: Boolean = false
    ) : UpdateUiState
    data class UpToDate(val currentVersion: String) : UpdateUiState
    data class Error(
        val message: String,
        val info: AppUpdateInfo? = null
    ) : UpdateUiState
}

/**
 * Pure semantic version comparator for GitHub release tags (e.g. `v2.2.0` vs `2.1.2`).
 */
object AppVersionComparator {

    private data class ParsedVersion(
        val numbers: List<Int>,
        val preRelease: String?
    )

    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").trim()

    fun compareVersions(leftRaw: String, rightRaw: String): Int {
        val left = parse(leftRaw) ?: return 0
        val right = parse(rightRaw) ?: return 0

        val maxLen = maxOf(left.numbers.size, right.numbers.size)
        for (i in 0 until maxLen) {
            val l = left.numbers.getOrElse(i) { 0 }
            val r = right.numbers.getOrElse(i) { 0 }
            if (l != r) return l.compareTo(r)
        }

        // Final release sorts newer than pre-release of the same numeric version (2.2.0 > 2.2.0-rc1)
        return when {
            left.preRelease == null && right.preRelease == null -> 0
            left.preRelease == null -> 1
            right.preRelease == null -> -1
            else -> left.preRelease.compareTo(right.preRelease, ignoreCase = true)
        }
    }

    fun isRemoteNewer(currentVersion: String, remoteTagOrVersion: String): Boolean {
        if (parse(currentVersion) == null || parse(remoteTagOrVersion) == null) return false
        return compareVersions(remoteTagOrVersion, currentVersion) > 0
    }

    private fun parse(raw: String): ParsedVersion? {
        val cleaned = normalizeVersion(raw).substringBefore('+').trim()
        if (cleaned.isEmpty()) return null
        val mainPart = cleaned.substringBefore('-')
        val preRelease = cleaned.substringAfter('-', missingDelimiterValue = "")
            .trim()
            .takeIf { it.isNotEmpty() }

        val segments = mainPart.split('.')
        if (segments.isEmpty()) return null
        val nums = segments.map { seg ->
            seg.trim().toIntOrNull() ?: return null
        }
        return ParsedVersion(numbers = nums, preRelease = preRelease)
    }
}

/**
 * Checks GitHub Releases (`basilyok/looprec`) when LoopRec is opened, downloads verified `.apk`
 * updates with progress and optional SHA-256 verification, and launches Android's package installer.
 *
 * Strictly event-driven on app foreground/manual check — zero periodic background polling.
 */
class AppUpdateManager internal constructor(
    private val context: Context?,
    private val updatesDir: File,
    private val currentVersionName: String,
    private val latestReleaseUrl: String = DEFAULT_LATEST_RELEASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient()
) {
    constructor(context: Context) : this(
        context = context.applicationContext,
        updatesDir = File(context.applicationContext.cacheDir, UPDATES_CACHE_SUBDIR),
        currentVersionName = BuildConfig.VERSION_NAME
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val checkMutex = Mutex()

    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    init {
        cleanupStaleCachedApks()
    }

    suspend fun checkForUpdates(
        manual: Boolean,
        skippedVersionTag: String = ""
    ): Result<AppUpdateInfo?> = checkMutex.withLock {
        val existing = _state.value
        if (existing is UpdateUiState.Downloading) {
            return Result.success(existing.info)
        }
        if (!manual && existing is UpdateUiState.ReadyToInstall) {
            return Result.success(existing.info)
        }

        _state.value = UpdateUiState.Checking(manual = manual)

        val fetchResult = withContext(Dispatchers.IO) {
            runCatching {
                cleanupStaleCachedApks()
                val request = Request.Builder()
                    .url(latestReleaseUrl)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "LoopRec-Android/$currentVersionName")
                    .get()
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("GitHub update check failed (HTTP ${response.code}).")
                    }
                    val bodyText = response.body?.string().orEmpty()
                    if (bodyText.isBlank()) {
                        throw IOException("Empty response from GitHub Releases.")
                    }
                    parseReleaseToUpdateInfo(
                        rawJson = bodyText,
                        currentVersion = currentVersionName,
                        json = json
                    )
                }
            }
        }

        return fetchResult.fold(
            onSuccess = { updateInfo ->
                if (updateInfo == null) {
                    _state.value = if (manual) {
                        UpdateUiState.UpToDate(currentVersionName)
                    } else {
                        UpdateUiState.Idle
                    }
                    Result.success(null)
                } else {
                    val isSkipped = !manual &&
                        skippedVersionTag.isNotBlank() &&
                        skippedVersionTag.equals(updateInfo.tagName, ignoreCase = true)
                    _state.value = UpdateUiState.Available(
                        info = updateInfo,
                        showPromptDialog = !isSkipped
                    )
                    Result.success(updateInfo)
                }
            },
            onFailure = { err ->
                if (err is CancellationException) throw err
                _state.value = if (manual) {
                    UpdateUiState.Error(err.message ?: "Unable to check GitHub for updates.")
                } else {
                    // Fail quietly on automatic startup checks (e.g. airplane mode / offline)
                    UpdateUiState.Idle
                }
                Result.failure(err)
            }
        )
    }

    suspend fun downloadUpdate(info: AppUpdateInfo): Result<File> {
        val current = _state.value
        if (current is UpdateUiState.Downloading) {
            return Result.failure(IllegalStateException("An update download is already in progress."))
        }

        val targetFile = targetApkFileFor(info)
        val partFile = File(updatesDir, "${targetFile.name}.part")

        return try {
            val file = withContext(Dispatchers.IO) {
                updatesDir.mkdirs()

                // Reuse an already-downloaded and verified APK if present in cache
                if (isExistingApkVerified(targetFile, info)) {
                    return@withContext targetFile
                }

                partFile.delete()
                _state.value = UpdateUiState.Downloading(
                    info = info,
                    downloadedBytes = 0L,
                    totalBytes = info.apkSizeBytes
                )

                val request = Request.Builder()
                    .url(info.apkDownloadUrl)
                    .header("User-Agent", "LoopRec-Android/$currentVersionName")
                    .get()
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("APK download failed (HTTP ${response.code}).")
                    }
                    val body = response.body ?: throw IOException("Empty APK response body.")
                    val contentLength = body.contentLength().takeIf { it > 0L } ?: info.apkSizeBytes
                    val digest = MessageDigest.getInstance("SHA-256")
                    val headerPreview = ByteArray(4)
                    var headerRead = 0
                    var downloaded = 0L
                    var lastEmitMs = 0L

                    body.byteStream().use { input ->
                        FileOutputStream(partFile).use { output ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue

                                if (headerRead < 4) {
                                    val toCopy = minOf(4 - headerRead, read)
                                    System.arraycopy(buffer, 0, headerPreview, headerRead, toCopy)
                                    headerRead += toCopy
                                }

                                output.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                downloaded += read

                                val nowMs = safeElapsedRealtime()
                                if (nowMs - lastEmitMs >= 80L) {
                                    lastEmitMs = nowMs
                                    _state.value = UpdateUiState.Downloading(
                                        info = info,
                                        downloadedBytes = downloaded,
                                        totalBytes = contentLength
                                    )
                                }
                            }
                            output.fd.sync()
                        }
                    }

                    if (downloaded <= 0L || !hasZipMagicBytes(headerPreview, headerRead)) {
                        throw IOException("Downloaded file is not a valid Android APK package.")
                    }

                    if (info.apkSizeBytes > 0L && downloaded != info.apkSizeBytes) {
                        throw IOException(
                            "Incomplete APK download ($downloaded of ${info.apkSizeBytes} bytes)."
                        )
                    }

                    val expectedSha = info.expectedSha256Hex?.trim()?.lowercase(Locale.US)
                    if (!expectedSha.isNullOrEmpty()) {
                        val actualSha = digest.digest().toHexLower()
                        if (actualSha != expectedSha) {
                            throw IOException("APK SHA-256 integrity check failed.")
                        }
                    }

                    targetFile.delete()
                    if (!partFile.renameTo(targetFile)) {
                        partFile.copyTo(targetFile, overwrite = true)
                        partFile.delete()
                    }
                    targetFile
                }
            }

            val needsPermission = context != null && !canRequestPackageInstalls(context)
            _state.value = UpdateUiState.ReadyToInstall(
                info = info,
                apkFile = file,
                awaitingInstallPermission = needsPermission
            )
            Result.success(file)
        } catch (cancelled: CancellationException) {
            partFile.delete()
            _state.value = UpdateUiState.Available(info = info, showPromptDialog = false)
            throw cancelled
        } catch (err: Throwable) {
            partFile.delete()
            _state.value = UpdateUiState.Error(
                message = err.message ?: "Failed to download update APK.",
                info = info
            )
            Result.failure(err)
        }
    }

    fun dismissPromptForSession() {
        when (val s = _state.value) {
            is UpdateUiState.Available -> _state.value = s.copy(showPromptDialog = false)
            is UpdateUiState.ReadyToInstall -> {
                _state.value = s.copy(awaitingInstallPermission = false)
            }
            is UpdateUiState.Error -> {
                val info = s.info
                _state.value = if (info != null) {
                    UpdateUiState.Available(info = info, showPromptDialog = false)
                } else {
                    UpdateUiState.Idle
                }
            }
            else -> Unit
        }
    }

    fun reopenPromptIfAvailable() {
        val s = _state.value
        if (s is UpdateUiState.Available && !s.showPromptDialog) {
            _state.value = s.copy(showPromptDialog = true)
        }
    }

    fun markAwaitingInstallPermission(awaiting: Boolean) {
        val s = _state.value
        if (s is UpdateUiState.ReadyToInstall) {
            _state.value = s.copy(awaitingInstallPermission = awaiting)
        }
    }

    fun canRequestPackageInstalls(ctx: Context): Boolean =
        ctx.packageManager.canRequestPackageInstalls()

    fun buildUnknownSourcesSettingsIntent(ctx: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${ctx.packageName}")
        )

    fun buildInstallApkIntent(ctx: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            ctx,
            "${ctx.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun targetApkFileFor(info: AppUpdateInfo): File {
        val safeTag = info.tagName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(updatesDir, "LoopRec-$safeTag.apk")
    }

    private fun isExistingApkVerified(file: File, info: AppUpdateInfo): Boolean {
        if (!file.isFile || file.length() <= 4L) return false
        if (info.apkSizeBytes > 0L && file.length() != info.apkSizeBytes) return false

        return runCatching {
            val header = ByteArray(4)
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val headRead = input.read(header)
                if (!hasZipMagicBytes(header, headRead)) return false
                digest.update(header, 0, headRead)
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    if (r > 0) digest.update(buf, 0, r)
                }
            }
            val expectedSha = info.expectedSha256Hex?.trim()?.lowercase(Locale.US)
            expectedSha.isNullOrEmpty() || digest.digest().toHexLower() == expectedSha
        }.getOrDefault(false)
    }

    internal fun cleanupStaleCachedApks() {
        val files = updatesDir.listFiles() ?: return
        for (f in files) {
            if (f.name.endsWith(".part")) {
                f.delete()
                continue
            }
            if (f.name.startsWith("LoopRec-") && f.name.endsWith(".apk")) {
                val tag = f.name.removePrefix("LoopRec-").removeSuffix(".apk")
                if (!AppVersionComparator.isRemoteNewer(currentVersionName, tag)) {
                    f.delete()
                }
            }
        }
    }

    companion object {
        const val GITHUB_OWNER = "basilyok"
        const val GITHUB_REPO = "looprec"
        const val DEFAULT_LATEST_RELEASE_URL =
            "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
        const val UPDATES_CACHE_SUBDIR = "apk_updates"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        internal fun parseReleaseToUpdateInfo(
            rawJson: String,
            currentVersion: String,
            json: Json = Json { ignoreUnknownKeys = true }
        ): AppUpdateInfo? {
            val dto = json.decodeFromString<GitHubReleaseDto>(rawJson)
            if (dto.draft || dto.prerelease) return null
            val tag = dto.tagName.trim()
            if (tag.isEmpty() || !AppVersionComparator.isRemoteNewer(currentVersion, tag)) {
                return null
            }

            val apkAsset = dto.assets.firstOrNull { asset ->
                asset.browserDownloadUrl.isNotBlank() &&
                    (asset.name.endsWith(".apk", ignoreCase = true) ||
                        asset.contentType.equals(APK_MIME_TYPE, ignoreCase = true))
            } ?: return null

            val sha256 = apkAsset.digest
                ?.trim()
                ?.takeIf { it.startsWith("sha256:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                ?.lowercase(Locale.US)
                ?.takeIf { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }

            return AppUpdateInfo(
                tagName = tag,
                versionName = AppVersionComparator.normalizeVersion(tag),
                title = dto.name.trim().ifEmpty { "LoopRec $tag" },
                releaseNotes = cleanReleaseNotes(dto.body),
                htmlUrl = dto.htmlUrl.trim(),
                apkAssetName = apkAsset.name.ifBlank { "LoopRec-$tag.apk" },
                apkDownloadUrl = apkAsset.browserDownloadUrl.trim(),
                apkSizeBytes = apkAsset.size.coerceAtLeast(0L),
                expectedSha256Hex = sha256
            )
        }

        internal fun cleanReleaseNotes(rawBody: String): String {
            return rawBody
                .lineSequence()
                .map { line ->
                    line.trimEnd()
                        .replace(Regex("^#{1,4}\\s+"), "")
                        .replace("**", "")
                        .replace("`", "")
                }
                .joinToString("\n")
                .trim()
        }

        private fun hasZipMagicBytes(bytes: ByteArray, count: Int): Boolean =
            count >= 4 &&
                bytes[0] == 0x50.toByte() &&
                bytes[1] == 0x4B.toByte() &&
                bytes[2] == 0x03.toByte() &&
                bytes[3] == 0x04.toByte()

        private fun ByteArray.toHexLower(): String {
            val chars = CharArray(size * 2)
            val hex = "0123456789abcdef"
            for (i in indices) {
                val v = this[i].toInt() and 0xFF
                chars[i * 2] = hex[v ushr 4]
                chars[i * 2 + 1] = hex[v and 0x0F]
            }
            return String(chars)
        }

        private fun safeElapsedRealtime(): Long = runCatching {
            SystemClock.elapsedRealtime()
        }.getOrElse { 0L }.let { value ->
            if (value == 0L) System.currentTimeMillis() else value
        }
    }
}
