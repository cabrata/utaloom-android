package com.metrolist.music.playback.queues

import com.metrolist.music.models.MediaMetadata
import org.junit.Assert.assertEquals
import org.junit.Test

class SongRadioRankingTest {
    private val seed = song("seed", "seed-artist")

    @Test
    fun `preserves YouTube order without ranking signals`() {
        val candidates = listOf(song("third"), song("first"), song("second"))

        assertEquals(candidates.ids(), rankSongRadio(seed, candidates).ids())
    }

    @Test
    fun `boosts a nearby seed artist track when the previous artist differs`() {
        val candidates = listOf(song("other", "other-artist"), song("related", "seed-artist"))

        val ranked = rankSongRadio(seed, candidates, previous = song("previous", "previous-artist"))

        assertEquals(listOf("related", "other"), ranked.ids())
    }

    @Test
    fun `boosts a nearby favorite artist track`() {
        val candidates = listOf(song("other", "other-artist"), song("favorite", "favorite-artist"))

        val ranked = rankSongRadio(seed, candidates, favoriteArtistIds = setOf("favorite-artist"))

        assertEquals(listOf("favorite", "other"), ranked.ids())
    }

    @Test
    fun `boosts a nearby liked track`() {
        val candidates = listOf(song("other"), song("liked"))

        val ranked = rankSongRadio(seed, candidates, likedIds = setOf("liked"))

        assertEquals(listOf("liked", "other"), ranked.ids())
    }

    @Test
    fun `demotes a recently played track without dropping it`() {
        val candidates = listOf(song("recent"), song("other"))

        val ranked = rankSongRadio(seed, candidates, recentIds = setOf("recent"))

        assertEquals(listOf("other", "recent"), ranked.ids())
    }

    @Test
    fun `separates adjacent tracks by the same artist when a nearby alternative exists`() {
        val candidates = listOf(song("first", "shared"), song("second", "shared"), song("other", "different"))

        assertEquals(listOf("first", "other", "second"), rankSongRadio(seed, candidates).ids())
        val ranked = rankSongRadio(seed, candidates, previous = song("previous", "shared"))
        assertEquals(listOf("other", "first", "second"), ranked.ids())
    }

    @Test
    fun `removes the seed and duplicate tracks by ID`() {
        val track = song("track")
        val candidates = listOf(seed.copy(title = "Seed from radio"), track, song("other"), track.copy(title = "Duplicate"))

        assertEquals(listOf("track", "other"), rankSongRadio(seed, candidates).ids())
    }

    @Test
    fun `ranks a directly related track above a liked track by a favorite artist`() {
        val candidates = listOf(song("favorite", "favorite-artist"), song("related", "related-artist"))

        val ranked = rankSongRadio(
            seed,
            candidates,
            likedIds = setOf("favorite"),
            favoriteArtistIds = setOf("favorite-artist"),
            signals = RadioSignals(relatedIds = setOf("related")),
        )

        assertEquals(listOf("related", "favorite"), ranked.ids())
    }

    @Test
    fun `ranks a frequently played relevant track above a cold track despite recent play`() {
        val candidates = listOf(song("cold", "seed-artist"), song("frequent", "seed-artist"))

        val ranked = rankSongRadio(
            seed,
            candidates,
            recentIds = setOf("frequent"),
            signals = RadioSignals(playCounts = mapOf("frequent" to 5)),
        )

        assertEquals(listOf("frequent", "cold"), ranked.ids())
    }

    @Test
    fun `boosts a track often played together with the seed`() {
        val candidates = listOf(song("other", "other-artist"), song("together", "together-artist"))

        val ranked = rankSongRadio(seed, candidates, signals = RadioSignals(togetherCounts = mapOf("together" to 3)))

        assertEquals(listOf("together", "other"), ranked.ids())
    }

    @Test
    fun `demotes a skipped track without dropping it`() {
        val candidates = listOf(song("skipped", "seed-artist"), song("other", "seed-artist"))

        val ranked = rankSongRadio(seed, candidates, signals = RadioSignals(skippedIds = setOf("skipped")))

        assertEquals(listOf("other", "skipped"), ranked.ids())
    }

    @Test
    fun `boosts a track from the seed album even when the artists differ`() {
        val album = MediaMetadata.Album(id = "album", title = "Album")
        val candidates = listOf(
            song("other", "other-artist").copy(album = album.copy(id = "other-album")),
            song("album-track", "album-artist").copy(album = album),
        )

        val ranked = rankSongRadio(seed.copy(album = album), candidates)

        assertEquals(listOf("album-track", "other"), ranked.ids())
    }

    @Test
    fun `deduplicates track versions by normalized title and artist rather than ID`() {
        val candidates = listOf(
            song("original", "artist").copy(title = "Blue Moon"),
            song("cover", "other-artist").copy(title = "Blue Moon"),
            song("duplicate", "artist").copy(title = "  BLUE-MOON!  "),
        )

        assertEquals(listOf("original", "cover"), rankSongRadio(seed, candidates).ids())
    }

    private fun song(id: String, artistId: String? = null) =
        MediaMetadata(
            id = id,
            title = id,
            artists = listOfNotNull(artistId?.let { MediaMetadata.Artist(id = it, name = it) }),
            duration = 180,
        )

    private fun List<MediaMetadata>.ids() = map { it.id }
}
