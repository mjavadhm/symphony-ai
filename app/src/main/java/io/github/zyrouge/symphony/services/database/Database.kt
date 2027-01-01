package io.github.zyrouge.symphony.services.database

import io.github.zyrouge.symphony.Symphony
import io.github.zyrouge.symphony.services.database.store.ArtworkCacheStore
import io.github.zyrouge.symphony.services.database.store.LyricsCacheStore

class Database(symphony: Symphony) {
    private val cache = CacheDatabase.create(symphony)
    private val persistent = PersistentDatabase.create(symphony)

    val artworkCache = ArtworkCacheStore(symphony)
    val lyricsCache = LyricsCacheStore(symphony)
    val songCache get() = cache.songs()
    val playlists get() = persistent.playlists()
    val playbackHistory get() = persistent.playbackHistory()
    val customMixes get() = persistent.customMixes()
    val mixContexts get() = persistent.mixContexts()
    val mixFeedback get() = persistent.mixFeedback()
    val trackFlow get() = persistent.trackFlow()
    val djTracks get() = persistent.djTracks()
    val chats get() = persistent.chats()
}
