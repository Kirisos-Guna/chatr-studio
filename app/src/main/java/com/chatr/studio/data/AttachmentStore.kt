package com.chatr.studio.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.UUID

/**
 * Local store + importer for Duck.ai chat attachments (PDF documents + images).
 *
 * Limits mirror the live duck.ai model catalog for the anonymous Free tier
 * (inputFileSupport.limitsByAccessTier.FREE / inputImageSupport.inputMessageLimits):
 *   - PDF: application/pdf, max 5 MB per file, max 3 files, max 5 MB combined
 *   - Images: max 3 per message, resized to max dimension 512 (model maxDimension for Free models)
 * Files are copied into filesDir/duck_attachments so the whole thread history can be re-sent
 * statelessly on every Duck.ai turn (including follow-ups and after a limit route rotation).
 */
object AttachmentStore {
    const val MAX_PDF_BYTES = 5L * 1024 * 1024
    const val MAX_PDF_FILES = 3
    const val MAX_IMAGES = 3
    const val MAX_IMAGE_DIM = 512
    const val MAX_IMAGE_FILE_BYTES = 2L * 1024 * 1024

    private const val DIR_NAME = "duck_attachments"

    data class ImportResult(val attachment: MessageAttachment? = null, val error: String? = null)

    fun dir(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    fun displayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrBlank()) return n
                }
            }
        } catch (_: Exception) {}
        return uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    }

    private fun sanitizeName(raw: String, fallback: String): String {
        val cleaned = raw.replace(Regex("[\\\\/\\x00-\\x1f]"), "_").trim().take(100)
        return cleaned.ifBlank { fallback }
    }

    /** Copies a PDF picked through SAF into app storage (hard-capped at the Free-tier 5 MB limit). */
    suspend fun importPdf(context: Context, uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        val rawName = sanitizeName(displayName(context, uri), "document.pdf")
        val name = if (rawName.lowercase().endsWith(".pdf")) rawName else "$rawName.pdf"
        val dest = File(dir(context), "doc_${UUID.randomUUID()}.pdf")
        try {
            val input: InputStream = context.contentResolver.openInputStream(uri)
                ?: return@withContext ImportResult(error = "Could not open that PDF.")
            input.use { ins ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    var first = true
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        if (first) {
                            first = false
                            val head = String(buf, 0, minOf(n, 5), Charsets.US_ASCII)
                            if (!head.contains("%PDF")) {
                                dest.delete()
                                return@withContext ImportResult(error = "That file is not a PDF document.")
                            }
                        }
                        total += n
                        if (total > MAX_PDF_BYTES) {
                            dest.delete()
                            return@withContext ImportResult(error = "PDF is larger than the 5 MB Duck.ai free limit.")
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            if (!dest.exists() || dest.length() == 0L) {
                dest.delete()
                return@withContext ImportResult(error = "Could not read that PDF.")
            }
            ImportResult(
                MessageAttachment(
                    id = UUID.randomUUID().toString(),
                    localPath = dest.absolutePath,
                    name = name,
                    mimeType = "application/pdf",
                    sizeBytes = dest.length(),
                    isImage = false
                )
            )
        } catch (e: Exception) {
            dest.delete()
            ImportResult(error = "Could not read that PDF: ${e.message ?: "unknown error"}")
        }
    }

    /** Decodes an image, applies EXIF orientation, scales to max 512 px and stores it as PNG/JPEG. */
    suspend fun importImage(context: Context, uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        val displayName = sanitizeName(displayName(context, uri), "image.png")
        try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return@withContext ImportResult(error = "That file could not be read as an image.")
            }
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (maxSide / (sample * 2) >= MAX_IMAGE_DIM) sample *= 2

            val orientation = readExifOrientation { resolver.openInputStream(uri) }
            val raw = resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return@withContext ImportResult(error = "That file could not be read as an image.")

            val oriented = applyOrientation(raw, orientation)
            if (oriented !== raw) raw.recycle()

            val scale = minOf(1f, MAX_IMAGE_DIM.toFloat() / maxOf(oriented.width, oriented.height))
            val tw = (oriented.width * scale).toInt().coerceAtLeast(1)
            val th = (oriented.height * scale).toInt().coerceAtLeast(1)
            val scaled = if (tw == oriented.width && th == oriented.height) oriented
            else Bitmap.createScaledBitmap(oriented, tw, th, true)
            if (scaled !== oriented) oriented.recycle()

            val dir = dir(context)
            try {
                val png = File(dir, "img_${UUID.randomUUID()}.png")
                png.outputStream().use { out -> scaled.compress(Bitmap.CompressFormat.PNG, 100, out) }
                if (png.exists() && png.length() in 1..MAX_IMAGE_FILE_BYTES) {
                    return@withContext ImportResult(
                        MessageAttachment(
                            id = UUID.randomUUID().toString(),
                            localPath = png.absolutePath,
                            name = displayName,
                            mimeType = "image/png",
                            sizeBytes = png.length(),
                            isImage = true
                        )
                    )
                }
                png.delete()
                // Large PNG → flattened JPEG fallback (still within the 512 px Free-tier box).
                val jpg = File(dir, "img_${UUID.randomUUID()}.jpg")
                val flat = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                val c = Canvas(flat)
                c.drawColor(Color.WHITE)
                c.drawBitmap(scaled, 0f, 0f, null)
                jpg.outputStream().use { out -> flat.compress(Bitmap.CompressFormat.JPEG, 90, out) }
                flat.recycle()
                if (!jpg.exists() || jpg.length() == 0L) {
                    jpg.delete()
                    return@withContext ImportResult(error = "Could not convert that image.")
                }
                ImportResult(
                    MessageAttachment(
                        id = UUID.randomUUID().toString(),
                        localPath = jpg.absolutePath,
                        name = displayName,
                        mimeType = "image/jpeg",
                        sizeBytes = jpg.length(),
                        isImage = true
                    )
                )
            } finally {
                scaled.recycle()
            }
        } catch (_: Exception) {
            ImportResult(error = "Could not read that image.")
        }
    }

    private fun readExifOrientation(open: () -> InputStream?): Int {
        return try {
            open()?.use { ins ->
                ExifInterface(ins).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (_: Exception) {
            bitmap
        }
    }

    fun deleteLocal(attachment: MessageAttachment) {
        runCatching { File(attachment.localPath).delete() }
    }
}
