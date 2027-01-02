package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages ORDER BY createdAtMs DESC LIMIT 200")
    fun observeMessages(): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages ORDER BY createdAtMs DESC LIMIT 50")
    suspend fun getRecentMessages(): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): MessageEntity?

    @Query("SELECT COUNT(*) FROM messages WHERE id = :id")
    suspend fun existsById(id: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: MessageEntity): Long

    @Query("UPDATE messages SET displayedAtMs = :timestampMs WHERE id = :id")
    suspend fun markDisplayed(id: String, timestampMs: Long)

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM messages WHERE rowid NOT IN (SELECT rowid FROM messages ORDER BY createdAtMs DESC, rowid DESC LIMIT :maxRows)")
    suspend fun pruneToLatest(maxRows: Int = 200)

    @Query("DELETE FROM messages")
    suspend fun clearAll()
}
