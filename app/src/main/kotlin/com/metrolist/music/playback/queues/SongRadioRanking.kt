package com.metrolist.music.playback.queues

import com.metrolist.music.models.MediaMetadata

internal data class RadioSignals(
    val relatedIds: Set<String> = emptySet(),
    val playCounts: Map<String, Int> = emptyMap(),
    val togetherCounts: Map<String, Int> = emptyMap(),
    val skippedIds: Set<String> = emptySet(),
)

internal fun rankSongRadio(
    seed: MediaMetadata,
    candidates: List<MediaMetadata>,
    recentIds: Set<String> = emptySet(),
    likedIds: Set<String> = emptySet(),
    favoriteArtistIds: Set<String> = emptySet(),
    previous: MediaMetadata = seed,
    signals: RadioSignals = RadioSignals(),
): List<MediaMetadata> {
    val seedArtists = seed.artistIds()
    val seedKey = seed.recordingKey()
    // ponytail: related-track links and co-listens proxy similarity until audio embeddings are available.
    val remaining = candidates.filterNot { it.id == seed.id || (seedKey != null && it.recordingKey() == seedKey) }
        .distinctBy { it.id }
        .mapIndexed { index, song ->
            val artists = song.artistIds()
            val together = signals.togetherCounts[song.id] ?: 0
            val plays = signals.playCounts[song.id] ?: 0
            val similarity = maxOf(
                if (song.id in signals.relatedIds) 30 else 0,
                if (seed.album != null && seed.album.id == song.album?.id) 28 else 0,
                if (artists.any { it in seedArtists }) 18 else 0,
                together.coerceAtMost(3) * 8,
            )
            val familiarity = if (similarity > 0) plays.coerceAtMost(5) * 3 else 0
            val score = similarity + familiarity - (index / 2).coerceAtMost(12) +
                (if (artists.any { it in favoriteArtistIds }) 3 else 0) +
                (if (song.id in likedIds) 4 else 0) -
                (if (song.id in recentIds) if (plays >= 2 && similarity > 0) 3 else 8 else 0) -
                (if (song.id in signals.skippedIds) 65 else 0)
            Triple(song, artists, score)
        }.sortedByDescending { it.third }.distinctBy { it.first.recordingKey() ?: it.first.id }.toMutableList()

    var previousArtists = previous.artistIds()
    return buildList(remaining.size) {
        while (remaining.isNotEmpty()) {
            val first = remaining.first()
            val alternative = if (first.second.any { it in previousArtists }) {
                remaining.indexOfFirst { (_, artists, score) ->
                    score >= first.third - 8 && artists.isNotEmpty() && artists.none { it in previousArtists }
                }
            } else -1
            val (song, artists) = remaining.removeAt(alternative.coerceAtLeast(0))
            add(song)
            previousArtists = artists
        }
    }
}

private fun MediaMetadata.artistIds(): Set<String> = artists.mapNotNull { it.id }.toSet()

private val recordingWords = Regex("[^\\p{L}\\p{N}]+")

internal fun MediaMetadata.recordingKey(): String? {
    val artist = artists.firstOrNull() ?: return null
    val normalized = title.lowercase().replace(recordingWords, " ").trim()
    return normalized.takeIf { it.isNotEmpty() }?.let { "${artist.id ?: artist.name.lowercase()}:$it" }
}
