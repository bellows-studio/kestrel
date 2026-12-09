package com.bellows.kestrel

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.File
import java.io.IOException

/** Prepares an uploaded picture for the native vision reader. No text recognition happens here. */
object ImageUtil {

    /**
     * Re-encodes any picture the browser sent (png/webp/heic/rotated phone photo...) as an upright,
     * 1024-px-capped JPEG. Full-size phone photos slice into dozens of vision patches:
     * that both stalls the reader for minutes and can overflow the vision context (crash).
     * 1024 px keeps the picture readable while staying fast.
     */
    fun normalize(path: String, dst: File) {
        val bmp = decode(path)
        try {
            dst.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        } finally {
            bmp.recycle()
        }
    }

    private fun decode(path: String): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeFile(path, opts) ?: throw IOException("Could not read that image")

        val degrees = try {
            when (ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
            )) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (e: Exception) {
            0f
        }
        if (degrees == 0f) return bmp
        val rotated = Bitmap.createBitmap(
            bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees) }, true
        )
        if (rotated !== bmp) bmp.recycle()
        return rotated
    }
}
