package com.localconnect.speedtest.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface

/** Shared photo decoding: size-aware sampling + EXIF orientation correction (ported from back). */
object Images {

    /**
     * Decode [path] scaled so its long edge lands near [targetPx] (whatever the source size) and
     * rotated per its EXIF orientation — camera photos otherwise render sideways.
     */
    fun decodeSampled(path: String, targetPx: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
        while (maxSide / (sample * 2) >= targetPx) sample *= 2
        val bmp = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return@runCatching null
        rotateByExif(path, bmp)
    }.getOrNull()

    fun rotateByExif(path: String, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            @Suppress("DEPRECATION")
            ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return bitmap
        return Bitmap.createBitmap(
            bitmap, 0, 0, bitmap.width, bitmap.height,
            Matrix().apply { postRotate(degrees) }, true,
        ).also { if (it !== bitmap) bitmap.recycle() }
    }
}
