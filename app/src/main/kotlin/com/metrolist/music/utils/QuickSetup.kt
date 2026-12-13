package com.metrolist.music.utils

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import com.metrolist.music.constants.AccountNameKey
import com.metrolist.music.constants.HomeArtistsKey
import com.metrolist.music.constants.HomeNicknameKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.LastSeenVersionKey
import com.metrolist.music.constants.ListenTogetherUsernameKey
import com.metrolist.music.constants.OfflineModeKey
import com.metrolist.music.constants.QuickSetupDoneKey
import com.metrolist.music.constants.SimpMusicMigrationDoneKey
import com.metrolist.music.constants.VideoThumbnailMigrationDoneKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal fun needsQuickSetup(prefs: Preferences): Boolean {
    prefs[QuickSetupDoneKey]?.let { return !it }
    return prefs[LastSeenVersionKey].isNullOrBlank() && prefs[SimpMusicMigrationDoneKey] != true &&
        prefs[VideoThumbnailMigrationDoneKey] != true && prefs[AccountNameKey].isNullOrBlank() &&
        prefs[InnerTubeCookieKey].isNullOrBlank() && prefs[HomeNicknameKey] == null && prefs[HomeArtistsKey] == null
}

internal fun Preferences.setupName(): String =
    this[ListenTogetherUsernameKey]?.takeIf { it.isNotBlank() } ?: this[HomeNicknameKey].orEmpty()

internal fun Preferences.offerSetupLogin(firstRun: Boolean): Boolean =
    firstRun && this[OfflineModeKey] != true && this[InnerTubeCookieKey].isNullOrBlank()

internal fun MutablePreferences.completeQuickSetup(nickname: String?, artists: Map<String, String>? = null) {
    nickname?.trim()?.let { name ->
        if (name != setupName() || this[HomeNicknameKey] == null || this[ListenTogetherUsernameKey] == null) {
            this[HomeNicknameKey] = name
            this[ListenTogetherUsernameKey] = name
        }
    }
    if (artists != null) this[HomeArtistsKey] = encodeHomeArtists(artists)
    this[QuickSetupDoneKey] = true
}

private val artistId = Regex("UC[A-Za-z0-9_-]+")

internal fun isSetupArtist(id: String, name: String) = artistId.matches(id) && name.isNotBlank()

internal fun encodeHomeArtists(artists: Map<String, String>): String = Json.encodeToString(artists)

internal fun decodeHomeArtists(value: String?): Map<String, String> {
    if (value.isNullOrBlank()) return emptyMap()
    return try {
        Json.decodeFromString<Map<String, String>>(value).filter { (id, name) -> isSetupArtist(id, name) }
    } catch (_: IllegalArgumentException) {
        emptyMap()
    }
}
