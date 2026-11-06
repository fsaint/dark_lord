package com.fsaint.androidagent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.fsaint.androidagent.runtime.ImageBudget
import java.io.ByteArrayOutputStream

/** Re-encodes a stored photo for the model: JPEG, longest side ≤ 1024 px. Stored originals are untouched. */
object PhotoDownscaler {
    fun toModelJpeg(bytes: ByteArray, mimeType: String): Pair<String, ByteArray> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return mimeType to bytes
        if (longest <= ImageBudget.MAX_DIMENSION && mimeType == "image/jpeg" && bytes.size <= ImageBudget.MAX_BYTES / ImageBudget.MAX_IMAGES) return mimeType to bytes
        var sample = 1
        while (longest / (sample * 2) >= ImageBudget.MAX_DIMENSION) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return mimeType to bytes
        val scale = ImageBudget.MAX_DIMENSION.toFloat() / maxOf(decoded.width, decoded.height)
        val sized = if (scale < 1f) Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1), (decoded.height * scale).toInt().coerceAtLeast(1), true) else decoded
        val out = ByteArrayOutputStream()
        sized.compress(Bitmap.CompressFormat.JPEG, ImageBudget.JPEG_QUALITY, out)
        if (sized !== decoded) sized.recycle()
        decoded.recycle()
        return "image/jpeg" to out.toByteArray()
    }
}
