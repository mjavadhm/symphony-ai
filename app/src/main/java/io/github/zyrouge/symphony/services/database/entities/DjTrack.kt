package io.github.zyrouge.symphony.services.database.entities

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "dj_tracks")
data class DjTrack(
    @PrimaryKey val id: String,
    val title: String,
    val frames: Long,
    val bpm: Float,
    val musicalKey: String,
    val processedAt: Long = System.currentTimeMillis(),
) {
    val seconds get() = frames.toFloat() / 44100
    val bytes get() = frames * 16
}
