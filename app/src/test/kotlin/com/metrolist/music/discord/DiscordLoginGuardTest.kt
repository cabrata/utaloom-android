package com.metrolist.music.discord

import com.metrolist.music.ui.screens.settings.integrations.isAllowedDiscordWebUrl
import com.metrolist.music.ui.screens.settings.integrations.isDiscordTokenShape
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordLoginGuardTest {

    @Test
    fun isAllowedDiscordWebUrl_allowsOnlyDiscordDomains() {
        assertTrue(isAllowedDiscordWebUrl("https://discord.com/login"))
        assertTrue(isAllowedDiscordWebUrl("https://ptb.discord.com/channels/@me"))
        assertTrue(isAllowedDiscordWebUrl("https://discordapp.com/app"))
        assertFalse(isAllowedDiscordWebUrl(null))
        assertFalse(isAllowedDiscordWebUrl("https://evil-discord.com/login"))
        assertFalse(isAllowedDiscordWebUrl("https://discord.com.attacker.example/login"))
        assertFalse(isAllowedDiscordWebUrl("javascript:alert(1)"))
    }

    @Test
    fun isDiscordTokenShape_validatesTokenStructure() {
        assertTrue(isDiscordTokenShape("MTI3MTI3MzIyNTEyMDEyNTA0MA.G1aBcD.XyZ0123456789_abcdefghijk"))
        assertTrue(isDiscordTokenShape("\"mfa.abcdefghijklmnopqrstuvwxyz0123456789_-\""))
        assertFalse(isDiscordTokenShape(""))
        assertFalse(isDiscordTokenShape("null"))
        assertFalse(isDiscordTokenShape("short-token"))
        assertFalse(isDiscordTokenShape("invalid token with spaces.abc.def"))
    }
}
