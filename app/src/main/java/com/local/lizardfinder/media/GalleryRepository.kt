package com.local.lizardfinder.media

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class GalleryPhoto(
    val mediaId: Long,
    val contentUri: Uri,
    val displayName: String,
    val dateModified: Long
)

class GalleryRepository(private val context: Context) {

    suspend fun loadAllPhotos(onlyCamera: Boolean = false): List<GalleryPhoto> = withContext(Dispatchers.IO) {
        val photos = mutableListOf<GalleryPhoto>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_MODIFIED
        )
        val sortOrder = MediaStore.Images.Media.DATE_MODIFIED + " DESC"

        val selection: String?
        val selectionArgs: Array<String>?
        if (onlyCamera) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                selection = MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?"
                selectionArgs = arrayOf("%DCIM/Camera%")
            } else {
                selection = MediaStore.Images.Media.DATA + " LIKE ?"
                selectionArgs = arrayOf("%/DCIM/Camera/%")
            }
        } else {
            selection = null
            selectionArgs = null
        }

        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            sortOrder
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val name = cursor.getString(nameCol) ?: ("IMG_" + id + ".jpg")
                val dateMod = cursor.getLong(dateCol)
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                photos.add(GalleryPhoto(id, uri, name, dateMod))
            }
        }
        photos
    }

    suspend fun copyToAlbum(uris: List<Uri>, albumName: String): Int = withContext(Dispatchers.IO) {
        val safeName = albumName.trim().ifEmpty { "Lizards" }
            .replace(Regex("[^a-zA-Z0-9ğüşıöçĞÜŞİÖÇ _-]"), "")
        var copied = 0
        val resolver = context.contentResolver

        for (sourceUri in uris) {
            val fileName = "lizard_" + System.currentTimeMillis() + "_" + copied + ".jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/" + safeName)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }

            val destUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: continue
            try {
                val input = resolver.openInputStream(sourceUri)
                    ?: throw IllegalStateException("Kaynak fotoğraf açılamadı")
                val output = resolver.openOutputStream(destUri)
                    ?: throw IllegalStateException("Hedef dosya oluşturulamadı")
                input.use { source ->
                    output.use { target -> source.copyTo(target) }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val readyValues = ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }
                    resolver.update(destUri, readyValues, null, null)
                }
                copied++
            } catch (_: Exception) {
                resolver.delete(destUri, null, null)
            }
        }
        copied
    }
}