package io.github.zyrouge.symphony.services.database.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "chat_sessions")
data class ChatSession(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "chat_messages")
data class ChatMessage(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    // "user" | "bot" | "results" | "online_results"
    val kind: String,
    val text: String,
    // CLAP prompts (results) or the verified catalog selection as JSON (online_results).
    @ColumnInfo(defaultValue = "") val prompts: String = "",
    // songIds, one per line (only for kind=results)
    @ColumnInfo(defaultValue = "") val songIds: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)
