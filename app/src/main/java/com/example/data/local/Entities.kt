package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastModelId: String
)

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["conversationId"])]
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val conversationId: Long,
    val role: String,
    val text: String,
    val modelId: String,
    val modelName: String,
    val timestamp: Long = System.currentTimeMillis(),
    val attachmentPath: String? = null,
    val attachmentMimeType: String? = null,
    val attachmentName: String? = null,
    val attachmentKind: String? = null,
    val generatedImagePath: String? = null,
    val generatedAudioPath: String? = null,
    val isError: Boolean = false,
    val latencyMs: Long = 0L,
    val estimatedTokens: Int = 0
)

@Entity(tableName = "cached_models")
data class CachedModelEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val description: String,
    val provider: String,
    val tier: String,
    val capabilitiesCsv: String,
    val supportsThinkingLow: Boolean,
    val supportsThinkingMinimal: Boolean,
    val requiresBilling: Boolean,
    val isAvailable: Boolean,
    val sourceLabel: String,
    val lastVerifiedAt: Long,
    val sortOrder: Int
)

@Entity(tableName = "usage_logs")
data class UsageLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val modelId: String,
    val modelName: String,
    val provider: String,
    val timestamp: Long = System.currentTimeMillis(),
    val inputTokens: Int,
    val outputTokens: Int,
    val latencyMs: Long,
    val isSuccess: Boolean,
    val errorCategory: String? = null
)
