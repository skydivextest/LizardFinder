package com.local.lizardfinder.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class AlbumPhotoRef(
    val mediaId: Long,
    val contentUri: String
)

data class AlbumRecord(
    val id: String,
    val name: String,
    val photos: List<AlbumPhotoRef>,
    val updatedAt: Long
)

/**
 * Oluşturulan albümleri Room şemasına dokunmadan SharedPreferences üzerinde saklar.
 * Böylece mevcut photo_embeddings.db indeksi sıfırlanmaz.
 */
object AlbumHistoryStore {
    private const val PREFS_NAME = "lizardfinder_album_history"
    private const val KEY_ALBUMS = "albums_json"

    fun listAlbums(context: Context): List<AlbumRecord> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_ALBUMS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<AlbumRecord>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").ifBlank { UUID.randomUUID().toString() }
                val name = obj.optString("name").ifBlank { "Lizards" }
                val updatedAt = obj.optLong("updatedAt", 0L)
                val photosArr = obj.optJSONArray("photos") ?: JSONArray()
                val photos = mutableListOf<AlbumPhotoRef>()
                for (j in 0 until photosArr.length()) {
                    val pObj = photosArr.optJSONObject(j) ?: continue
                    val uri = pObj.optString("uri")
                    if (uri.isNotBlank()) {
                        photos.add(AlbumPhotoRef(pObj.optLong("mediaId"), uri))
                    }
                }
                list.add(AlbumRecord(id, name, photos, updatedAt))
            }
            list.sortedByDescending { it.updatedAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveAll(context: Context, albums: List<AlbumRecord>) {
        val arr = JSONArray()
        for (album in albums) {
            val obj = JSONObject()
            obj.put("id", album.id)
            obj.put("name", album.name)
            obj.put("updatedAt", album.updatedAt)
            val pArr = JSONArray()
            for (photo in album.photos) {
                val pObj = JSONObject()
                pObj.put("mediaId", photo.mediaId)
                pObj.put("uri", photo.contentUri)
                pArr.put(pObj)
            }
            obj.put("photos", pArr)
            arr.put(obj)
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_ALBUMS, arr.toString()).apply()
    }

    fun addOrAppendToAlbum(
        context: Context,
        albumName: String,
        newPhotos: List<AlbumPhotoRef>
    ): List<AlbumRecord> {
        val cleanName = albumName.trim().ifEmpty { "Lizards" }
        val current = listAlbums(context).toMutableList()
        val now = System.currentTimeMillis()
        val existingIndex = current.indexOfFirst { it.name.equals(cleanName, ignoreCase = true) }

        if (existingIndex >= 0) {
            val existing = current[existingIndex]
            val seenUris = existing.photos.map { it.contentUri }.toMutableSet()
            val merged = existing.photos.toMutableList()
            for (p in newPhotos) {
                if (seenUris.add(p.contentUri)) {
                    merged.add(p)
                }
            }
            current[existingIndex] = existing.copy(photos = merged, updatedAt = now)
        } else {
            val distinct = newPhotos.distinctBy { it.contentUri }
            current.add(
                0,
                AlbumRecord(
                    id = UUID.randomUUID().toString(),
                    name = cleanName,
                    photos = distinct,
                    updatedAt = now
                )
            )
        }
        val sorted = current.sortedByDescending { it.updatedAt }
        saveAll(context, sorted)
        return sorted
    }

    fun appendPhotosById(
        context: Context,
        albumId: String,
        newPhotos: List<AlbumPhotoRef>
    ): List<AlbumRecord> {
        val current = listAlbums(context).toMutableList()
        val idx = current.indexOfFirst { it.id == albumId }
        if (idx >= 0) {
            val existing = current[idx]
            val seenUris = existing.photos.map { it.contentUri }.toMutableSet()
            val merged = existing.photos.toMutableList()
            for (p in newPhotos) {
                if (seenUris.add(p.contentUri)) {
                    merged.add(p)
                }
            }
            current[idx] = existing.copy(photos = merged, updatedAt = System.currentTimeMillis())
        }
        val sorted = current.sortedByDescending { it.updatedAt }
        saveAll(context, sorted)
        return sorted
    }

    fun renameAlbum(context: Context, albumId: String, newName: String): List<AlbumRecord> {
        val clean = newName.trim()
        if (clean.isEmpty()) return listAlbums(context)
        val updated = listAlbums(context).map {
            if (it.id == albumId) it.copy(name = clean, updatedAt = System.currentTimeMillis())
            else it
        }.sortedByDescending { it.updatedAt }
        saveAll(context, updated)
        return updated
    }

    fun removePhoto(context: Context, albumId: String, contentUri: String): List<AlbumRecord> {
        val updated = listAlbums(context).map { album ->
            if (album.id == albumId) {
                album.copy(
                    photos = album.photos.filterNot { it.contentUri == contentUri },
                    updatedAt = System.currentTimeMillis()
                )
            } else {
                album
            }
        }.sortedByDescending { it.updatedAt }
        saveAll(context, updated)
        return updated
    }

    fun replacePhotos(context: Context, albumId: String, newPhotos: List<AlbumPhotoRef>): List<AlbumRecord> {
        val updated = listAlbums(context).map { album ->
            if (album.id == albumId) {
                album.copy(photos = newPhotos, updatedAt = System.currentTimeMillis())
            } else {
                album
            }
        }.sortedByDescending { it.updatedAt }
        saveAll(context, updated)
        return updated
    }

    fun deleteAlbum(context: Context, albumId: String): List<AlbumRecord> {
        val updated = listAlbums(context).filterNot { it.id == albumId }
        saveAll(context, updated)
        return updated
    }
}
