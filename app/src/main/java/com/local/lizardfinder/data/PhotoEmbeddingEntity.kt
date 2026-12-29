package com.local.lizardfinder.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.nio.ByteBuffer
import java.nio.ByteOrder

@Entity(tableName = "photo_embeddings")
data class PhotoEmbeddingEntity(
    @PrimaryKey val mediaId: Long,
    val contentUri: String,
    val displayName: String,
    val dateModified: Long,
    val embeddingBytes: ByteArray
) {
    fun toFloatArray(): FloatArray {
        val buffer = ByteBuffer.wrap(embeddingBytes).order(ByteOrder.LITTLE_ENDIAN)
        val floats = FloatArray(embeddingBytes.size / 4)
        buffer.asFloatBuffer().get(floats)
        return floats
    }

    companion object {
        fun fromFloatArray(
            mediaId: Long,
            contentUri: String,
            displayName: String,
            dateModified: Long,
            vector: FloatArray
        ): PhotoEmbeddingEntity {
            val buffer = ByteBuffer.allocate(vector.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            buffer.asFloatBuffer().put(vector)
            return PhotoEmbeddingEntity(
                mediaId = mediaId,
                contentUri = contentUri,
                displayName = displayName,
                dateModified = dateModified,
                embeddingBytes = buffer.array()
            )
        }
    }
}
