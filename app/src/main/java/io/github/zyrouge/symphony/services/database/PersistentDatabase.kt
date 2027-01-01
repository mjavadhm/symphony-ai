package io.github.zyrouge.symphony.services.database

import io.github.zyrouge.symphony.services.database.entities.DjTrack
import io.github.zyrouge.symphony.services.database.store.DjTrackStore
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import io.github.zyrouge.symphony.Symphony
import io.github.zyrouge.symphony.services.database.store.PlaylistStore
import io.github.zyrouge.symphony.services.database.entities.PlaybackHistory
import io.github.zyrouge.symphony.services.database.store.PlaybackHistoryStore
import io.github.zyrouge.symphony.services.database.entities.CustomMix
import io.github.zyrouge.symphony.services.database.store.CustomMixStore
import io.github.zyrouge.symphony.services.groove.Playlist
import io.github.zyrouge.symphony.utils.RoomConvertors
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.zyrouge.symphony.services.database.entities.MixContext
import io.github.zyrouge.symphony.services.database.store.MixContextStore
import io.github.zyrouge.symphony.services.database.entities.MixFeedback
import io.github.zyrouge.symphony.services.database.store.MixFeedbackStore
import io.github.zyrouge.symphony.services.database.entities.TrackFlow
import io.github.zyrouge.symphony.services.database.store.TrackFlowStore

import io.github.zyrouge.symphony.services.database.entities.ChatSession
import io.github.zyrouge.symphony.services.database.entities.ChatMessage
import io.github.zyrouge.symphony.services.database.store.ChatStore

@Database(
    entities = [Playlist::class, PlaybackHistory::class, CustomMix::class, MixContext::class, MixFeedback::class, TrackFlow::class, ChatSession::class, ChatMessage::class, DjTrack::class],
    version = 11,
    exportSchema = false
)
@TypeConverters(RoomConvertors::class)
abstract class PersistentDatabase : RoomDatabase() {
    abstract fun playlists(): PlaylistStore
    abstract fun playbackHistory(): PlaybackHistoryStore
    abstract fun customMixes(): CustomMixStore
    abstract fun mixContexts(): MixContextStore
    abstract fun mixFeedback(): MixFeedbackStore
    abstract fun trackFlow(): TrackFlowStore
    abstract fun djTracks(): DjTrackStore
    abstract fun chats(): ChatStore

    companion object {
        val MIGRATION_TELEMETRY_V3 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playback_history ADD COLUMN source TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE playback_history ADD COLUMN audioOutput TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS custom_mixes (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "name TEXT NOT NULL, prompt TEXT NOT NULL, icon TEXT NOT NULL, " +
                    "isBuiltIn INTEGER NOT NULL DEFAULT 0, trackCount INTEGER NOT NULL DEFAULT 25, " +
                    "sortOrder INTEGER NOT NULL DEFAULT 0)"
                )
            }
        }

        val MIGRATION_MIXES_V2 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS mix_contexts (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "name TEXT NOT NULL, icon TEXT NOT NULL, " +
                        "startHour INTEGER NOT NULL, endHour INTEGER NOT NULL, " +
                        "enabled INTEGER NOT NULL DEFAULT 1)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS mix_feedback (" +
                        "songId TEXT PRIMARY KEY NOT NULL, " +
                        "title TEXT NOT NULL, artist TEXT NOT NULL, " +
                        "liked INTEGER NOT NULL, updatedAt INTEGER NOT NULL)"
                )
            }
        }

        val MIGRATION_FLOW_V1 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS track_flow (" +
                            "songId TEXT PRIMARY KEY NOT NULL, " +
                            "headEnergy REAL NOT NULL, headCentroid REAL NOT NULL, " +
                            "headRolloff REAL NOT NULL, headOnset REAL NOT NULL, " +
                            "tailEnergy REAL NOT NULL, tailCentroid REAL NOT NULL, " +
                            "tailRolloff REAL NOT NULL, tailOnset REAL NOT NULL, " +
                            "analyzedAt INTEGER NOT NULL)"
                )
            }
        }

        val MIGRATION_MIX_PROMPTS_V1 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE custom_mixes ADD COLUMN description TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE custom_mixes ADD COLUMN prompts TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        val MIGRATION_CHAT_V1 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS chat_sessions (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS chat_messages (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "sessionId INTEGER NOT NULL, " +
                        "kind TEXT NOT NULL, text TEXT NOT NULL, " +
                        "prompts TEXT NOT NULL DEFAULT '', " +
                        "songIds TEXT NOT NULL DEFAULT '', " +
                        "createdAt INTEGER NOT NULL)"
                )
            }
        }

        val MIGRATION_BACKUP_MOOD_SIGNAL = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playback_history ADD COLUMN restoredMoodSignal REAL")
            }
        }

        val MIGRATION_DJ_TRACKS = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS dj_tracks (" +
                        "id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, frames INTEGER NOT NULL, " +
                        "bpm REAL NOT NULL, musicalKey TEXT NOT NULL, processedAt INTEGER NOT NULL)"
                )
            }
        }

        fun create(symphony: Symphony) = Room
            .databaseBuilder(
                symphony.applicationContext,
                PersistentDatabase::class.java,
                "persistent"
            )
            .addMigrations(
                MIGRATION_TELEMETRY_V3,
                MIGRATION_MIXES_V2,
                MIGRATION_FLOW_V1,
                MIGRATION_MIX_PROMPTS_V1,
                MIGRATION_CHAT_V1,
                MIGRATION_BACKUP_MOOD_SIGNAL,
                MIGRATION_DJ_TRACKS,
            )
            .fallbackToDestructiveMigration()
            .build()
    }
}
