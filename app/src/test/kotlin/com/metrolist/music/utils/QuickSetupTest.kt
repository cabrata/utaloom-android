package com.metrolist.music.utils

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.metrolist.music.constants.HomeArtistsKey
import com.metrolist.music.constants.HomeNicknameKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.ListenTogetherUsernameKey
import com.metrolist.music.constants.OfflineModeKey
import com.metrolist.music.constants.QuickSetupDoneKey
import com.metrolist.music.constants.YtmSyncKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickSetupTest {
    @Test
    fun `only offer login on a fresh online setup without an account`() {
        val prefs = mutablePreferencesOf()
        assertTrue(prefs.offerSetupLogin(firstRun = true))
        assertFalse(prefs.offerSetupLogin(firstRun = false))
        prefs[OfflineModeKey] = true
        assertFalse(prefs.offerSetupLogin(firstRun = true))
        prefs[OfflineModeKey] = false
        prefs[InnerTubeCookieKey] = "present"
        assertFalse(prefs.offerSetupLogin(firstRun = true))
    }

    @Test
    fun `guest selections personalize home and listen together without an account`() {
        val prefs = mutablePreferencesOf()
        val artists = mapOf("UCa" to "A", "UCb" to "B")
        prefs.completeQuickSetup("  Aki  ", artists)
        assertEquals("Aki", prefs[HomeNicknameKey])
        assertEquals("Aki", prefs[ListenTogetherUsernameKey])
        assertEquals(artists, decodeHomeArtists(prefs[HomeArtistsKey]))
        assertNull(prefs[InnerTubeCookieKey])
        assertFalse(needsQuickSetup(prefs))
    }

    @Test
    fun `login completes setup without replacing artist picks or sync preferences`() {
        val artists = encodeHomeArtists(mapOf("UCa" to "A"))
        val prefs = mutablePreferencesOf(HomeArtistsKey to artists, YtmSyncKey to false)
        prefs.completeQuickSetup("Kai")
        assertEquals("Kai", prefs.setupName())
        assertEquals("Kai", prefs[HomeNicknameKey])
        assertEquals(artists, prefs[HomeArtistsKey])
        assertEquals(false, prefs[YtmSyncKey])
        assertFalse(needsQuickSetup(prefs))
    }

    @Test
    fun `skipping setup does not save a draft`() {
        val prefs = mutablePreferencesOf(QuickSetupDoneKey to false)
        prefs.completeQuickSetup(null)
        assertFalse(needsQuickSetup(prefs))
        assertNull(prefs[HomeNicknameKey])
        assertNull(prefs[ListenTogetherUsernameKey])
        assertNull(prefs[HomeArtistsKey])
    }

    @Test
    fun `editing only artists keeps separate existing names and clearing the name clears both`() {
        val prefs = mutablePreferencesOf(HomeNicknameKey to "Home", ListenTogetherUsernameKey to "Room")
        prefs.completeQuickSetup(prefs.setupName(), emptyMap())
        assertEquals("Home", prefs[HomeNicknameKey])
        assertEquals("Room", prefs[ListenTogetherUsernameKey])
        prefs.completeQuickSetup(" ")
        assertEquals("", prefs[HomeNicknameKey])
        assertEquals("", prefs[ListenTogetherUsernameKey])
    }
}
