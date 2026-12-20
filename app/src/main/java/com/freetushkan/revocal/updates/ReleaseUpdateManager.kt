package com.freetushkan.revocal.updates

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import android.os.SystemClock
import java.net.URLEncoder
import com.freetushkan.revocal.util.AppLogger

data class ReleaseUpdate(
    val version: String,
    val downloadUrl: String,
    val publishedAt: String,
    val sizeBytes: Long,
    val cacheKey: String = "",
)

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long = 0L,
    val etaSeconds: Long = -1L,
)

object ReleaseUpdateManager {
    // Resolve the current stable release via github.com, not api.github.com (REST API IP quota).
    private const val LATEST_RELEASE_URL =
        "https://github.com/freetushkan/ReVocal/releases/latest"
    private const val RELEASE_DOWNLOAD_BASE =
        "https://github.com/freetushkan/ReVocal/releases/download"
    private const val MAX_APK_SIZE_BYTES = 200L * 1024L * 1024L
    private const val MAX_ERROR_BODY_CHARS = 4_000
    // Temporary switch: set false to require a strictly newer release again.
    private const val ALLOW_SAME_VERSION = false

    private data class RemoteApkMetadata(
        val sizeBytes: Long,
        val etag: String,
    )

    fun findNewerRelease(currentVersion: String): ReleaseUpdate? {
        AppLogger.i(
            "Updater",
            "Checking GitHub latest release page; installed=$currentVersion, allowSameVersion=$ALLOW_SAME_VERSION",
        )
        val latestConnection = (URL(LATEST_RELEASE_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = false
            setRequestProperty("Accept", "text/html")
            setRequestProperty("User-Agent", "ReVocal-Android/$currentVersion")
        }

        val releasePageUrl: String
        var releaseHtml: String? = null
        try {
            val status = latestConnection.responseCode
            if (status in 300..399) {
                val location = latestConnection.getHeaderField("Location")
                    ?: throw IllegalStateException("GitHub redirected the latest release request without a Location header.")
                releasePageUrl = URL(URL(LATEST_RELEASE_URL), location).toString()
            } else if (status in 200..299) {
                releasePageUrl = LATEST_RELEASE_URL
                releaseHtml = latestConnection.inputStream.bufferedReader().use { it.readText() }
            } else {
                throw IllegalStateException(
                    httpErrorDetails(latestConnection, "GitHub latest release lookup", LATEST_RELEASE_URL),
                )
            }
        } finally {
            latestConnection.disconnect()
        }

        val tagFromRedirect = extractTagFromReleaseUrl(releasePageUrl)
        val html = releaseHtml ?: fetchReleasePage(releasePageUrl)
        val tag = tagFromRedirect ?: extractTagFromHtml(html)
            ?: throw IllegalStateException("Could not identify the latest published GitHub release tag.")
        val version = URLDecoder.decode(tag, Charsets.UTF_8.name()).removePrefix("v").trim()
        if (version.isBlank()) {
            throw IllegalStateException("The latest GitHub release has an empty version tag.")
        }

        val comparison = compareVersions(version, currentVersion)
        if (comparison < 0 || (comparison == 0 && !ALLOW_SAME_VERSION)) {
            AppLogger.i("Updater", "Ignoring release $version against installed $currentVersion")
            return null
        }

        val fallbackTag = URLEncoder.encode(tag, Charsets.UTF_8.name()).replace("+", "%20")
        val fallbackVersion = URLEncoder.encode(version, Charsets.UTF_8.name()).replace("+", "%20")
        val assetFromPage = Regex(
            """href=["']([^"']*/releases/download/[^"']+\.apk(?:\?[^"']*)?)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.get(1)?.replace("&amp;", "&")
        val downloadUrl = when {
            !assetFromPage.isNullOrBlank() && assetFromPage.startsWith("http") -> assetFromPage
            !assetFromPage.isNullOrBlank() -> URL(URL(releasePageUrl), assetFromPage).toString()
            else -> "$RELEASE_DOWNLOAD_BASE/$fallbackTag/ReVocal-$fallbackVersion.apk"
        }
        val publishedAt = Regex(
            """<relative-time\b[^>]*datetime=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.get(1).orEmpty().ifBlank { "Unknown" }
        val remoteMetadata = queryApkMetadata(downloadUrl)

        return ReleaseUpdate(
            version = version,
            downloadUrl = downloadUrl,
            publishedAt = publishedAt,
            sizeBytes = remoteMetadata.sizeBytes,
            cacheKey = remoteMetadata.etag.ifBlank { publishedAt },
        ).also {
            AppLogger.i(
                "Updater",
                "Selected release tag=$tag version=${it.version}; apkSize=${it.sizeBytes} bytes; etag=${it.cacheKey}; url=${it.downloadUrl}",
            )
        }
    }

    private fun extractTagFromReleaseUrl(url: String): String? {
        if (!url.contains("/releases/tag/")) return null
        return url.substringAfter("/releases/tag/")
            .substringBefore('?')
            .substringBefore('#')
            .takeIf { it.isNotBlank() }
    }

    private fun extractTagFromHtml(html: String): String? {
        val canonicalUrl = Regex(
            """<meta\b[^>]*property=["']og:url["'][^>]*content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.get(1)
            ?: Regex(
                """<link\b[^>]*rel=["']canonical["'][^>]*href=["']([^"']+)["']""",
                RegexOption.IGNORE_CASE,
            ).find(html)?.groupValues?.get(1)
        if (!canonicalUrl.isNullOrBlank()) {
            extractTagFromReleaseUrl(canonicalUrl)?.let { return it }
        }
        val href = Regex(
            """href=["'](?:https://github\.com)?/freetushkan/ReVocal/releases/tag/([^"'?#]+)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.get(1)
        return href?.replace("&amp;", "&")
    }

    private fun fetchReleasePage(url: String): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "text/html")
            setRequestProperty("User-Agent", "ReVocal-Android")
        }
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException(
                    httpErrorDetails(connection, "GitHub release page lookup", url),
                )
            }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun queryApkMetadata(url: String): RemoteApkMetadata {
        val connection = runCatching {
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                requestMethod = "HEAD"
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "ReVocal-Android")
            }
        }.getOrNull() ?: return RemoteApkMetadata(0L, "")

        return try {
            val status = connection.responseCode
            val size = if (status in 200..299) connection.contentLengthLong.coerceAtLeast(0L) else 0L
            val etag = if (status in 200..299) connection.getHeaderField("ETag").orEmpty() else ""
            AppLogger.i("Updater", "APK metadata HEAD: HTTP $status; size=$size; etag=$etag")
            RemoteApkMetadata(size, etag)
        } catch (error: Exception) {
            AppLogger.w("Updater", "Could not read APK size metadata; progress will show bytes downloaded", error)
            RemoteApkMetadata(0L, "")
        } finally {
            connection.disconnect()
        }
    }

    fun downloadApk(
        context: Context,
        update: ReleaseUpdate,
        onProgress: (DownloadProgress) -> Unit = {},
    ): File {
        val directory = File(context.filesDir, "updates").apply { mkdirs() }
        val safeVersion = update.version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val safeCacheKey = update.cacheKey.ifBlank { update.publishedAt }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        // A stable filename lets a retry find the file even when GitHub's CDN changes its ETag.
        val destination = File(directory, "ReVocal-$safeVersion.apk")
        val metadataFile = File(directory, "ReVocal-$safeVersion.apk.meta")
        val temporary = File(directory, "ReVocal-$safeVersion.apk.part")

        fun reuseCachedFile(candidate: File, storedMetadata: File? = null): File? {
            if (!candidate.isFile || !isValidApk(context, candidate, update)) return null
            val storedKey = storedMetadata?.takeIf { it.isFile }?.let {
                runCatching { it.readText().trim() }.getOrDefault("")
            }.orEmpty()
            if (storedKey.isNotBlank() && update.cacheKey.isNotBlank() && storedKey != update.cacheKey) {
                AppLogger.i("Updater", "Cached APK metadata changed; downloading current release asset again")
                return null
            }
            if (candidate.absolutePath != destination.absolutePath) {
                candidate.copyTo(destination, overwrite = true)
            }
            if (update.cacheKey.isNotBlank()) {
                runCatching { metadataFile.writeText(update.cacheKey) }
                    .onFailure { AppLogger.w("Updater", "Could not write cached APK metadata", it) }
            }
            val total = update.sizeBytes.takeIf { it > 0L } ?: destination.length()
            AppLogger.i(
                "Updater",
                "Reusing verified cached APK for ${update.version}: ${destination.length()} bytes",
            )
            onProgress(
                DownloadProgress(
                    downloadedBytes = destination.length(),
                    totalBytes = total,
                    etaSeconds = 0L,
                ),
            )
            return destination
        }

        reuseCachedFile(destination, metadataFile)?.let { return it }

        // Migrate the keyed cache created by earlier builds. Search all matching
        // candidates because CDN ETags can differ between checks even for the same asset.
        val previouslyKeyedFiles = directory.listFiles { candidate ->
            candidate.isFile &&
                candidate.name.startsWith("ReVocal-$safeVersion-") &&
                candidate.name.endsWith(".apk")
        }.orEmpty().sortedByDescending { it.lastModified() }
        for (candidate in previouslyKeyedFiles) {
            reuseCachedFile(candidate)?.let { return it }
        }

        // Migrate the pre-persistent cache location used by the first updater implementation.
        val legacyCacheFile = File(context.cacheDir, "updates/ReVocal-$safeVersion.apk")
        reuseCachedFile(legacyCacheFile)?.let { return it }

        temporary.delete()
        AppLogger.i("Updater", "Downloading APK for ${update.version} from ${update.downloadUrl}")
        val connection = (URL(update.downloadUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.android.package-archive")
            setRequestProperty("User-Agent", "ReVocal-Android")
        }

        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException(
                    httpErrorDetails(connection, "APK download", update.downloadUrl),
                )
            }
            val responseLength = connection.contentLengthLong
            val expectedLength = responseLength.takeIf { it > 0L } ?: update.sizeBytes
            AppLogger.i(
                "Updater",
                "APK response HTTP ${connection.responseCode}; responseBytes=$responseLength; expectedBytes=$expectedLength",
            )
            if (expectedLength > MAX_APK_SIZE_BYTES) {
                throw IllegalStateException("The update APK is larger than expected.")
            }

            onProgress(DownloadProgress(0L, expectedLength))
            var downloadedBytes = 0L
            var lastSampleBytes = 0L
            var lastSampleAt = SystemClock.elapsedRealtime()
            var smoothedRateBytesPerSecond = 0f

            connection.inputStream.use { input ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        downloadedBytes += count

                        val now = SystemClock.elapsedRealtime()
                        val elapsedMs = now - lastSampleAt
                        val deltaBytes = downloadedBytes - lastSampleBytes
                        if (elapsedMs >= 250L && deltaBytes > 0L) {
                            val instantRate = deltaBytes * 1_000f / elapsedMs.toFloat()
                            smoothedRateBytesPerSecond = if (smoothedRateBytesPerSecond <= 0f) {
                                instantRate
                            } else {
                                smoothedRateBytesPerSecond * 0.78f + instantRate * 0.22f
                            }
                            lastSampleAt = now
                            lastSampleBytes = downloadedBytes

                            val etaSeconds = if (expectedLength > downloadedBytes &&
                                smoothedRateBytesPerSecond > 0f
                            ) {
                                ((expectedLength - downloadedBytes) / smoothedRateBytesPerSecond)
                                    .toLong().coerceAtLeast(0L)
                            } else {
                                -1L
                            }
                            onProgress(
                                DownloadProgress(
                                    downloadedBytes = downloadedBytes,
                                    totalBytes = expectedLength,
                                    bytesPerSecond = smoothedRateBytesPerSecond.toLong(),
                                    etaSeconds = etaSeconds,
                                ),
                            )
                        }
                    }
                    output.fd.sync()
                }
            }

            if (!temporary.isFile || temporary.length() <= 0L ||
                temporary.length() > MAX_APK_SIZE_BYTES ||
                (expectedLength > 0L && temporary.length() != expectedLength)
            ) {
                throw IllegalStateException(
                    "The downloaded APK is incomplete (received ${temporary.length()} of $expectedLength bytes).",
                )
            }
            if (!isValidApk(context, temporary, update)) {
                throw IllegalStateException("The downloaded APK is not a valid or compatible ReVocal package.")
            }

            destination.delete()
            if (!temporary.renameTo(destination)) {
                temporary.copyTo(destination, overwrite = true)
                temporary.delete()
            }
            if (update.cacheKey.isNotBlank()) metadataFile.writeText(update.cacheKey)

            AppLogger.i(
                "Updater",
                "APK download verified and cached: ${destination.length()} bytes at ${destination.absolutePath}",
            )
            onProgress(
                DownloadProgress(
                    downloadedBytes = destination.length(),
                    totalBytes = expectedLength.takeIf { it > 0L } ?: destination.length(),
                    bytesPerSecond = smoothedRateBytesPerSecond.toLong(),
                    etaSeconds = 0L,
                ),
            )
            return destination
        } catch (error: Exception) {
            AppLogger.e("Updater", "APK download or validation failed", error)
            temporary.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun isValidApk(context: Context, file: File, update: ReleaseUpdate): Boolean {
        if (!file.isFile || file.length() <= 0L || file.length() > MAX_APK_SIZE_BYTES) return false
        if (update.sizeBytes > 0L && file.length() != update.sizeBytes) return false
        val archiveInfo = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0) ?: return false
        if (archiveInfo.packageName != context.packageName) return false
        val archiveVersion = archiveInfo.versionName
        if (!archiveVersion.isNullOrBlank() && compareVersions(archiveVersion, update.version) != 0) return false
        val installedInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        if (PackageInfoCompat.getLongVersionCode(archiveInfo) <
            PackageInfoCompat.getLongVersionCode(installedInfo)
        ) return false
        return true
    }

    private fun httpErrorDetails(
        connection: HttpURLConnection,
        operation: String,
        endpoint: String,
    ): String {
        val statusCode = runCatching { connection.responseCode }.getOrDefault(-1)
        val body = runCatching {
            connection.errorStream?.bufferedReader()?.use { it.readText() }
                .orEmpty()
                .take(MAX_ERROR_BODY_CHARS)
                .replace(Regex("[\\r\\n]+"), " ")
                .trim()
        }.getOrDefault("")
        val host = runCatching { URL(endpoint).host }.getOrDefault("unknown host")
        val headers = listOf(
            "X-GitHub-Request-Id",
            "X-RateLimit-Limit",
            "X-RateLimit-Remaining",
            "X-RateLimit-Reset",
            "Retry-After",
            "Content-Type",
        ).mapNotNull { name ->
            connection.getHeaderField(name)?.takeIf { it.isNotBlank() }?.let { "$name=$it" }
        }
        val details = buildString {
            append("$operation failed: HTTP $statusCode from $host")
            if (headers.isNotEmpty()) append("; ").append(headers.joinToString("; "))
            if (body.isNotBlank()) append("; response=").append(body)
        }
        AppLogger.e("Updater", details)
        return details
    }

    private fun compareVersions(left: String, right: String): Int {
        val leftParts = Regex("\\d+").findAll(left).map { it.value.toLongOrNull() ?: 0L }.toList()
        val rightParts = Regex("\\d+").findAll(right).map { it.value.toLongOrNull() ?: 0L }.toList()
        if (leftParts.isEmpty() || rightParts.isEmpty()) return 0
        for (index in 0 until maxOf(leftParts.size, rightParts.size)) {
            val a = leftParts.getOrElse(index) { 0L }
            val b = rightParts.getOrElse(index) { 0L }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }
}
