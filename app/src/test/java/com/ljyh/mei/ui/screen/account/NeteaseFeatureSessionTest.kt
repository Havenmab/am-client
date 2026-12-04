package com.ljyh.mei.ui.screen.account

import com.google.gson.JsonParser
import com.ljyh.mei.source.api.ProviderInstanceId
import com.ljyh.mei.source.shared.OnlineSessionKind
import com.ljyh.mei.source.shared.SourceOnlineParser
import org.junit.Assert.*
import org.junit.Test

class NeteaseFeatureSessionTest {
    @Test fun likedPlaylistArtworkUsesTheSourceMarkerIndependentlyOfTheTitle() {
        val parser = SourceOnlineParser("fixture-source", ProviderInstanceId("installed:fixture"))
        val row = JsonParser.parseString("""{"id":"p","name":"Favorites","trackCount":3}""").asJsonObject
        assertFalse(parser.playlist(row).isLikedPlaylist)
        row.addProperty("isLikedPlaylist", true)
        row.addProperty("name", "Renamed")
        assertTrue(parser.playlist(row).isLikedPlaylist)
        row.addProperty("coverUrl", "https://example.org/cover.jpg")
        assertEquals("https://example.org/cover.jpg", parser.playlist(row).coverUrl)
    }

    @Test fun accountProfileAndDetailReadTheSameMembership() {
        val parser = SourceOnlineParser("fixture-source", ProviderInstanceId("installed:fixture"))
        val profile = JsonParser.parseString("""{"id":"1","nickname":"User","membership":{"label":"VIP"}}""")
        val detail = JsonParser.parseString("""{"profile":$profile}""")
        assertEquals("VIP", parser.profile(profile).membership?.label)
        assertEquals(parser.profile(profile).membership, parser.detail(detail).profile.membership)
        assertNull(parser.profile(profile).membership?.iconUrl)
        val publicProfile = parser.detail(detail).profile
        profile.asJsonObject.add("membership", com.google.gson.JsonNull.INSTANCE)
        assertNull(parser.profile(profile).withDetail(publicProfile).membership)
        profile.asJsonObject.remove("membership")
        val unknown = parser.profile(profile)
        assertEquals(publicProfile.membership, unknown.withDetail(publicProfile).membership)
        assertNull(unknown.withDetail(publicProfile.copy(id = "other")).membership)
    }

    @Test fun sessionStatusReadsOnlyTheNamedProviderResult() {
        val parser = SourceOnlineParser("fixture-source", ProviderInstanceId("installed:fixture"))
        val web = parser.session(JsonParser.parseString("""{"authenticated":true,"kind":"web"}"""))
        assertEquals("fixture-source", web.providerId)
        assertTrue(web.authenticated)
        assertEquals(OnlineSessionKind.Web, web.kind)
        assertEquals(OnlineSessionKind.Mobile, parser.session(JsonParser.parseString("""{"authenticated":true,"kind":"mobile"}""")).kind)
    }

    @Test fun signedOutAndOtherSessionKindsRemainDistinct() {
        val parser = SourceOnlineParser("fixture-source", ProviderInstanceId("installed:fixture"))
        val signedOut = parser.session(JsonParser.parseString("""{"authenticated":false,"kind":"mobile"}"""))
        assertFalse(signedOut.authenticated)
        assertEquals(OnlineSessionKind.None, signedOut.kind)
        val other = parser.session(JsonParser.parseString("""{"authenticated":true,"kind":"oauth"}"""))
        assertEquals(OnlineSessionKind.Other, other.kind)
    }
}
