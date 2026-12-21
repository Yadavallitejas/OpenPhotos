package com.qaxlabs.openphotos.data.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.Size
import com.qaxlabs.openphotos.data.MediaItem
import java.io.File
import java.io.FileOutputStream

/**
 * Thumbnail generation result containing the compressed JPEG file and its dimensions.
 */
data class GeneratedThumbnail(
    val file: File,
    val width: Int,
    val height: Int,
)

/**
 * Helper to generate small EXIF-aware JPEG thumbnails (max 320px dimension)
 * for photos and videos (FR-UPLOAD-6).
 */
object ThumbnailGenerator {
    private const val TAG = "ThumbnailGenerator"
    private const val MAX_THUMB_SIZE = 320

    fun generateThumbnail(context: Context, item: MediaItem): GeneratedThumbnail? {
        return try {
            val bitmap = if (item.isVideo) {
                generateVideoThumbnail(context, item)
            } else {
                generateImageThumbnail(context, item)
            } ?: return null

            val width = bitmap.width
            val height = bitmap.height

            val thumbFile = File(context.cacheDir, "thumb_gen_${item.id}.jpg")
            FileOutputStream(thumbFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
            bitmap.recycle()

            GeneratedThumbnail(thumbFile, width, height)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to generate thumbnail for ${item.displayName}", e)
            null
        }
    }

    fun generateThumbnailFromFile(sourceFile: File, isVideo: Boolean, destFile: File): File? {
        return try {
            val bitmap = if (isVideo) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(sourceFile.absolutePath)
                    retriever.frameAtTime?.let { scaleBitmapToMax(it, MAX_THUMB_SIZE) }
                } finally {
                    runCatching { retriever.release() }
                }
            } else {
                decodeAndOrientBitmap(sourceFile.absolutePath, null, null)
            } ?: return null

            destFile.parentFile?.mkdirs()
            FileOutputStream(destFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
            bitmap.recycle()
            if (destFile.exists() && destFile.length() > 0) destFile else null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to generate fallback thumbnail from ${sourceFile.name}: ${e.message}")
            null
        }
    }

    private fun generateImageThumbnail(context: Context, item: MediaItem): Bitmap? {
        return decodeAndOrientBitmap(item.absolutePath, context, item.uri)
    }

    private fun decodeAndOrientBitmap(path: String?, context: Context?, uri: Uri?): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val hasFile = path != null && File(path).exists()
        if (hasFile) {
            BitmapFactory.decodeFile(path, options)
        } else if (context != null && uri != null) {
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            }
        } else return null

        val origWidth = options.outWidth
        val origHeight = options.outHeight
        if (origWidth <= 0 || origHeight <= 0) return null

        var sampleSize = 1
        while (origWidth / sampleSize > MAX_THUMB_SIZE || origHeight / sampleSize > MAX_THUMB_SIZE) {
            sampleSize *= 2
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val rawBitmap = if (hasFile) {
            BitmapFactory.decodeFile(path, decodeOptions)
        } else if (context != null && uri != null) {
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOptions)
            }
        } else null

        if (rawBitmap == null) return null

        val oriented = applyExifOrientation(rawBitmap, path, context, uri)
        return scaleBitmapToMax(oriented, MAX_THUMB_SIZE)
    }

    private fun applyExifOrientation(bitmap: Bitmap, path: String?, context: Context?, uri: Uri?): Bitmap {
        val orientation = runCatching {
            when {
                path != null && File(path).exists() ->
                    ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                context != null && uri != null ->
                    context.contentResolver.openInputStream(uri)?.use {
                        ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                    } ?: ExifInterface.ORIENTATION_NORMAL
                else -> ExifInterface.ORIENTATION_NORMAL
            }
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            else -> return bitmap
        }

        return try {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated != bitmap) bitmap.recycle()
            rotated
        } catch (_: Exception) {
            bitmap
        }
    }

    private fun generateVideoThumbnail(context: Context, item: MediaItem): Bitmap? {
        val path = item.absolutePath
        val uri = item.uri ?: return null

        val bitmap: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                context.contentResolver.loadThumbnail(uri, Size(MAX_THUMB_SIZE, MAX_THUMB_SIZE), null)
            } catch (_: Exception) {
                fetchVideoFrameRetriever(context, uri, path)
            }
        } else {
            fetchVideoFrameRetriever(context, uri, path)
        }

        return bitmap?.let { scaleBitmapToMax(it, MAX_THUMB_SIZE) }
    }

    private fun fetchVideoFrameRetriever(context: Context, uri: Uri, path: String?): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            if (path != null && File(path).exists()) {
                retriever.setDataSource(path)
            } else {
                retriever.setDataSource(context, uri)
            }
            retriever.frameAtTime
        } catch (_: Exception) {
            null
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }

    private fun scaleBitmapToMax(bitmap: Bitmap, maxDim: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= maxDim && h <= maxDim) return bitmap

        val ratio = w.toFloat() / h.toFloat()
        val targetW: Int
        val targetH: Int
        if (w > h) {
            targetW = maxDim
            targetH = (maxDim / ratio).toInt().coerceAtLeast(1)
        } else {
            targetH = maxDim
            targetW = (maxDim * ratio).toInt().coerceAtLeast(1)
        }

        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        if (scaled != bitmap) {
            bitmap.recycle()
        }
        return scaled
    }
}
