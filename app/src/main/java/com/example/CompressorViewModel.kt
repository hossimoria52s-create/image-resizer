package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

enum class CompressionStatus {
    PENDING,
    COMPRESSING,
    SUCCESS,
    ERROR
}

data class CompressibleItem(
    val id: String = UUID.randomUUID().toString(),
    val sourceUri: Uri,
    val name: String,
    val originalSize: Long,
    val compressedSize: Long? = null,
    val compressedUri: Uri? = null,
    val localFile: File? = null,
    val status: CompressionStatus = CompressionStatus.PENDING,
    val errorMessage: String? = null
)

class CompressorViewModel : ViewModel() {

    private val _items = MutableStateFlow<List<CompressibleItem>>(emptyList())
    val items: StateFlow<List<CompressibleItem>> = _items.asStateFlow()

    private val _targetSizeKb = MutableStateFlow(200L)
    val targetSizeKb: StateFlow<Long> = _targetSizeKb.asStateFlow()

    private val _initialQuality = MutableStateFlow(85)
    val initialQuality: StateFlow<Int> = _initialQuality.asStateFlow()

    private val _isCompressingAll = MutableStateFlow(false)
    val isCompressingAll: StateFlow<Boolean> = _isCompressingAll.asStateFlow()

    fun updateTargetSize(sizeKb: Long) {
        _targetSizeKb.value = sizeKb.coerceAtLeast(10) // Minimum 10 KB
    }

    fun updateInitialQuality(quality: Int) {
        _initialQuality.value = quality.coerceIn(5, 100) // Quality percentage between 5% and 100%
    }

    fun addUris(context: Context, uris: List<Uri>) {
        viewModelScope.launch {
            val contentResolver = context.contentResolver
            val newItems = uris.map { uri ->
                var name = "Image_${System.currentTimeMillis()}"
                var size = 0L

                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (cursor.moveToFirst()) {
                        if (nameIndex != -1) {
                            name = cursor.getString(nameIndex)
                        }
                        if (sizeIndex != -1) {
                            size = cursor.getLong(sizeIndex)
                        }
                    }
                }

                if (size == 0L) {
                    try {
                        context.contentResolver.openInputStream(uri)?.use {
                            size = it.available().toLong()
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }

                CompressibleItem(
                    sourceUri = uri,
                    name = name,
                    originalSize = size
                )
            }

            _items.update { current ->
                // Avoid duplicates by checking URI string
                val existingUris = current.map { it.sourceUri.toString() }.toSet()
                current + newItems.filter { it.sourceUri.toString() !in existingUris }
            }
        }
    }

    fun removeItem(id: String) {
        _items.update { current ->
            val target = current.find { it.id == id }
            target?.localFile?.delete() // Cleanup temporary cache file
            current.filterNot { it.id == id }
        }
    }

    fun clearAll() {
        viewModelScope.launch {
            _items.value.forEach { item ->
                item.localFile?.delete()
            }
            _items.value = emptyList()
        }
    }

    fun triggerCompression(context: Context) {
        if (_isCompressingAll.value) return
        _isCompressingAll.value = true

        viewModelScope.launch {
            val targetLimit = _targetSizeKb.value
            val targetQuality = _initialQuality.value
            
            // Collect list of IDs to compress (those not already compressed or currently processing)
            val pendingIds = _items.value
                .filter { it.status == CompressionStatus.PENDING || it.status == CompressionStatus.ERROR }
                .map { it.id }

            for (itemId in pendingIds) {
                // Update item status to COMPRESSING
                _items.update { list ->
                    list.map { item ->
                        if (item.id == itemId) item.copy(status = CompressionStatus.COMPRESSING) else item
                    }
                }

                val targetItem = _items.value.find { it.id == itemId } ?: continue
                
                // Compress item
                val result = ImageCompressor.compressToJpg(
                    context = context.applicationContext,
                    sourceUri = targetItem.sourceUri,
                    targetSizeKb = targetLimit,
                    initialQuality = targetQuality
                )

                _items.update { list ->
                    list.map { item ->
                        if (item.id == itemId) {
                            when (result) {
                                is ImageCompressor.Result.Success -> {
                                    item.copy(
                                        status = CompressionStatus.SUCCESS,
                                        compressedSize = result.compressedSize,
                                        compressedUri = result.compressedUri,
                                        localFile = result.localFile,
                                        errorMessage = null
                                    )
                                }
                                is ImageCompressor.Result.Error -> {
                                    item.copy(
                                        status = CompressionStatus.ERROR,
                                        errorMessage = result.message
                                    )
                                }
                            }
                        } else {
                            item
                        }
                    }
                }
            }

            _isCompressingAll.value = false
        }
    }

    fun saveAllSuccessToGallery(context: Context, onComplete: (savedCount: Int) -> Unit) {
        viewModelScope.launch {
            var count = 0
            val successItems = _items.value.filter { it.status == CompressionStatus.SUCCESS && it.localFile != null }
            for (item in successItems) {
                val file = item.localFile ?: continue
                val savedUri = ImageCompressor.saveToGallery(context, file, "PICSHRINK_${item.name.substringBeforeLast(".")}.jpg")
                if (savedUri != null) {
                    count++
                }
            }
            onComplete(count)
        }
    }

    fun archiveAndSaveAllToZip(context: Context, onComplete: (Uri?) -> Unit) {
        viewModelScope.launch {
            val successItems = _items.value.filter { it.status == CompressionStatus.SUCCESS && it.localFile != null }
            if (successItems.isEmpty()) {
                onComplete(null)
                return@launch
            }

            try {
                // 1. Create a temporary ZIP file in cache
                val cacheDir = File(context.cacheDir, "zip_exports").apply { mkdirs() }
                val tempZipFile = File(cacheDir, "PicShrink_Compressed_Images_${System.currentTimeMillis()}.zip")

                java.io.FileOutputStream(tempZipFile).use { fos ->
                    java.util.zip.ZipOutputStream(fos).use { zos ->
                        val processedNames = mutableSetOf<String>()
                        for (item in successItems) {
                            val file = item.localFile ?: continue
                            // Clean base name, defaulting to a timestamp suffix if name is empty
                            val rawBaseName = item.name.substringBeforeLast(".").ifEmpty { "image" }
                            var entryName = "shrunk_${rawBaseName}.jpg"
                            
                            // Prevent duplicate visual media names inside index entries
                            var counter = 1
                            while (processedNames.contains(entryName)) {
                                entryName = "shrunk_${rawBaseName}_$counter.jpg"
                                counter++
                            }
                            processedNames.add(entryName)

                            val entry = java.util.zip.ZipEntry(entryName)
                            zos.putNextEntry(entry)
                            file.inputStream().use { fis ->
                                fis.copyTo(zos)
                            }
                            zos.closeEntry()
                        }
                    }
                }

                // 2. Save ZIP file permanently into device's Downloads folder
                val zipDisplayName = "PicShrink_Batch_${System.currentTimeMillis() / 1000}.zip"
                val savedUri = ImageCompressor.saveZipToDownloads(context, tempZipFile, zipDisplayName)
                
                onComplete(savedUri)
            } catch (e: Exception) {
                e.printStackTrace()
                onComplete(null)
            }
        }
    }

    fun shareAllSuccess(context: Context) {
        val successUris = _items.value.filter { it.status == CompressionStatus.SUCCESS && it.compressedUri != null }
            .map { it.compressedUri!! }

        if (successUris.isEmpty()) return

        val shareIntent = Intent().apply {
            action = if (successUris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE
            type = "image/jpeg"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (successUris.size == 1) {
                putExtra(Intent.EXTRA_STREAM, successUris.first())
            } else {
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(successUris))
            }
        }

        val chooser = Intent.createChooser(shareIntent, "ارسال تصاویر فشرده شده").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    fun shareItem(context: Context, item: CompressibleItem) {
        val uri = item.compressedUri ?: return
        val shareIntent = Intent().apply {
            action = Intent.ACTION_SEND
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "ارسال تصویر").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    override fun onCleared() {
        super.onCleared()
        // Clean up when Model is destroyed
        _items.value.forEach { item ->
            item.localFile?.delete()
        }
    }
}
