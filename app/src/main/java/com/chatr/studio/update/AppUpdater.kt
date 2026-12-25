package com.chatr.studio.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.chatr.studio.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val tagName: String,
    val notes: String,
    val apkUrl: String,
    val assetName: String,
    val sizeBytes: Long,
    val checksumUrl: String?,
    val releaseUrl: String
)

sealed class UpdateState {
    data object Idle : UpdateState()
    data object Checking : UpdateState()
    data class UpToDate(val currentVersion: String) : UpdateState()
    data class Available(val info: UpdateInfo) : UpdateState()
    data class Downloading(
        val info: UpdateInfo,
        val progress: Float,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : UpdateState()
    data class ReadyToInstall(val info: UpdateInfo, val filePath: String) : UpdateState()
    data class Error(val message: String, val info: UpdateInfo? = null) : UpdateState()
}

class AppUpdater(
    private val context: Context,
    private val apiLatestReleaseUrl: String = "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest",
    private val httpClient: OkHttpClient = defaultHttpClient()
) {
    companion object {
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    var debugOverrideUrl: String? = null

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val checkMutex = Mutex()
    private val downloadMutex = Mutex()
    private val autoDismissMutex = Mutex()

    fun currentVersionName(): String {
        @Suppress("DEPRECATION")
        val pi = context.packageManager.getPackageInfo(context.packageName, 0)
        return pi.versionName ?: BuildConfig.VERSION_NAME
    }

    fun resetToIdle() {
        _state.value = UpdateState.Idle
    }

    /** Hides non-blocking banner for this session without cancelling a running download. */
    fun dismissBanner() {
        val s = _state.value
        if (s is UpdateState.Available || s is UpdateState.UpToDate || s is UpdateState.Error) {
            _state.value = UpdateState.Idle
        }
    }

    suspend fun checkForUpdate(manual: Boolean = false): UpdateState = checkMutex.withLock {
        _state.value = UpdateState.Checking
        try {
            val effectiveUrl = if (BuildConfig.DEBUG && !debugOverrideUrl.isNullOrBlank()) debugOverrideUrl!! else apiLatestReleaseUrl
            val info = fetchLatestRelease(effectiveUrl)
            val current = currentVersionName()
            val nextState = if (VersionComparator.isNewer(info.latestVersion, current)) {
                UpdateState.Available(info)
            } else {
                UpdateState.UpToDate(current)
            }
            _state.value = nextState
            nextState
        } catch (e: Exception) {
            if (manual) {
                val err = UpdateState.Error(e.message ?: "Could not check for updates")
                _state.value = err
                err
            } else {
                // Silent boot checks fail quietly so UX is never disturbed by network hiccups.
                _state.value = UpdateState.Idle
                UpdateState.Idle
            }
        }
    }

    private suspend fun fetchLatestRelease(effectiveUrl: String): UpdateInfo = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(effectiveUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "ChatrStudio-Android-Updater")
            .header("Cache-Control", "no-cache")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Update server returned HTTP ${resp.code}")
            val body = resp.body?.string() ?: throw IOException("Empty response from update server")
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").ifBlank { json.optString("name", "0.0.0") }
            val cleanVer = tag.removePrefix("v").removePrefix("V")
            val notes = json.optString("body", "").take(2000).ifBlank { "Bug fixes and improvements." }
            val releaseUrl = json.optString("html_url", "")
            val assets = json.optJSONArray("assets") ?: throw IOException("No release assets found")

            var apkAsset: JSONObject? = null
            var fallbackApk: JSONObject? = null
            var shaAsset: JSONObject? = null

            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val name = a.optString("name", "")
                if (name.endsWith(".apk", ignoreCase = true) && !name.contains("debug", ignoreCase = true)) {
                    if (apkAsset == null) apkAsset = a
                }
                if (name.endsWith(".apk", ignoreCase = true) && fallbackApk == null) fallbackApk = a
                if (name.endsWith(".apk.sha256", ignoreCase = true) || name.endsWith(".sha256", ignoreCase = true)) {
                    shaAsset = a
                }
            }
            val chosen = apkAsset ?: fallbackApk ?: throw IOException("No APK attached to the latest release")
            val assetName = chosen.optString("name", "ChatrStudio-$cleanVer.apk")
            val apkUrl = chosen.optString("browser_download_url", "").ifBlank {
                throw IOException("Release asset has no download URL")
            }
            val shaUrl = shaAsset?.optString("browser_download_url", "")?.takeIf { it.isNotBlank() }

            UpdateInfo(
                currentVersion = currentVersionName(),
                latestVersion = cleanVer,
                tagName = tag,
                notes = notes,
                apkUrl = apkUrl,
                assetName = assetName,
                sizeBytes = chosen.optLong("size", 0L),
                checksumUrl = shaUrl,
                releaseUrl = releaseUrl
            )
        }
    }

    /**
     * Streams APK to disk with progress updates, verifies optional SHA-256 checksum asset,
     * and validates that the archive is a real installable APK for this app's package name.
     * Returns file path on success (state -> ReadyToInstall) or null on failure (state -> Error).
     */
    suspend fun downloadAndVerify(info: UpdateInfo): String? = downloadMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                val dir = File(context.filesDir, "updates").apply { mkdirs() }
                dir.listFiles()?.filter { it.extension.equals("apk", ignoreCase = true) || it.name.endsWith(".part") }?.forEach { it.delete() }

                val safeName = info.assetName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "ChatrStudio-update.apk" }
                val targetFile = File(dir, safeName)
                val partFile = File(dir, "$safeName.part")

                val req = Request.Builder()
                    .url(info.apkUrl)
                    .header("User-Agent", "ChatrStudio-Android-Updater")
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("APK download failed (HTTP ${resp.code})")
                    val body = resp.body ?: throw IOException("Empty APK response")
                    val total = if (info.sizeBytes > 0L) info.sizeBytes else body.contentLength()
                    var downloaded = 0L
                    var lastEmit = 0L
                    body.byteStream().use { input ->
                        partFile.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n == -1) break
                                output.write(buf, 0, n)
                                downloaded += n
                                val now = System.currentTimeMillis()
                                if (now - lastEmit > 150 || (total > 0 && downloaded == total)) {
                                    lastEmit = now
                                    val frac = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
                                    _state.value = UpdateState.Downloading(info, frac, downloaded, total)
                                }
                            }
                            output.flush()
                        }
                    }
                    if (info.sizeBytes > 0 && downloaded != info.sizeBytes) {
                        throw IOException("Incomplete download (${downloaded / 1024} KB of ${info.sizeBytes / 1024} KB)")
                    }
                }

                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) throw IOException("Could not save downloaded APK")

                // Verify SHA-256 against published checksum asset when available.
                if (!info.checksumUrl.isNullOrBlank()) {
                    val expected = fetchExpectedSha256(info.checksumUrl)
                    if (expected != null) {
                        val actual = computeFileSha256(targetFile)
                        if (!actual.equals(expected, ignoreCase = true)) {
                            targetFile.delete()
                            throw IOException("Checksum mismatch — download corrupted or modified. Please retry.")
                        }
                    }
                }

                // Validate APK archive & package identity before invoking installer.
                @Suppress("DEPRECATION")
                val archiveInfo = context.packageManager.getPackageArchiveInfo(targetFile.absolutePath, 0)
                    ?: throw IOException("Downloaded file is not a valid APK")
                if (archiveInfo.packageName != context.packageName) {
                    targetFile.delete()
                    throw IOException("APK package mismatch (${archiveInfo.packageName})")
                }

                _state.value = UpdateState.ReadyToInstall(info, targetFile.absolutePath)
                targetFile.absolutePath
            } catch (e: Exception) {
                _state.value = UpdateState.Error(e.message ?: "Download failed", info)
                null
            }
        }
    }

    private suspend fun fetchExpectedSha256(url: String): String? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url(url).header("User-Agent", "ChatrStudio-Android-Updater").build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val text = resp.body?.string().orEmpty()
                Regex("\\b[a-fA-F0-9]{64}\\b").find(text)?.value?.lowercase()
            }
        } catch (_: Exception) {
            null // Non-fatal if checksum asset unavailable; size + APK validation still run.
        }
    }

    private fun computeFileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n == -1) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun canInstallDirectly(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun unknownSourcesSettingsIntent(): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /** Launches Android package installer for a downloaded APK. Returns true if intent started. */
    fun launchInstall(filePath: String): Boolean {
        val file = File(filePath)
        if (!file.exists()) return false
        return try {
            val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
