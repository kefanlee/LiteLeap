package com.kefanlee.hongguoqingtiao

import android.content.pm.PackageInfo
import android.content.pm.Signature
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GitHubReleasesTest {
    @get:Rule val temporary = TemporaryFolder()
    private val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val url = "${GitHubReleases.PAGE}/download/v1.0.1/LiteLeap-1.0.1.apk"
    private val body = """
        {"tag_name":"v1.0.1","draft":false,"prerelease":false,"body":"更新说明","assets":[
            {"name":"LiteLeap-1.0.1.apk.sha256","state":"uploaded"},
            {"name":"LiteLeap-1.0.1.apk","state":"uploaded","size":3,
             "browser_download_url":"$url","digest":"sha256:$digest"}]}
    """.trimIndent()

    @Test fun developmentBuildsAdvanceNumericallyAndReleaseComesLast() {
        assertTrue(GitHubReleases.isNewer("v1.0.0-dev.10", "1.0.0-dev.2"))
        assertFalse(GitHubReleases.isNewer("1.0.0-dev.1", "1.0.0-dev.2"))
        assertTrue(GitHubReleases.isNewer("1.0.0", "1.0.0-dev.2"))
        assertFalse(GitHubReleases.isNewer("1.0.0-dev.2", "1.0"))
        assertFalse(GitHubReleases.isNewer("1.x.99", "1.0.0"))
    }

    @Test fun latestStableReleaseSelectsTheApk() {
        val release = GitHubReleases.parse(body)
        assertEquals("1.0.1", release.version)
        assertEquals("更新说明", release.notes)
        assertEquals(url, release.url)
        assertTrue(GitHubReleases.isNewer(release.version, "1.0.0"))
        assertTrue(GitHubReleases.isNewer("1.10.0", "1.9.4"))
        assertFalse(GitHubReleases.isNewer("v1.0.0", "1.0.0"))
        assertFalse(GitHubReleases.isNewer("1.0.0", "1.0.1"))
    }

    @Test fun draftsPrereleasesMissingAssetsAndForeignUrlsAreRejected() {
        listOf(
            body.replaceFirst("false", "true"),
            body.replace("prerelease\":false", "prerelease\":true"),
            body.replace("uploaded", "new"),
            body.replace(url, "https://example.org/other.apk"),
            body.replace(url, "https://github.com/otheruser/LiteLeap/releases/download/v1.0.1/LiteLeap-1.0.1.apk"),
            body.replace(url, url.replace("v1.0.1", "v1.0.2")),
            body.replace(digest, "invalid")
        ).forEach { json ->
            assertThrows(Exception::class.java) { GitHubReleases.parse(json) }
        }
        // Renaming the repo or APK under the same owner must still pass parse (signature check runs after download)
        val renamedUrl = "https://github.com/kefanlee/FutureApp/releases/download/v1.0.1/FutureApp-1.0.1.apk"
        val renamedBody = body
            .replace("LiteLeap-1.0.1.apk", "FutureApp-1.0.1.apk")
            .replace(url.replace("LiteLeap-1.0.1.apk", "FutureApp-1.0.1.apk"), renamedUrl)
        assertEquals(renamedUrl, GitHubReleases.parse(renamedBody).url)
    }

    @Test fun incompleteOversizedOrCorruptDownloadsCannotPass() {
        val file = temporary.newFile()
        val release = GitHubReleases.parse(body)
        fun copy(text: String) = runBlocking {
            GitHubReleases.copyChecked(text.byteInputStream(), file, release)
        }
        for (invalid in listOf("ab", "abcd", "abd")) {
            assertThrows(IllegalStateException::class.java) { copy(invalid) }
        }
        copy("abc")
        assertEquals("abc", file.readText())
    }

    @Test @Suppress("DEPRECATION")
    fun requiresSamePackageSameSignerAndHigherVersionCode() {
        fun info(code: Int) = PackageInfo().apply {
            packageName = BuildConfig.APPLICATION_ID
            versionCode = code
            versionName = "1.0.1"
            signatures = arrayOf(Signature(byteArrayOf(1, 2)))
        }
        val current = info(1)
        GitHubReleases.verifyIdentity(current, info(2), "1.0.1")
        listOf(info(1), info(0), info(2).apply { packageName = "org.example.other" },
            info(2).apply { versionName = "1.0.2" }, info(2).apply { signatures = null },
            info(2).apply { signatures = arrayOf(Signature(byteArrayOf(3))) }
        ).forEach { invalid ->
            assertThrows(IllegalStateException::class.java) {
                GitHubReleases.verifyIdentity(current, invalid, "1.0.1")
            }
        }
    }

    @Test fun releaseNotesMarkdownRendersCleanlyWithoutRawSyntax() {
        val raw = """
            ## 轻跃 · LiteLeap v1.0.27

            ### 修复与优化
            - **支持离线缓存**：移除断网限制，识别 `ImageView` 图标。
            - 详情见 [发布说明](https://example.com)
        """.trimIndent()
        val rendered = UpdateChecker.formatReleaseNotes(raw, "1.0.27").toString()
        assertFalse(rendered.contains("##"))
        assertFalse(rendered.contains("**"))
        assertFalse(rendered.contains("`"))
        assertFalse(rendered.contains("https://example.com"))
        assertFalse(rendered.contains("轻跃 · LiteLeap v1.0.27"))
        assertTrue(rendered.contains("修复与优化"))
        assertTrue(rendered.contains("• 支持离线缓存：移除断网限制，识别 ImageView 图标。"))
        assertTrue(rendered.contains("• 详情见 发布说明"))
    }
}
