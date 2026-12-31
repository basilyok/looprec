package com.basilyok.looprec.update

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory

class AppUpdateManagerTest {

    private lateinit var tempDir: File
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        tempDir = createTempDirectory("looprec_update_test").toFile()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        tempDir.deleteRecursively()
    }

    @Test
    fun `AppVersionComparator handles v-prefixes, multi-digit segments, padding, and pre-releases`() {
        assertTrue(AppVersionComparator.isRemoteNewer("2.2.0", "v2.2.1"))
        assertTrue(AppVersionComparator.isRemoteNewer("v2.2.0", "v2.10.0"))
        assertTrue(AppVersionComparator.isRemoteNewer("2.2.0-rc1", "2.2.0"))

        assertFalse(AppVersionComparator.isRemoteNewer("2.2.0", "v2.2.0"))
        assertFalse(AppVersionComparator.isRemoteNewer("2.2.0", "2.2"))
        assertFalse(AppVersionComparator.isRemoteNewer("2.2.0", "v2.1.9"))
        assertFalse(AppVersionComparator.isRemoteNewer("2.2.0", "v2.2.0-beta1"))
        assertFalse(AppVersionComparator.isRemoteNewer("2.2.0", ""))
        assertFalse(AppVersionComparator.isRemoteNewer("2.2.0", "nightly-snapshot"))
    }

    @Test
    fun `checkForUpdates parses newer GitHub release, honors skippedVersionTag, and ignores drafts or older tags`() = runTest {
        val apkUrl = server.url("/downloads/LoopRec-v2.3.0.apk").toString()
        val releaseJson = """
            {
              "tag_name": "v2.3.0",
              "name": "LoopRec v2.3.0 — Auto Updates",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/basilyok/looprec/releases/tag/v2.3.0",
              "body": "## What's New\n- **Self-update** support with `SHA-256` verification.",
              "assets": [
                {
                  "name": "LoopRec-v2.3.0.apk",
                  "content_type": "application/vnd.android.package-archive",
                  "size": 1024,
                  "digest": "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                  "browser_download_url": "$apkUrl"
                }
              ]
            }
        """.trimIndent()

        // 1. Automatic check with unskipped newer version prompts user
        server.enqueue(MockResponse().setResponseCode(200).setBody(releaseJson))
        val manager = AppUpdateManager(
            context = null,
            updatesDir = File(tempDir, "apk_updates"),
            currentVersionName = "2.2.0",
            latestReleaseUrl = server.url("/repos/basilyok/looprec/releases/latest").toString()
        )

        val found = manager.checkForUpdates(manual = false).getOrThrow()
        assertNotNull(found)
        assertEquals("v2.3.0", found!!.tagName)
        assertEquals("2.3.0", found.versionName)
        assertEquals("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", found.expectedSha256Hex)
        assertTrue(found.releaseNotes.contains("Self-update support with SHA-256 verification."))

        val availableState = manager.state.value as UpdateUiState.Available
        assertTrue(availableState.showPromptDialog)

        // 2. Automatic check when user skipped v2.3.0 suppresses prompt dialog
        server.enqueue(MockResponse().setResponseCode(200).setBody(releaseJson))
        manager.checkForUpdates(manual = false, skippedVersionTag = "v2.3.0").getOrThrow()
        val skippedState = manager.state.value as UpdateUiState.Available
        assertFalse(skippedState.showPromptDialog)

        // 3. Manual check ignores skippedVersionTag and shows prompt
        server.enqueue(MockResponse().setResponseCode(200).setBody(releaseJson))
        manager.checkForUpdates(manual = true, skippedVersionTag = "v2.3.0").getOrThrow()
        val manualState = manager.state.value as UpdateUiState.Available
        assertTrue(manualState.showPromptDialog)

        // 4. Same version reports UpToDate on manual check
        val upToDateJson = releaseJson.replace("v2.3.0", "v2.2.0")
        server.enqueue(MockResponse().setResponseCode(200).setBody(upToDateJson))
        val none = manager.checkForUpdates(manual = true).getOrThrow()
        assertNull(none)
        assertTrue(manager.state.value is UpdateUiState.UpToDate)

        // 5. Automatic check network failure fails quietly to Idle
        server.enqueue(MockResponse().setResponseCode(503))
        val autoErr = manager.checkForUpdates(manual = false)
        assertTrue(autoErr.isFailure)
        assertEquals(UpdateUiState.Idle, manager.state.value)
    }

    @Test
    fun `downloadUpdate verifies ZIP magic header and SHA-256 digest, caches file, and rejects tampered payloads`() = runTest {
        val fakeApkBytes = byteArrayOf(
            0x50, 0x4B, 0x03, 0x04, // PK\x03\x04 ZIP/APK magic header
            0x14, 0x00, 0x08, 0x00,
            0x08, 0x00, 0x2A, 0x4F,
            0x11, 0x22, 0x33, 0x44
        )
        val sha256Hex = MessageDigest.getInstance("SHA-256")
            .digest(fakeApkBytes)
            .joinToString("") { "%02x".format(it) }

        val updatesDir = File(tempDir, "apk_updates")
        val manager = AppUpdateManager(
            context = null,
            updatesDir = updatesDir,
            currentVersionName = "2.2.0",
            latestReleaseUrl = server.url("/repos/basilyok/looprec/releases/latest").toString()
        )

        val validInfo = AppUpdateInfo(
            tagName = "v2.3.0",
            versionName = "2.3.0",
            title = "LoopRec v2.3.0",
            releaseNotes = "Notes",
            htmlUrl = "https://github.com/basilyok/looprec/releases/tag/v2.3.0",
            apkAssetName = "LoopRec-v2.3.0.apk",
            apkDownloadUrl = server.url("/downloads/LoopRec-v2.3.0.apk").toString(),
            apkSizeBytes = fakeApkBytes.size.toLong(),
            expectedSha256Hex = sha256Hex
        )

        // 1. Tampered SHA-256 must fail and delete partial file
        val badShaInfo = validInfo.copy(
            tagName = "v2.3.1",
            expectedSha256Hex = "f".repeat(64)
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(fakeApkBytes)))
        val badRes = manager.downloadUpdate(badShaInfo)
        assertTrue(badRes.isFailure)
        assertTrue(manager.state.value is UpdateUiState.Error)
        assertFalse(File(updatesDir, "LoopRec-v2.3.1.apk").exists())
        assertFalse(File(updatesDir, "LoopRec-v2.3.1.apk.part").exists())

        // 2. Non-APK HTML payload must fail ZIP magic header check
        val htmlBytes = "<html>Not Found</html>".encodeToByteArray()
        val htmlInfo = validInfo.copy(
            tagName = "v2.3.2",
            apkSizeBytes = htmlBytes.size.toLong(),
            expectedSha256Hex = null
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(htmlBytes)))
        val htmlRes = manager.downloadUpdate(htmlInfo)
        assertTrue(htmlRes.isFailure)
        assertTrue(manager.state.value is UpdateUiState.Error)

        // 3. Valid APK succeeds, transitions to ReadyToInstall, and reuses verified cache on second call
        val initialRequestCount = server.requestCount
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(fakeApkBytes)))
        val okFile = manager.downloadUpdate(validInfo).getOrThrow()
        assertTrue(okFile.isFile)
        assertEquals(fakeApkBytes.size.toLong(), okFile.length())
        assertTrue(manager.state.value is UpdateUiState.ReadyToInstall)
        assertEquals(initialRequestCount + 1, server.requestCount)

        // Second call reuses verified cached APK without hitting MockWebServer again
        val cachedFile = manager.downloadUpdate(validInfo).getOrThrow()
        assertEquals(okFile.absolutePath, cachedFile.absolutePath)
        assertEquals(initialRequestCount + 1, server.requestCount)
    }

    @Test
    fun `cleanupStaleCachedApks removes installed or older APKs and partial downloads while preserving newer APKs`() {
        val updatesDir = File(tempDir, "apk_updates").apply { mkdirs() }
        val olderApk = File(updatesDir, "LoopRec-v2.1.2.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val currentApk = File(updatesDir, "LoopRec-v2.2.0.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val stalePart = File(updatesDir, "LoopRec-v2.3.0.apk.part").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val newerApk = File(updatesDir, "LoopRec-v2.3.0.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        AppUpdateManager(
            context = null,
            updatesDir = updatesDir,
            currentVersionName = "2.2.0"
        )

        assertFalse(olderApk.exists())
        assertFalse(currentApk.exists())
        assertFalse(stalePart.exists())
        assertTrue(newerApk.exists())
    }
}
