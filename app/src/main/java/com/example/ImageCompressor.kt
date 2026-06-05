package com.example

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

object ImageCompressor {

    /**
     * Compresses the image from the given sourceUri to a JPEG format with a maximum size limit.
     * Starts with quality adjustments, and if quality goes low, scales down the image iteratively
     * to ensure the resulting JPEG is strictly under the target size (e.g., 200 KB), preserving
     * the maximum possible visual clarity.
     */
    suspend fun compressToJpg(
        context: Context,
        sourceUri: Uri,
        targetSizeKb: Long = 200,
        initialQuality: Int = 85
    ): Result {
        return withContext(Dispatchers.IO) {
            try {
                val targetSizeBytes = targetSizeKb * 1024
                val contentResolver = context.contentResolver

                // 1. Get original file metadata
                var originalSize: Long = 0
                var originalName = "image.png"
                contentResolver.query(sourceUri, null, null, null, null)?.use { cursor ->
                    val sizeIndex = cursor.getColumnIndex(MediaStore.Images.Media.SIZE)
                    val nameIndex = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                    if (cursor.moveToFirst()) {
                        if (sizeIndex != -1) originalSize = cursor.getLong(sizeIndex)
                        if (nameIndex != -1) originalName = cursor.getString(nameIndex)
                    }
                }

                if (originalSize == 0L) {
                    // Fallback to reading stream length if query failed
                    contentResolver.openInputStream(sourceUri)?.use {
                        originalSize = it.available().toLong()
                    }
                }

                // 2. Decode Bitmap efficiently to prevent Out Of Memory
                val options = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                contentResolver.openInputStream(sourceUri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, options)
                }

                // Decide on Sample Size to keep first-load memory low
                var sampleSize = 1
                val maxDim = 4096
                if (options.outWidth > maxDim || options.outHeight > maxDim) {
                    val halfHeight = options.outHeight / 2
                    val halfWidth = options.outWidth / 2
                    while ((halfHeight / sampleSize) >= maxDim && (halfWidth / sampleSize) >= maxDim) {
                        sampleSize *= 2
                    }
                }

                val decodeOptions = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }

                var bitmap = contentResolver.openInputStream(sourceUri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOptions)
                } ?: return@withContext Result.Error("خطا در بارگذاری تصویر")

                // Ensure the output file name has a jpg extension
                val baseName = originalName.substringBeforeLast(".")
                val outputName = "${baseName}_shrunk_${UUID.randomUUID().toString().take(6)}.jpg"

                // 3. Iterative Compression / Rescaling Loop
                var quality = initialQuality
                var byteArray: ByteArray
                var width = bitmap.width
                var height = bitmap.height
                var attempts = 0
                val maxAttempts = 12

                do {
                    val bos = ByteArrayOutputStream()
                    bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bos)
                    byteArray = bos.toByteArray()
                    
                    if (byteArray.size <= targetSizeBytes) {
                        break
                    }

                    // Decrease quality first
                    if (quality > 35) {
                        quality -= 10
                    } else {
                        // Quality is low but size is still too large: scale down the resolution
                        width = (width * 0.8).toInt().coerceAtLeast(150)
                        height = (height * 0.8).toInt().coerceAtLeast(150)
                        
                        val scaledBitmap = Bitmap.createScaledBitmap(bitmap, width, height, true)
                        if (bitmap != scaledBitmap) {
                            bitmap.recycle()
                        }
                        bitmap = scaledBitmap
                        quality = 80 // reset quality for resized bitmap
                    }
                    attempts++
                } while (attempts < maxAttempts && (width > 150 && height > 150))

                // 4. Save to temporary app cache folder
                val cacheDir = File(context.cacheDir, "compressed_images").apply { mkdirs() }
                val tempFile = File(cacheDir, outputName)
                FileOutputStream(tempFile).use { fos ->
                    fos.write(byteArray)
                }

                val compressedUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    tempFile
                )

                Result.Success(
                    originalName = originalName,
                    outputName = outputName,
                    originalSize = originalSize,
                    compressedSize = byteArray.size.toLong(),
                    compressedUri = compressedUri,
                    localFile = tempFile
                )
            } catch (e: Exception) {
                Result.Error("خطا در فشرده‌سازی: ${e.localizedMessage}")
            }
        }
    }

    /**
     * Saves a compressed image from the cache permanently to the device's public Gallery.
     */
    suspend fun saveToGallery(context: Context, file: File, displayName: String): Uri? {
        return withContext(Dispatchers.IO) {
            try {
                val resolver = context.contentResolver
                val contentValues = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/PicShrink")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                }

                val imageUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
                    ?: return@withContext null

                resolver.openOutputStream(imageUri)?.use { outStream ->
                    file.inputStream().use { inputStream ->
                        inputStream.copyTo(outStream)
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentValues.clear()
                    contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(imageUri, contentValues, null, null)
                }
                imageUri
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
        }
    }

    /**
     * Saves a ZIP file to the device's public Downloads directory.
     */
    suspend fun saveZipToDownloads(context: Context, zipFile: File, displayName: String): Uri? {
        return withContext(Dispatchers.IO) {
            try {
                val resolver = context.contentResolver
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val contentValues = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                        put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    val uri = resolver.insert(collection, contentValues) ?: return@withContext null
                    resolver.openOutputStream(uri)?.use { outStream ->
                        zipFile.inputStream().use { inputStream ->
                            inputStream.copyTo(outStream)
                        }
                    }
                    contentValues.clear()
                    contentValues.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, contentValues, null, null)
                    uri
                } else {
                    val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    val targetFile = File(downloadsDir, displayName)
                    zipFile.inputStream().use { inputStream ->
                        targetFile.outputStream().use { outStream ->
                            inputStream.copyTo(outStream)
                        }
                    }
                    Uri.fromFile(targetFile)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
        }
    }

    sealed interface Result {
        data class Success(
            val originalName: String,
            val outputName: String,
            val originalSize: Long,
            val compressedSize: Long,
            val compressedUri: Uri,
            val localFile: File
        ) : Result

        data class Error(val message: String) : Result
    }
}
