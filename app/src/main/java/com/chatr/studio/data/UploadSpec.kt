package com.chatr.studio.data

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Pure rules matching Chatr's playground upload validation (module 19596 in bundle_305).
 */
object UploadSpec {
    const val MAX_REFERENCES = 3 // modelOptions("image_edit", "qwen_2.1_nsfw").references.image == 3
    const val MAX_IMAGE_MB = 20  // UPLOAD_LIMIT_MB.image = 20
    const val JPEG_QUALITY = 92  // canvas.toBlob(..., "image/jpeg", 0.92)

    const val ASPECT_MESSAGE =
        "The longer side must be less than 2.5 times the shorter side. Please crop the image or choose another one."

    fun isAspectRatioValid(width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        return max(width, height) < 2.5 * min(width, height)
    }

    fun computeDimensions(width: Int, height: Int): Pair<Int, Int> {
        val longSide = max(width, height)
        val shortSide = min(width, height)
        if (longSide <= 2048 && shortSide >= 512) return width to height
        val n = if (longSide > 2048) 2048 else floor(512.0 * longSide / shortSide).toInt()
        val l = if (longSide > 2048) ceil(2048.0 * shortSide / longSide).toInt() else 512
        return if (width >= height) n to l else l to n
    }
}
