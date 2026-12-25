package com.chatr.studio.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.UUID

data class PreparedImage(
    val filePath: String,
    val width: Int,
    val height: Int
)

object ImagePreparer {

    suspend fun prepareFromUri(context: Context, uri: Uri): PreparedImage = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("This file could not be read. Please choose a JPEG, PNG, or WebP image.")
        }

        val orientation = readExifOrientation { resolver.openInputStream(uri) }
        prepareInternal(context.filesDir, bounds.outWidth, bounds.outHeight, orientation) { sample ->
            resolver.openInputStream(uri)?.use { stream ->
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeStream(stream, null, opts)
            }
        }
    }

    suspend fun prepareFromFile(context: Context, path: String): PreparedImage = withContext(Dispatchers.IO) {
        val file = File(path)
        if (!file.exists()) throw IllegalArgumentException("Reference image file not found.")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        FileInputStream(file).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("This file could not be read as an image.")
        }
        val orientation = readExifOrientation { FileInputStream(file) }
        prepareInternal(context.filesDir, bounds.outWidth, bounds.outHeight, orientation) { sample ->
            FileInputStream(file).use { stream ->
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeStream(stream, null, opts)
            }
        }
    }

    private fun readExifOrientation(open: () -> InputStream?): Int {
        return try {
            open()?.use { ins ->
                val exif = ExifInterface(ins)
                exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    private fun prepareInternal(
        filesDir: File,
        rawW: Int,
        rawH: Int,
        orientation: Int,
        decode: (Int) -> Bitmap?
    ): PreparedImage {
        val swap = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        val orientedW = if (swap) rawH else rawW
        val orientedH = if (swap) rawW else rawH

        if (!UploadSpec.isAspectRatioValid(orientedW, orientedH)) {
            throw IllegalArgumentException(UploadSpec.ASPECT_MESSAGE)
        }

        val maxDim = maxOf(orientedW, orientedH)
        var sample = 1
        while (maxDim / (sample * 2) >= 2048) sample *= 2

        val rawBitmap = decode(sample) ?: throw IllegalArgumentException("This file could not be read. Please choose a JPEG, PNG, or WebP image.")
        val rotated = applyOrientation(rawBitmap, orientation)
        if (rotated !== rawBitmap) rawBitmap.recycle()

        val (tw, th) = UploadSpec.computeDimensions(rotated.width, rotated.height)
        val scaled = if (rotated.width == tw && rotated.height == th) rotated else Bitmap.createScaledBitmap(rotated, tw, th, true)
        if (scaled !== rotated) rotated.recycle()

        // Fill white background like site's canvas (JPEG has no alpha), then compress q=92.
        val targetDir = File(filesDir, "uploads").apply { mkdirs() }
        val dest = File(targetDir, "ref_${UUID.randomUUID()}.jpg")
        try {
            val flat = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
            val c = Canvas(flat)
            c.drawColor(Color.WHITE)
            c.drawBitmap(scaled, 0f, 0f, null)
            dest.outputStream().use { out ->
                flat.compress(Bitmap.CompressFormat.JPEG, UploadSpec.JPEG_QUALITY, out)
            }
            flat.recycle()
            if (!dest.exists() || dest.length() == 0L) throw IllegalArgumentException("Could not convert image to JPEG.")
            if (dest.length() > UploadSpec.MAX_IMAGE_MB * 1024L * 1024L) {
                dest.delete()
                throw IllegalArgumentException("The converted JPEG exceeds ${UploadSpec.MAX_IMAGE_MB} MB.")
            }
        } finally {
            scaled.recycle()
        }
        return PreparedImage(filePath = dest.absolutePath, width = tw, height = th)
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
}
