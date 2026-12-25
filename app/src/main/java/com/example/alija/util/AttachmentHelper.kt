package com.example.alija.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max

private const val MAX_DOCUMENT_BYTES = 1_000_000L
private const val MAX_IMAGE_DIMENSION = 1024

sealed interface StagedAttachment {
    val label: String

    data class ImageAttachment(
        override val label: String,
        val uri: Uri,
        val bitmap: Bitmap
    ) : StagedAttachment

    data class DocumentAttachment(
        override val label: String,
        val content: String,
        val sizeBytes: Long
    ) : StagedAttachment
}

object AttachmentHelper {

    suspend fun loadResizedBitmap(
        context: Context,
        uri: Uri
    ): Result<StagedAttachment.ImageAttachment> = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }

            val maxDim = max(bounds.outWidth, bounds.outHeight)
            var sampleSize = 1
            while (maxDim / sampleSize > MAX_IMAGE_DIMENSION * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val rawBitmap = resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return@withContext Result.failure(IllegalStateException("Unable to read selected image."))

            val scaled = scaleDownIfNeeded(rawBitmap, MAX_IMAGE_DIMENSION)
            // Re-compress slightly if needed to keep payload compact and fast
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
            val bytes = out.toByteArray()
            val finalBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: scaled

            val label = queryDisplayName(context, uri) ?: "Photo"
            Result.success(StagedAttachment.ImageAttachment(label = label, uri = uri, bitmap = finalBitmap))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun loadDocumentText(
        context: Context,
        uri: Uri
    ): Result<StagedAttachment.DocumentAttachment> = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val size = queryFileSize(context, uri)
            if (size != null && size > MAX_DOCUMENT_BYTES) {
                return@withContext Result.failure(
                    IllegalArgumentException("Please choose a text file smaller than 1 MB.")
                )
            }
            val bytes = resolver.openInputStream(uri)?.use { stream ->
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var total = 0L
                while (true) {
                    val read = stream.read(chunk)
                    if (read == -1) break
                    total += read
                    if (total > MAX_DOCUMENT_BYTES) {
                        return@withContext Result.failure(
                            IllegalArgumentException("Please choose a text file smaller than 1 MB.")
                        )
                    }
                    buffer.write(chunk, 0, read)
                }
                buffer.toByteArray()
            } ?: return@withContext Result.failure(IllegalStateException("Unable to read selected file."))

            val text = bytes.toString(Charsets.UTF_8)
            if (text.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("The selected file is empty."))
            }
            val label = queryDisplayName(context, uri) ?: "document.txt"
            Result.success(
                StagedAttachment.DocumentAttachment(
                    label = label,
                    content = text,
                    sizeBytes = bytes.size.toLong()
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxSide: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = max(w, h)
        if (longest <= maxSide) return bitmap
        val ratio = maxSide.toFloat() / longest.toFloat()
        return Bitmap.createScaledBitmap(
            bitmap,
            (w * ratio).toInt().coerceAtLeast(1),
            (h * ratio).toInt().coerceAtLeast(1),
            true
        )
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? =
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }

    private fun queryFileSize(context: Context, uri: Uri): Long? =
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        } catch (_: Exception) {
            null
        }
}
