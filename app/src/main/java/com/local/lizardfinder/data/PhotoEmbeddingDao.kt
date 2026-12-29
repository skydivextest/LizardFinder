package com.local.lizardfinder.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface PhotoEmbeddingDao {
    @Query("SELECT * FROM photo_embeddings")
    suspend fun getAll(): List<PhotoEmbeddingEntity>

    @Query("SELECT mediaId FROM photo_embeddings")
    suspend fun getAllIds(): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<PhotoEmbeddingEntity>)

    @Query("SELECT COUNT(*) FROM photo_embeddings")
    suspend fun count(): Int
}
