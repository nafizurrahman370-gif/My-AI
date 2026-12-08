package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class ConversationRow(
    val id: Long,
    val title: String,
    val updatedAt: Long,
    val lastModelId: String,
    val messageCount: Int
)

@Dao
interface ConversationDao {
    @Query(
        """
        SELECT c.id, c.title, c.updatedAt, c.lastModelId, COUNT(m.id) AS messageCount
        FROM conversations c
        LEFT JOIN messages m ON m.conversationId = c.id
        GROUP BY c.id
        ORDER BY c.updatedAt DESC
        """
    )
    fun observeConversations(): Flow<List<ConversationRow>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertConversation(entity: ConversationEntity): Long

    @Query("UPDATE conversations SET title = :title, updatedAt = :updatedAt, lastModelId = :modelId WHERE id = :id")
    suspend fun updateConversationMeta(id: Long, title: String, updatedAt: Long, modelId: String)

    @Query("UPDATE conversations SET updatedAt = :updatedAt, lastModelId = :modelId WHERE id = :id")
    suspend fun touchConversation(id: Long, updatedAt: Long, modelId: String)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteConversation(id: Long)

    @Query("SELECT * FROM conversations WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ConversationEntity?
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC, id ASC")
    fun observeMessages(conversationId: Long): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC, id ASC")
    suspend fun getMessagesOnce(conversationId: Long): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity): Long

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun clearConversationMessages(conversationId: Long)
}

@Dao
interface ModelCatalogDao {
    @Query("SELECT * FROM cached_models ORDER BY sortOrder ASC, displayName ASC")
    fun observeModels(): Flow<List<CachedModelEntity>>

    @Query("SELECT * FROM cached_models ORDER BY sortOrder ASC, displayName ASC")
    suspend fun getModelsOnce(): List<CachedModelEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(models: List<CachedModelEntity>)

    @Query("DELETE FROM cached_models WHERE id NOT IN (:activeIds)")
    suspend fun pruneModelsNotIn(activeIds: List<String>)
}

@Dao
interface UsageLogDao {
    @Query("SELECT * FROM usage_logs ORDER BY timestamp DESC")
    fun observeAllLogs(): Flow<List<UsageLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: UsageLogEntity)

    @Query("DELETE FROM usage_logs")
    suspend fun clearLogs()
}
