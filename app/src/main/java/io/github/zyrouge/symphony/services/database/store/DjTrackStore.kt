package io.github.zyrouge.symphony.services.database.store

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.github.zyrouge.symphony.services.database.entities.DjTrack

@Dao
interface DjTrackStore {
    @Query("SELECT * FROM dj_tracks ORDER BY processedAt DESC")
    suspend fun all(): List<DjTrack>

    @Query("SELECT * FROM dj_tracks WHERE id = :id")
    suspend fun find(id: String): DjTrack?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(track: DjTrack)

    @Query("DELETE FROM dj_tracks WHERE id = :id")
    suspend fun remove(id: String)
}
