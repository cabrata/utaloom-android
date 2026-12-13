package com.metrolist.music.viewmodels

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.ArtistItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.pages.ArtistPage
import com.metrolist.innertube.pages.ArtistSection
import com.metrolist.music.constants.AccountNameKey
import com.metrolist.music.constants.LastSeenVersionKey
import com.metrolist.music.constants.QuickSetupDoneKey
import com.metrolist.music.utils.decodeHomeArtists
import com.metrolist.music.utils.encodeHomeArtists
import com.metrolist.music.utils.needsQuickSetup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeArtistMixTest {
    private val request = ArtistMixRequest(setOf("UCa", "UCb"), hideExplicit = true, hideVideos = true, pausedHistory = false)

    @Test
    fun `only fresh and unfinished installs show setup`() {
        assertTrue(needsQuickSetup(mutablePreferencesOf()))
        assertTrue(needsQuickSetup(mutablePreferencesOf(QuickSetupDoneKey to false, LastSeenVersionKey to "1")))
        assertFalse(needsQuickSetup(mutablePreferencesOf(QuickSetupDoneKey to true)))
        assertFalse(needsQuickSetup(mutablePreferencesOf(LastSeenVersionKey to "1")))
        assertFalse(needsQuickSetup(mutablePreferencesOf(AccountNameKey to "existing")))
    }

    @Test
    fun `artist preferences keep names intact and ignore invalid seeds`() {
        val artists = mapOf("UCa" to "A, B | C", "UCb" to "音楽")
        assertEquals(artists, decodeHomeArtists(encodeHomeArtists(artists + ("not-a-channel" to "invalid"))))
        assertTrue(decodeHomeArtists("{bad").isEmpty())
    }

    @Test
    fun `both favorites appear with discovery and history but not blocked filtered or duplicate tracks`() = runBlocking {
        val mix = loadArtistMix(
            request,
            history = listOf(song("history"), song("blocked")),
            blockedIds = setOf("blocked"),
            artist = { id -> Result.success(page(id, listOf(song(id, id), song("blocked"), song("explicit").copy(explicit = true)))) },
            radio = { Result.success(listOf(song("video").copy(musicVideoType = "MUSIC_VIDEO_TYPE_OMV"), song("related"), song("related"), song("episode").copy(isEpisode = true))) },
        )
        assertEquals(setOf("UCa", "UCb"), setOf(mix[0].id, mix[2].id))
        assertEquals(listOf("related", "history"), listOf(mix[1].id, mix[3].id))
        assertEquals(4, mix.size)
    }

    @Test
    fun `partial failures keep valid tracks and paused history is not used`() = runBlocking {
        val mix = loadArtistMix(
            request.copy(pausedHistory = true), listOf(song("history")), emptySet(),
            artist = { id -> if (id == "UCa") Result.success(page(id, listOf(song("seed")))) else Result.failure(Exception()) },
            radio = { Result.failure(Exception()) },
        )
        assertEquals(listOf("seed"), mix.map { it.id })
    }

    @Test(expected = CancellationException::class)
    fun `cancelled responses do not publish stale picks`() = runBlocking {
        loadArtistMix(request, emptyList(), emptySet(), artist = { Result.failure(CancellationException()) })
        Unit
    }

    private fun song(id: String, artist: String = "UCother") = SongItem(id, id, listOf(Artist(artist, artist)), thumbnail = "")

    private fun page(id: String, songs: List<SongItem>) = ArtistPage(
        artist = ArtistItem(id, id, null, shuffleEndpoint = null, radioEndpoint = null),
        sections = listOf(ArtistSection("songs", songs, null)),
        description = null,
        subscriberCountText = null,
    )
}
