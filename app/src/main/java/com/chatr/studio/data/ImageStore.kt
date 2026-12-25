package com.chatr.studio.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

class ImageStore(private val context: Context) {
    private val baseDir: File = File(context.filesDir, "images").apply { mkdirs() }

    suspend fun downloadImages(
        creationId: Long,
        urls: List<String>,
        baseClient: OkHttpClient,
        cookieProvider: (String) -> String?,
        userAgent: String,
        signUrlFallback: suspend (String) -> String?
    ): List<String> = withContext(Dispatchers.IO) {
        val saved = mutableListOf<String>()
        urls.forEachIndexed { idx, url ->
            try {
                val local = downloadOne(creationId, idx, url, baseClient, cookieProvider, userAgent, signUrlFallback)
                if (local != null) saved.add(local.absolutePath)
            } catch (_: Exception) {
                // Keep going for other URLs in same batch; remoteUrls stay recorded on message.
            }
        }
        saved
    }

    private suspend fun downloadOne(
        creationId: Long,
        idx: Int,
        url: String,
        client: OkHttpClient,
        cookieProvider: (String) -> String?,
        userAgent: String,
        signUrlFallback: suspend (String) -> String?
    ): File? {
        val first = fetchToTemp(url, client, cookieProvider, userAgent)
        val tempFile = first.first
        if (first.second != null && tempFile != null) {
            val target = finalizeFile(creationId, idx, tempFile, first.second!!)
            if (target != null) return target
        }
        // Fallback: use site's signed URL endpoint when direct CDN URL is private or expired.
        val signedUrl = try {
            signUrlFallback(url)
        } catch (_: Exception) {
            null
        }
        if (!signedUrl.isNullOrBlank() && signedUrl != url) {
            val second = fetchToTemp(signedUrl, client, cookieProvider, userAgent)
            if (second.first != null && second.second != null) {
                return finalizeFile(creationId, idx, second.first!!, second.second!!)
            }
        }
        return null
    }

    private fun fetchToTemp(
        url: String,
        client: OkHttpClient,
        cookieProvider: (String) -> String?,
        userAgent: String
    ): Pair<File?, String?> {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            .header("Referer", "https://thechatr.ai/")
        val cookies = try { cookieProvider(url) } catch (_: Exception) { null }
        if (!cookies.isNullOrBlank()) builder.header("Cookie", cookies)

        val dlClient = client.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        dlClient.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return Pair(null, null)
            val body = resp.body ?: return Pair(null, null)
            val mime = (body.contentType()?.let { "${it.type}/${it.subtype}" } ?: "").lowercase()
            val ext = when {
                mime.contains("png") -> "png"
                mime.contains("webp") -> "webp"
                mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
                url.substringAfterLast('.', "").take(4).lowercase() in listOf("png", "webp", "jpeg", "jpg") ->
                    url.substringAfterLast('.', "jpg").take(4)
                else -> "jpg"
            }
            val tmp = File(baseDir, "tmp_${System.nanoTime()}.$ext.part")
            body.byteStream().use { input -> tmp.outputStream().use { out -> input.copyTo(out) } }
            if (tmp.length() <= 0L) {
                tmp.delete()
                return Pair(null, null)
            }
            return Pair(tmp, ext)
        }
    }

    private fun finalizeFile(creationId: Long, idx: Int, tmp: File, ext: String): File? {
        val cleanExt = ext.removeSuffix(".part").ifBlank { "jpg" }
        val target = File(baseDir, "${creationId}_${idx}.$cleanExt")
        if (target.exists()) target.delete()
        val renamed = tmp.renameTo(target)
        if (renamed && target.exists() && target.length() > 0) return target
        return null
    }

    fun saveToGallery(filePath: String): Boolean {
        val src = File(filePath)
        if (!src.exists()) return false
        val ext = src.extension.lowercase()
        val mime = when (ext) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> "image/jpeg"
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "Chatr_${System.currentTimeMillis()}.$ext")
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ChatrStudio")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                    ?: return false
                resolver.openOutputStream(uri)?.use { out -> src.inputStream().use { it.copyTo(out) } }
                    ?: return false
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                true
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES).resolve("ChatrStudio")
                dir.mkdirs()
                val dest = File(dir, "Chatr_${System.currentTimeMillis()}.$ext")
                src.copyTo(dest, overwrite = true)
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DATA, dest.absolutePath)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                }
                context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) != null
            }
        } catch (_: Exception) {
            false
        }
    }

    fun shareImage(filePath: String) {
        val file = File(filePath)
        if (!file.exists()) return
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Share image").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }
}
