package com.kefanlee.hongguoqingtiao

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

internal object GitHubReleases {
    private const val OWNER = "kefanlee"
    private const val REPO_NAME = "LiteLeap"
    private const val REPO = "$OWNER/$REPO_NAME"
    const val REPO_URL = "https://github.com/$REPO"
    const val ISSUES_URL = "$REPO_URL/issues/new"
    const val FEEDBACK_EMAIL = "3505533435@qq.com"
    const val PAGE = "$REPO_URL/releases"
    const val APK_PATH = "update/release.apk"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val CDN_BASE = "https://fastly.jsdelivr.net/gh/$REPO@main"
    private val DOWNLOAD_MIRRORS = listOf(
        "https://gh-proxy.org/",
        "https://hk.gh-proxy.org/",
        "https://gh-proxy.com/"
    )
    private const val MAX_SIZE = 128L * 1024 * 1024

    data class Release(val version: String, val notes: String, val url: String, val size: Long, val digest: String?)

    /** Compare numeric release versions and the project's numbered development builds. */
    fun isNewer(a: String, b: String): Boolean {
        val pattern = Regex("""v?([0-9]+(?:[.][0-9]+)*)(?:-dev[.]([0-9]+))?""")
        fun parse(raw: String): List<Int>? {
            val match = pattern.matchEntire(raw.trim()) ?: return null
            val numbers = match.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
            val dev = match.groups[2]?.value?.let { it.toIntOrNull() ?: return null }
            return numbers + (dev ?: Int.MAX_VALUE)
        }
        val remote = parse(a) ?: return false
        val local = parse(b) ?: return false
        for (index in 0 until maxOf(remote.lastIndex, local.lastIndex)) {
            val x = if (index < remote.lastIndex) remote[index] else 0
            val y = if (index < local.lastIndex) local[index] else 0
            if (x != y) return x > y
        }
        return remote.last() > local.last()
    }

    fun parse(body: String): Release {
        val data = JSONObject(body)
        require(!data.getBoolean("draft") && !data.getBoolean("prerelease"))
        val tag = data.getString("tag_name")
        require(Regex("""v?[0-9]+[.][0-9]+[.][0-9]+""").matches(tag))
        val version = tag.removePrefix("v")
        val assets = data.getJSONArray("assets")
        val apks = (0 until assets.length()).map { assets.getJSONObject(it) }
            .filter { it.optString("state") == "uploaded" && it.optString("name").endsWith(".apk") }
        val asset = apks.singleOrNull { it.getString("name") == "$REPO_NAME-$version.apk" }
            ?: apks.single()
        val name = asset.getString("name")
        require(Regex("""[a-zA-Z0-9_-][a-zA-Z0-9._-]*[.]apk""").matches(name))
        val url = asset.getString("browser_download_url")
        // 允许同一作者账号下仓库/安装包改名后的官方重定向，下载后仍严格校验原始包名与签名证书。
        val urlPattern = Regex(
            """^https://github\.com/$OWNER/[A-Za-z0-9._-]+/releases/download/${Regex.escape(tag)}/${Regex.escape(name)}$"""
        )
        require(urlPattern.matches(url))
        val size = asset.getLong("size")
        require(size in 1..MAX_SIZE)
        val digest = if (asset.isNull("digest")) null else asset.getString("digest")
        require(digest == null || Regex("sha256:[a-f0-9]{64}").matches(digest))
        val notes = if (data.isNull("body")) "" else data.getString("body").trim().take(1200)
        return Release(version, notes, url, size, digest?.removePrefix("sha256:"))
    }

    private suspend fun <T> request(url: String, block: suspend (HttpURLConnection) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10000
            connection.readTimeout = 30000
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "LiteLeap/${BuildConfig.VERSION_NAME}")
            return block(connection)
        } finally {
            connection.disconnect()
        }
    }

    suspend fun latest(): Release? {
        // 1. 优先官方 GitHub Releases API
        runCatching { latestFromApi() }.onSuccess { return it }
        // 2. 绕过 API 60次/小时限流：读取 releases/latest 重定向标签
        runCatching { latestFromRedirect() }.getOrNull()?.let { return it }
        // 3. 国内直连兜底：经 jsDelivr CDN 读取 main 分支最新版本号与发布说明
        return latestFromCdn()
    }

    private suspend fun latestFromApi(): Release? = request(API) { connection ->
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        if (connection.responseCode == 404) return@request null
        check(connection.responseCode == 200)
        connection.inputStream.bufferedReader().use { parse(it.readText()) }
    }

    private suspend fun latestFromRedirect(): Release? {
        var currentUrl = "$PAGE/latest"
        repeat(3) {
            val location = request(currentUrl) { connection ->
                connection.instanceFollowRedirects = false
                connection.getHeaderField("Location")
            } ?: return null
            val match = Regex("""^https://github\.com/$OWNER/([A-Za-z0-9._-]+)/releases/tag/(v[0-9]+[.][0-9]+[.][0-9]+)$""")
                .matchEntire(location)
            if (match != null) {
                return buildFallbackRelease(match.groupValues[2], match.groupValues[1])
            }
            if (!location.startsWith("https://github.com/$OWNER/")) return null
            currentUrl = location
        }
        return null
    }

    private suspend fun latestFromCdn(): Release? = request("$CDN_BASE/app/build.gradle.kts") { connection ->
        check(connection.responseCode == 200)
        val gradle = connection.inputStream.bufferedReader().use { it.readText() }
        val version = Regex("""versionName\s*=\s*"([0-9]+[.][0-9]+[.][0-9]+)"""").find(gradle)?.groupValues?.get(1)
            ?: return@request null
        buildFallbackRelease("v$version", REPO_NAME)
    }

    private suspend fun buildFallbackRelease(tag: String, repoName: String): Release {
        val version = tag.removePrefix("v")
        val cdn = "https://fastly.jsdelivr.net/gh/$OWNER/$repoName@main"
        val notes = runCatching {
            request("$cdn/docs/releases/$tag.md") { c ->
                if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText().trim().take(1200) }
                else ""
            }
        }.getOrDefault("")
        val url = "https://github.com/$OWNER/$repoName/releases/download/$tag/$repoName-$version.apk"
        return Release(version, notes, url, size = -1L, digest = null)
    }

    suspend fun download(
        ctx: Context,
        release: Release,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): File {
        val directory = File(ctx.cacheDir, "update").apply { mkdirs() }
        val candidates = listOf(release.url) + DOWNLOAD_MIRRORS.map { it + release.url }
        var lastError: Exception? = null
        for (targetUrl in candidates) {
            val temp = File.createTempFile("qingtiao-", ".apk", directory)
            try {
                request(targetUrl) { connection ->
                    check(connection.responseCode == 200 && connection.url.protocol == "https")
                    val knownSize = if (release.size > 0) release.size else connection.contentLengthLong
                    connection.inputStream.use { copyChecked(it, temp, release, onProgress, knownSize) }
                }
                currentCoroutineContext().ensureActive()
                verifyApk(ctx, temp, release.version)
                val destination = File(ctx.cacheDir, APK_PATH)
                destination.delete()
                check(temp.renameTo(destination))
                return destination
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            } finally {
                temp.delete()
            }
        }
        throw lastError ?: IllegalStateException("Download failed")
    }

    internal suspend fun copyChecked(
        input: InputStream,
        temp: File,
        release: Release,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        expectedSize: Long = release.size
    ) {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        var lastNotify = 0L
        val limit = if (release.size > 0) release.size else MAX_SIZE
        temp.outputStream().use { out ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                check(total <= limit)
                hash.update(buffer, 0, count)
                out.write(buffer, 0, count)
                val now = System.nanoTime()
                if ((expectedSize > 0 && total == expectedSize) || now - lastNotify >= 80_000_000L) {
                    lastNotify = now
                    onProgress(total, expectedSize)
                }
            }
        }
        check(total > 0)
        if (release.size > 0) check(total == release.size)
        release.digest?.let { expected ->
            check(hash.digest().joinToString("") { "%02x".format(it) } == expected)
        }
    }

    @Suppress("DEPRECATION") // GET_SIGNATURES also supports devices before API 28.
    private fun verifyApk(ctx: Context, file: File, version: String) {
        val pm = ctx.packageManager
        val current = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES)
        val apk = checkNotNull(pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES))
        verifyIdentity(current, apk, version)
    }

    @Suppress("DEPRECATION")
    internal fun verifyIdentity(current: PackageInfo, apk: PackageInfo, version: String) {
        check(apk.packageName == current.packageName && apk.versionName == version)
        check(PackageInfoCompat.getLongVersionCode(apk) > PackageInfoCompat.getLongVersionCode(current))
        val installed = current.signatures?.toSet().orEmpty()
        check(installed.isNotEmpty() && installed == apk.signatures?.toSet())
    }
}
