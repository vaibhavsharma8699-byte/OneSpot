package com.onespot.launcher

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class IndexedFile(
    val id: Long,
    val name: String,
    val mimeType: String,
    val folder: String,
    val sizeBytes: Long,
    val mediaType: Int,
    val contentUri: Uri
) {
    val isImageOrVideo: Boolean
        get() = mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE ||
            mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO ||
            mimeType.startsWith("image/") ||
            mimeType.startsWith("video/")

    val formattedMeta: String
        get() {
            val sizeStr = when {
                sizeBytes >= 1024L * 1024L -> String.format("%.1f MB", sizeBytes / (1024.0 * 1024.0))
                sizeBytes >= 1024L -> "${sizeBytes / 1024L} KB"
                else -> "$sizeBytes B"
            }
            return if (folder.isNotBlank()) "$folder • $sizeStr" else sizeStr
        }
}

object FileIndexer {
    private val thumbCache = LruCache<Long, Bitmap>(64)

    fun hasAnyFileAccess(context: Context): Boolean {
        if (Environment.isExternalStorageManager()) return true
        return if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) ==
                PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) ==
                PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    suspend fun indexFiles(context: Context): List<IndexedFile> = withContext(Dispatchers.IO) {
        if (!hasAnyFileAccess(context)) return@withContext emptyList()

        val result = ArrayList<IndexedFile>(256)
        val collection = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.RELATIVE_PATH,
            MediaStore.Files.FileColumns.MEDIA_TYPE
        )
        val selection = "${MediaStore.Files.FileColumns.SIZE} > 0 AND " +
            "(${MediaStore.Files.FileColumns.MIME_TYPE} IS NOT NULL OR " +
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} != ${MediaStore.Files.FileColumns.MEDIA_TYPE_NONE})"
        val sortOrder = "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"

        try {
            context.contentResolver.query(collection, projection, selection, null, sortOrder)?.use { c ->
                val idxId = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val idxName = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val idxMime = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                val idxSize = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val idxPath = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.RELATIVE_PATH)
                val idxMediaType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)

                while (c.moveToNext() && result.size < 5000) {
                    val name = c.getString(idxName)?.trim() ?: continue
                    if (name.startsWith(".")) continue
                    val relPath = c.getString(idxPath)?.trimEnd('/') ?: ""
                    if (relPath.startsWith("Android/data") ||
                        relPath.startsWith("Android/obb") ||
                        relPath.contains("/.")
                    ) continue

                    val id = c.getLong(idxId)
                    val mime = c.getString(idxMime) ?: "*/*"
                    val size = c.getLong(idxSize)
                    val mediaType = c.getInt(idxMediaType)
                    val baseUri = when (mediaType) {
                        MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE ->
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO ->
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO ->
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                        else -> collection
                    }
                    val uri = ContentUris.withAppendedId(baseUri, id)
                    val shortFolder = relPath.substringAfterLast('/', relPath)
                    result.add(
                        IndexedFile(
                            id = id,
                            name = name,
                            mimeType = mime,
                            folder = shortFolder,
                            sizeBytes = size,
                            mediaType = mediaType,
                            contentUri = uri
                        )
                    )
                }
            }
        } catch (_: Throwable) {
        }
        result
    }

    fun getCachedThumbnail(id: Long): Bitmap? = thumbCache.get(id)

    suspend fun loadThumbnail(context: Context, file: IndexedFile): Bitmap? {
        thumbCache.get(file.id)?.let { return it }
        if (!file.isImageOrVideo) return null
        return withContext(Dispatchers.IO) {
            try {
                val bmp = context.contentResolver.loadThumbnail(file.contentUri, Size(128, 128), null)
                thumbCache.put(file.id, bmp)
                bmp
            } catch (_: Throwable) {
                null
            }
        }
    }
}
