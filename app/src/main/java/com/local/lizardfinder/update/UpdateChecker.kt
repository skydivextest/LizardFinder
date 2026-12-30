package com.local.lizardfinder.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.local.lizardfinder.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdate(
    val tagName: String,
    val apkUrl: String,
    val notes: String
)

object UpdateChecker {
    private const val REPO_RELEASES_API =
        "https://api.github.com/repos/skydivextest/LizardFinder/releases?per_page=100"

    private data class ReleaseCandidate(
        val buildNumber: Int,
        val tagName: String,
        val apkUrl: String,
        val notes: String
    )

    suspend fun checkForUpdate(): AppUpdate? = withContext(Dispatchers.IO) {
        try {
            val conn = (URL(REPO_RELEASES_API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 10000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "LizardFinder-Android")
            }

            try {
                if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                    return@withContext null
                }

                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val releases = JSONArray(body)
                val candidates = (0 until releases.length()).mapNotNull { index ->
                    val release = releases.optJSONObject(index) ?: return@mapNotNull null
                    if (release.optBoolean("draft", true) ||
                        release.optBoolean("prerelease", true)
                    ) {
                        return@mapNotNull null
                    }

                    val tag = release.optString("tag_name", "").trim()
                    val buildNumber = parseBuildNumber(tag)
                    if (buildNumber <= 0) return@mapNotNull null

                    val assets = release.optJSONArray("assets") ?: return@mapNotNull null
                    var apkUrl: String? = null
                    for (assetIndex in 0 until assets.length()) {
                        val asset = assets.optJSONObject(assetIndex) ?: continue
                        if (asset.optString("name") == "app-debug.apk") {
                            apkUrl = asset.optString("browser_download_url")
                            break
                        }
                    }

                    if (apkUrl.isNullOrBlank()) return@mapNotNull null
                    ReleaseCandidate(
                        buildNumber = buildNumber,
                        tagName = tag,
                        apkUrl = apkUrl,
                        notes = release.optString("body", "")
                    )
                }

                val newest = candidates.maxByOrNull { it.buildNumber }
                    ?: return@withContext null

                if (newest.buildNumber <= BuildConfig.VERSION_CODE) {
                    null
                } else {
                    AppUpdate(newest.tagName, newest.apkUrl, newest.notes)
                }
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadAndInstall(
        context: Context,
        update: AppUpdate,
        onProgress: (Float) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(dir, "update.apk")
            val conn = (URL(update.apkUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 60000
                instanceFollowRedirects = true
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                conn.disconnect()
                return@withContext false
            }
            val total = conn.contentLength.toLong().coerceAtLeast(1L)
            var downloaded = 0L
            var lastUiUpdate = 0L
            BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                BufferedOutputStream(apkFile.outputStream(), 64 * 1024).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastUiUpdate >= 100L || downloaded >= total) {
                            lastUiUpdate = now
                            onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                    output.flush()
                }
            }
            conn.disconnect()
            if (downloaded <= 0L || !apkFile.exists() || apkFile.length() != downloaded) {
                apkFile.delete()
                return@withContext false
            }
            withContext(Dispatchers.Main) {
                val uri = FileProvider.getUriForFile(
                    context, context.packageName + ".fileprovider", apkFile
                )
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun parseBuildNumber(tag: String): Int {
        val normalized = tag.removePrefix("v")
        if (!normalized.matches(Regex("""\d+(?:\.\d+)*"""))) return 0
        return normalized.substringAfterLast(".").toIntOrNull() ?: 0
    }
}
