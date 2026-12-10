/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queues

import androidx.media3.common.MediaItem
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.BrowseEndpoint
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.utils.reportException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDateTime

class YouTubeQueue(
    private var endpoint: WatchEndpoint,
    override val preloadItem: MediaMetadata? = null,
    private val radioSeed: MediaMetadata? = null,
) : Queue {
    private var continuation: String? = null
    private var retryCount = 0
    private val maxRetries = 3
    private val pageMutex = Mutex()
    private val seenRadioIds = mutableSetOf<String>()
    private val seenRecordings = mutableSetOf<String>()
    private var relatedIds = emptySet<String>()
    private var lastRadioTrack = radioSeed
    private var radioDatabase: MusicDatabase? = null
    private var skippedIds: () -> Set<String> = { emptySet() }

    internal fun useRadioHistory(database: MusicDatabase, skips: () -> Set<String>) {
        if (radioSeed == null) return
        radioDatabase = database
        skippedIds = skips
    }

    private suspend fun rankRadio(
        candidates: List<MediaMetadata>,
        relatedEndpoint: BrowseEndpoint? = null,
        initial: Boolean = false,
    ): List<MediaMetadata> {
        val seed = radioSeed ?: return candidates
        val database = radioDatabase
        val now = LocalDateTime.now()
        val history = try {
            database?.recentRadioEvents(now.minusDays(45)).orEmpty().filterNot { it.song.song.isEpisode }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportException(e)
            emptyList()
        }
        val playCounts = history.groupingBy { it.event.songId }.eachCount()
        val sessions = history.indices.asSequence().filter { history[it].event.songId == seed.id }.map { index ->
            val playedAt = history[index].event.timestamp
            val window = playedAt.minusMinutes(20)..playedAt.plusMinutes(20)
            history.subList((index - 3).coerceAtLeast(0), (index + 4).coerceAtMost(history.size))
                .filter { it.event.songId != seed.id && it.event.timestamp in window }
                .map { it.event.songId }.distinct()
        }.flatten().groupingBy { it }.eachCount()
        val supplemental = if (initial) {
            val cached = try {
                database?.radioRelatedSongs(seed.id).orEmpty()
                    .filterNot { it.song.isEpisode || it.song.isLocal || it.song.isUploaded }.map { it.toMediaMetadata() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportException(e)
                emptyList()
            }
            val related = cached.ifEmpty {
                relatedEndpoint?.let { endpoint ->
                    withTimeoutOrNull(1_500) {
                        YouTube.related(endpoint).getOrThrowUnlessCancelled()?.songs.orEmpty()
                            .filterNot { it.isEpisode }.take(30).map { it.toMediaMetadata() }
                    }
                }.orEmpty()
            }
            relatedIds = related.mapTo(mutableSetOf()) { it.id }
            val seedArtists = seed.artists.mapNotNull { it.id }.toSet()
            val familiar = history.asSequence().map { it.song }.distinctBy { it.id }
                .filter { song ->
                    !song.song.isLocal && !song.song.isUploaded && (playCounts[song.id] ?: 0) >= 2 &&
                        ((sessions[song.id] ?: 0) >= 2 || song.orderedArtists.any { it.id in seedArtists })
                }.sortedByDescending { playCounts[it.id] }.take(12).map { it.toMediaMetadata() }.toList()
            related + familiar
        } else emptyList()
        val unseen = (candidates + supplemental).filterNot {
            it.isEpisode || it.id == seed.id || it.id in seenRadioIds || it.recordingKey() in seenRecordings
        }.distinctBy { it.id }
        if (unseen.isEmpty()) return emptyList()
        val liked = try {
            database?.likedRadioSongIds(unseen.map { it.id }).orEmpty().toSet()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportException(e)
            emptySet()
        }
        val recent = history.filter { it.event.timestamp >= now.minusHours(24) }
            .mapTo(mutableSetOf()) { it.event.songId }
        val favoriteArtists = history.flatMap { play ->
            play.song.orderedArtists.distinctBy { it.id }.map { it.id to play.event.playTime }
        }.groupingBy { it.first }.fold(0L) { total, (_, time) -> total + time }
            .entries.sortedByDescending { it.value }.take(5).mapTo(mutableSetOf()) { it.key }
        val signals = RadioSignals(relatedIds, playCounts, sessions, skippedIds())
        return rankSongRadio(seed, unseen, recent, liked, favoriteArtists, lastRadioTrack ?: seed, signals).also { ranked ->
            ranked.mapTo(seenRadioIds) { it.id }
            ranked.mapNotNullTo(seenRecordings) { it.recordingKey() }
            ranked.lastOrNull()?.let { lastRadioTrack = it }
        }
    }

    private fun <T> Result<T>.getOrThrowUnlessCancelled(): T? = getOrElse {
        if (it is CancellationException) throw it
        null
    }

    private class EmptyRadioQueueException : IllegalStateException()

    override suspend fun getInitialStatus(): Queue.Status {
        return withContext(IO) {
            var lastException: Throwable? = null

            if (endpoint.videoId != null && endpoint.playlistId == null) {
                endpoint = WatchEndpoint(
                    videoId = endpoint.videoId,
                    playlistId = "RDAMVM${endpoint.videoId}"
                )
            }

            val isRadioRequest =
                endpoint.playlistId?.startsWith("RDAMVM") == true ||
                (endpoint.videoId != null && endpoint.playlistId == null)

            for (attempt in 0..maxRetries) {
                try {
                    val nextResult = YouTube.next(endpoint, continuation).getOrThrow()
                    
                    var items = nextResult.items
                    val relEndpoint = nextResult.relatedEndpoint
                    
                    if (isRadioRequest && continuation == null && items.size <= 1) {
                        if (endpoint.playlistId?.startsWith("RDAMVM") == true) {
                            throw EmptyRadioQueueException()
                        } else if (relEndpoint != null && radioSeed == null) {
                            val relatedPage = YouTube.related(relEndpoint).getOrNull()
                            if (relatedPage != null && relatedPage.songs.isNotEmpty()) {
                                val relatedSongs = relatedPage.songs.filter { it.id != endpoint.videoId }
                                items = items + relatedSongs
                            }
                        }
                    }

                    if (radioSeed != null) {
                        seenRadioIds.clear()
                        seenRecordings.clear()
                        lastRadioTrack = radioSeed
                        val ranked = rankRadio(items.map { it.toMediaMetadata() }, relEndpoint, initial = true)
                        endpoint = nextResult.endpoint
                        continuation = nextResult.continuation
                        retryCount = 0
                        return@withContext Queue.Status(
                            title = nextResult.title,
                            items = (listOf(radioSeed) + ranked).map { it.toMediaItem() },
                            mediaItemIndex = 0,
                        )
                    }
                    endpoint = nextResult.endpoint
                    continuation = nextResult.continuation
                    retryCount = 0
                    return@withContext Queue.Status(
                        title = nextResult.title,
                        items = items.map { it.toMediaItem() },
                        mediaItemIndex = nextResult.currentIndex ?: 0,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastException = e
                    if (
                        e is EmptyRadioQueueException &&
                        endpoint.playlistId?.startsWith("RDAMVM") == true &&
                        endpoint.videoId != null
                    ) {
                        endpoint = WatchEndpoint(videoId = endpoint.videoId)
                        // It will loop again and try with just videoId
                    }
                }
            }
            throw lastException ?: Exception("Failed to get initial status")
        }
    }

    override fun hasNextPage(): Boolean = continuation != null

    override suspend fun nextPage(): List<MediaItem> = withContext(IO) {
        pageMutex.withLock {
            if (continuation == null) return@withLock emptyList()
            var lastException: Throwable? = null

            for (attempt in 0..maxRetries) {
                try {
                    val nextResult = YouTube.next(endpoint, continuation).getOrThrow()
                    val ranked = if (radioSeed == null) {
                        nextResult.items.map { it.toMediaItem() }
                    } else {
                        rankRadio(nextResult.items.map { it.toMediaMetadata() }).map { it.toMediaItem() }
                    }
                    endpoint = nextResult.endpoint
                    continuation = nextResult.continuation
                    retryCount = 0
                    if (ranked.isNotEmpty() || radioSeed == null || continuation == null) return@withLock ranked
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastException = e
                    retryCount++
                    if (retryCount >= maxRetries) {
                        continuation = null // Stop trying to load more
                    }
                }
            }
            lastException?.let { throw it }
            emptyList()
        }
    }

    companion object {
        /**
         * Creates a radio queue based on a song.
         * Explicitly requests the RDAMVM playlist to trigger automotive/radio mixing.
         */
        fun radio(song: MediaMetadata, preload: Boolean = true): YouTubeQueue {
            return YouTubeQueue(
                WatchEndpoint(
                    videoId = song.id,
                    playlistId = "RDAMVM${song.id}"
                ),
                preloadItem = song.takeIf { preload },
                radioSeed = song.takeUnless { it.isEpisode },
            )
        }
    }
}
