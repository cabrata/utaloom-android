package com.metrolist.music.viewmodels

import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.innertube.pages.ArtistPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

internal data class ArtistMixRequest(
    val artists: Set<String>,
    val hideExplicit: Boolean,
    val hideVideos: Boolean,
    val pausedHistory: Boolean,
) {
    fun accepts(song: SongItem): Boolean = song.id.isNotBlank() && song.title.isNotBlank() &&
        !song.isEpisode && song.uploadEntityId == null && !(hideExplicit && song.explicit) &&
        !(hideVideos && song.isVideoSong)
}

internal data class HomeArtistMix(val songs: List<SongItem> = emptyList(), val loading: Boolean = false, val failed: Boolean = false)

// Sample a few artists per refresh, not one network request per saved favorite.
internal suspend fun loadArtistMix(
    request: ArtistMixRequest,
    history: List<SongItem>,
    blockedIds: Set<String>,
    artist: suspend (String) -> Result<ArtistPage> = { YouTube.artist(it) },
    radio: suspend (WatchEndpoint) -> Result<List<SongItem>> = { endpoint -> YouTube.next(endpoint).map { it.items } },
): List<SongItem> = coroutineScope {
    val pages = request.artists.shuffled().take(3).map { id ->
        async { mixResult { artist(id) } }
    }.awaitAll().filterNotNull()
    if (request.artists.isEmpty()) return@coroutineScope emptyList()
    check(pages.isNotEmpty()) { "No artist pages available" }

    val favorites = pages.map { page ->
        page.sections.flatMap { it.items }.filterIsInstance<SongItem>()
            .filter { request.accepts(it) && it.id !in blockedIds }.shuffled()
    }
    val endpoint = pages.firstNotNullOfOrNull { it.artist.radioEndpoint }
        ?: favorites.firstNotNullOfOrNull { it.firstOrNull() }?.let { WatchEndpoint(videoId = it.id) }
    val related = endpoint?.let { mixResult { radio(it) } }.orEmpty()
        .filterNot { song -> song.artists.any { it.id in request.artists } }
        .filter { request.accepts(it) && it.id !in blockedIds }
    if (favorites.all { it.isEmpty() } && related.isEmpty()) return@coroutineScope emptyList()
    val familiar = if (request.pausedHistory) emptyList() else history
    val seenIds = blockedIds.toMutableSet()
    val recordings = mutableSetOf<Pair<String, String>>()
    val seeds = favorites.map { it.iterator() }
    val discovery = related.iterator()
    val past = familiar.iterator()
    fun next(items: Iterator<SongItem>): SongItem? {
        for (song in items) {
            if (!request.accepts(song) || !seenIds.add(song.id)) continue
            val lead = song.artists.firstOrNull()
            if (lead != null && !recordings.add((lead.id ?: lead.name.lowercase()) to song.title.trim().lowercase())) continue
            return song
        }
        return null
    }
    buildList {
        // Alternate favorite artists and leave slots for both discovery and listening history.
        var turn = 0
        while (size < 16) {
            val favorite = seeds.indices.firstNotNullOfOrNull { next(seeds[turn++ % seeds.size]) }
            val other = if (size % 4 < 2) next(discovery) ?: next(past) else next(past) ?: next(discovery)
            if (favorite == null && other == null) break
            if (favorite != null) add(favorite)
            if (other != null && size < 16) add(other)
        }
    }
}

private suspend fun <T> mixResult(fetch: suspend () -> Result<T>): T? = try {
    withTimeoutOrNull(5_000) { fetch().getOrThrow() }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
