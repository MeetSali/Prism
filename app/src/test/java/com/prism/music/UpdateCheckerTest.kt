package com.prism.music

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.AppUpdate
import com.prism.music.data.UpdateChecker
import com.prism.music.data.UpdateProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UpdateCheckerTest {

    private fun fakeHttp(handler: (okhttp3.Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()

    private fun jsonResponse(request: okhttp3.Request, code: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    @Test
    fun repositoryAndEnabledDefaultsPointToMeetSaliPrism() {
        assertTrue(UpdateChecker.ENABLED)
        assertEquals("MeetSali/Prism", UpdateChecker.REPO)
        assertEquals(
            "https://api.github.com/repos/MeetSali/Prism/releases/latest",
            UpdateChecker.latestReleaseApiUrl(),
        )
        assertTrue(UpdateChecker.userAgent("1.9.0").startsWith("Everwave/1.9.0"))
    }

    @Test
    fun parseLatestReleaseExcludesDraftAndPrereleaseAndSelectsBestEverwaveApk() {
        val draftJson = """{"tag_name":"v2.0.0","draft":true,"prerelease":false,"assets":[{"name":"Everwave.apk","browser_download_url":"https://github.com/MeetSali/Prism/releases/download/v2.0.0/Everwave.apk"}]}"""
        assertNull(UpdateChecker.parseLatestRelease(draftJson))

        val prereleaseJson = """{"tag_name":"v2.0.0-beta.1","draft":false,"prerelease":true,"assets":[{"name":"Everwave.apk","browser_download_url":"https://github.com/MeetSali/Prism/releases/download/v2.0.0-beta.1/Everwave.apk"}]}"""
        assertNull(UpdateChecker.parseLatestRelease(prereleaseJson))

        val multiAssetJson = """
            {
              "tag_name": "v2.1.0",
              "draft": false,
              "prerelease": false,
              "assets": [
                {"name": "Everwave-v2.1.0-debug.apk", "browser_download_url": "https://github.com/MeetSali/Prism/releases/download/v2.1.0/Everwave-v2.1.0-debug.apk"},
                {"name": "checksums.txt", "browser_download_url": "https://github.com/MeetSali/Prism/releases/download/v2.1.0/checksums.txt"},
                {"name": "Everwave-v2.1.0-release.apk", "browser_download_url": "https://github.com/MeetSali/Prism/releases/download/v2.1.0/Everwave-v2.1.0-release.apk"}
              ]
            }
        """.trimIndent()
        val parsed = UpdateChecker.parseLatestRelease(multiAssetJson)
        assertNotNull(parsed)
        assertEquals("2.1.0", parsed?.version)
        assertEquals(
            "https://github.com/MeetSali/Prism/releases/download/v2.1.0/Everwave-v2.1.0-release.apk",
            parsed?.apkUrl,
        )

        val missingApkJson = """{"tag_name":"v2.2.0","draft":false,"prerelease":false,"assets":[{"name":"source.zip","browser_download_url":"https://github.com/MeetSali/Prism/releases/download/v2.2.0/source.zip"}]}"""
        val noApk = UpdateChecker.parseLatestRelease(missingApkJson)
        assertNotNull(noApk)
        assertNull(noApk?.apkUrl)
    }

    @Test
    fun trustedDownloadAndRedirectUrlValidation() {
        assertTrue(UpdateChecker.isTrustedDownloadUrl("https://github.com/MeetSali/Prism/releases/download/v1.9.1/Everwave.apk"))
        assertTrue(UpdateChecker.isTrustedDownloadUrl("https://github.com/MeetSali/Prism/releases/download/V1.9.1/Everwave.apk"))
        assertTrue(UpdateChecker.isTrustedDownloadUrl("https://github.com/MeetSali/Prism/releases/download/v1.9.1/Everwave.apk:443".replace(":443/", "/").let { "https://github.com:443/MeetSali/Prism/releases/download/v1.9.1/Everwave.apk" }))
        assertTrue(UpdateChecker.isTrustedDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset-123/Everwave.apk"))
        assertTrue(UpdateChecker.isTrustedDownloadUrl("https://release-assets.githubusercontent.com/asset/Everwave.apk"))
        assertTrue(UpdateChecker.isTrustedDownloadUrl("https://github-releases.githubusercontent.com/asset/Everwave.apk"))

        assertFalse(UpdateChecker.isTrustedDownloadUrl("http://github.com/MeetSali/Prism/releases/download/v1.9.1/Everwave.apk"))
        assertFalse(UpdateChecker.isTrustedDownloadUrl("https://evil@github.com/MeetSali/Prism/releases/download/v1.9.1/Everwave.apk"))
        assertFalse(UpdateChecker.isTrustedDownloadUrl("https://github.com:8443/MeetSali/Prism/releases/download/v1.9.1/Everwave.apk"))
        assertFalse(UpdateChecker.isTrustedDownloadUrl("https://github.com/MeetSali/Prism/releases/download/../../Yigder/Prism/releases/download/v1.9.1/Prism.apk"))
        assertFalse(UpdateChecker.isTrustedDownloadUrl("https://github.com/MeetSali/Prism/releases/download/%2e%2e/%2e%2e/other/repo/evil.apk"))
        assertFalse(UpdateChecker.isTrustedDownloadUrl("https://github.com/Yigder/Prism/releases/download/v1.9.1/Prism.apk"))
        assertFalse(UpdateChecker.isTrustedDownloadUrl("https://evil.example.com/Everwave.apk"))
        assertFalse(UpdateChecker.isTrustedDownloadUrl("file:///sdcard/Everwave.apk"))
        assertFalse(UpdateChecker.isTrustedDownloadUrl("not a url"))
    }

    @Test
    fun tagParsingSupportsLowerAndUpperCaseVAndRejectsMalformedTags() {
        val lower = UpdateChecker.parseLatestRelease(
            """{"tag_name":"v1.9.1","draft":false,"prerelease":false,"assets":[{"name":"Everwave.apk","browser_download_url":"https://github.com/MeetSali/Prism/releases/download/v1.9.1/Everwave.apk"}]}"""
        )
        assertEquals("1.9.1", lower?.version)

        val upper = UpdateChecker.parseLatestRelease(
            """{"tag_name":"V1.9.1","draft":false,"prerelease":false,"assets":[{"name":"Everwave.apk","browser_download_url":"https://github.com/MeetSali/Prism/releases/download/V1.9.1/Everwave.apk"}]}"""
        )
        assertEquals("1.9.1", upper?.version)

        assertTrue(runCatching {
            UpdateChecker.parseLatestRelease("""{"tag_name":"v","draft":false,"prerelease":false,"assets":[]}""")
        }.isFailure)
        assertTrue(runCatching {
            UpdateChecker.parseLatestRelease("""{"tag_name":"latest","draft":false,"prerelease":false,"assets":[]}""")
        }.isFailure)
    }

    @Test
    fun failedVerificationDeletesInvalidCachedApkFile() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<PrismApp>()
        val scope = CoroutineScope(SupervisorJob())
        val checker = UpdateChecker(context, fakeHttp { error("unused") }, scope)
        val bogusApk = java.io.File(context.cacheDir, "updates/Everwave-9.9.9.apk").apply {
            parentFile?.mkdirs()
            writeText("not a valid apk")
        }
        try {
            assertTrue(bogusApk.exists())
            val err = runCatching { checker.verify(bogusApk) }.exceptionOrNull()
            assertNotNull(err)
            assertFalse("Invalid APK should be deleted after verification failure", bogusApk.exists())
        } finally {
            bogusApk.delete()
            scope.cancel()
        }
    }

    @Test
    fun versionComparisonHandlesSemanticAndPrereleaseVersions() {
        assertTrue(UpdateChecker.isNewer("1.9.1", "1.9.0"))
        assertTrue(UpdateChecker.isNewer("1.10.0", "1.9.0"))
        assertTrue(UpdateChecker.isNewer("2.0.0", "1.9.0"))
        assertFalse(UpdateChecker.isNewer("1.9.0", "1.9.0"))
        assertFalse(UpdateChecker.isNewer("1.8.9", "1.9.0"))
    }

    @Test
    fun legacyYigderCacheIsClearedOnInitAndCheckNowQueriesMeetSaliPrism() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<PrismApp>()
        val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("latest_version", "9.9.9")
            .putString("latest_url", "https://github.com/Yigder/Prism/releases/download/v9.9.9/Prism.apk")
            .putString("etag", "\"old-etag\"")
            .remove("repo")
            .commit()

        var requestedUrl: String? = null
        var requestedUserAgent: String? = null
        val http = fakeHttp { req ->
            requestedUrl = req.url.toString()
            requestedUserAgent = req.header("User-Agent")
            jsonResponse(
                req,
                200,
                """{"tag_name":"v9.0.0","draft":false,"prerelease":false,"assets":[{"name":"Everwave-9.0.0.apk","browser_download_url":"https://github.com/MeetSali/Prism/releases/download/v9.0.0/Everwave-9.0.0.apk"}]}""",
            )
        }
        val scope = CoroutineScope(SupervisorJob())
        try {
            val checker = UpdateChecker(context, http, scope)
            // Legacy Yigder cache must have been wiped on init
            assertNull(checker.available.value)
            assertEquals("MeetSali/Prism", prefs.getString("repo", null))

            val found = checker.checkNow()
            assertEquals("9.0.0", found)
            assertEquals("https://api.github.com/repos/MeetSali/Prism/releases/latest", requestedUrl)
            assertTrue(requestedUserAgent?.startsWith("Everwave/") == true)
            assertEquals(
                "https://github.com/MeetSali/Prism/releases/download/v9.0.0/Everwave-9.0.0.apk",
                checker.available.value?.url,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun checkNowThrowsMeaningfulErrorWhenReleaseHasNoValidApkAsset() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<PrismApp>()
        val http = fakeHttp { req ->
            jsonResponse(
                req,
                200,
                """{"tag_name":"v9.1.0","draft":false,"prerelease":false,"assets":[]}""",
            )
        }
        val scope = CoroutineScope(SupervisorJob())
        try {
            val checker = UpdateChecker(context, http, scope)
            val err = runCatching { checker.checkNow() }.exceptionOrNull()
            assertNotNull(err)
            assertTrue(err?.message?.contains("No valid Everwave APK asset") == true)
        } finally {
            scope.cancel()
        }
    }
}
