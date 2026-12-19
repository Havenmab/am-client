package com.ljyh.mei.source.apple.web

import com.google.gson.Gson
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The mapper decides which id a row opens with, and both halves of that decision have bitten before:
 * the artwork template was read one level too deep (every cover empty), and a library row kept its own
 * key ("p.…") because the catalog id the payload carried in its `catalog` relationship was ignored
 * (every library album answered "no audio resource").
 */
class AppleMusicMapperTest {
    private val mapper = AppleMusicMapper()
    private val gson = Gson()

    @Test fun trackArtworkTemplateIsResolved() {
        val track = mapper.track(gson.fromJson(TRACK, JsonObject::class.java))

        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/Music/300x300bb.jpg", track?.artworkUrl)
    }

    @Test fun albumWithoutArtworkHasNoUrl() {
        val album = mapper.album(gson.fromJson(ALBUM_WITHOUT_ARTWORK, JsonObject::class.java))

        assertEquals("", album?.artworkUrl)
    }

    @Test fun libraryAlbumOpensThroughItsCatalogTwin() {
        val album = mapper.album(gson.fromJson(LIBRARY_ALBUM_WITH_TWIN, JsonObject::class.java))

        assertEquals("1440857782", album?.ref?.albumId)
    }

    @Test fun libraryAlbumKeepsItsOwnKeyWithoutACatalogIdentity() {
        val album = mapper.album(gson.fromJson(LIBRARY_ALBUM_WITHOUT_TWIN, JsonObject::class.java))

        assertEquals("p.5Yf3e7k2Q", album?.ref?.albumId)
    }

    @Test fun trackCarriesTheLyricsFlag() {
        val withLyrics = mapper.track(gson.fromJson(TRACK, JsonObject::class.java))
        val withoutLyrics = mapper.track(gson.fromJson(TRACK_WITHOUT_LYRICS, JsonObject::class.java))

        assertEquals(true, withLyrics?.hasLyrics)
        assertEquals(false, withoutLyrics?.hasLyrics)
    }

    @Test fun libraryKeyIsToldApartFromACatalogId() {
        assertTrue(isAppleLibraryKey("p.5Yf3e7k2Q"))
        assertTrue(isAppleLibraryKey("i.6d5B0b2b2b2b"))
        assertFalse(isAppleLibraryKey("1440857781"))
        assertFalse(isAppleLibraryKey("pl.f4d106fedfbd2e3b"))
    }

    @Test fun artistMotionKeepsBothPreviewsAndTheirOwnColors() {
        val artist = artistWith("""
            "editorialVideo": {
                "motionArtistSquare1x1": {
                    "video":"https://example.com/square.m3u8",
                    "previewFrame":{"url":"https://example.com/{w}x{h}{c}.{f}","bgColor":"0f6b88"}
                },
                "motionArtistWide16x9": {
                    "video":"https://example.com/wide.m3u8",
                    "previewFrame":{"url":"https://example.com/{w}x{h}bb.jpg","bgColor":"2D8095"}
                }
            },
            "editorialArtwork":{"vipSquare":{"bgColor":"221133"}}
        """)
        assertEquals("https://example.com/square.m3u8", artist.squareMotion?.videoUrl)
        assertEquals("https://example.com/3840x3840bb.jpg", artist.squareMotion?.previewUrl)
        assertEquals(0x0f6b88, artist.squareMotion?.backgroundRgb)
        assertEquals("https://example.com/wide.m3u8", artist.wideMotion?.videoUrl)
        assertEquals("https://example.com/3840x2160bb.jpg", artist.wideMotion?.previewUrl)
        assertEquals(0x2d8095, artist.wideMotion?.backgroundRgb)
    }

    @Test fun artistMotionFallsBackByShapeAndReadsNestedHeroArtwork() {
        val artist = artistWith("""
            "editorialVideo": {
                "motionArtistSquare1x1":{"video":"https://example.com/a.m3u8","previewFrame":{"bgColor":"broken"}},
                "motionArtistWide16x9":{"video":"https://example.com/b.m3u8"}
            },
            "editorialArtwork":{"vipSquare":{"bgColor":"#abcdef","url":"https://example.com/cover.jpg"}},
            "hero":[{"content":[{},{"artwork":{"bgColor":"070706","url":"https://example.com/hero.jpg"}}]}]
        """)
        assertEquals(0xabcdef, artist.squareMotion?.backgroundRgb)
        assertEquals("https://example.com/cover.jpg", artist.squareMotion?.previewUrl)
        assertEquals(0x070706, artist.wideMotion?.backgroundRgb)
        assertEquals("https://example.com/hero.jpg", artist.wideMotion?.previewUrl)
    }

    @Test fun artistMotionDoesNotRequirePreviewOrSubstituteOtherVideoShapes() {
        val artist = artistWith("""
            "editorialVideo": {
                "motionArtistSquare1x1":{"video":"https://example.com/square.m3u8"},
                "motionArtistWide16x9":{"video":"http://example.com/insecure.m3u8"},
                "motionArtistFullscreen16x9":{"video":"https://example.com/other.m3u8"}
            }
        """)
        assertEquals("https://example.com/square.m3u8", artist.squareMotion?.videoUrl)
        assertNull(artist.squareMotion?.previewUrl)
        assertNull(artist.squareMotion?.backgroundRgb)
        assertNull(artist.wideMotion)
    }

    @Test fun staticArtistRetainsItsPortrait() {
        val artist = artistWith(""""artwork":{"url":"https://example.com/image.jpg"}""")
        assertEquals("https://example.com/image.jpg", artist.artworkUrl)
        assertNull(artist.squareMotion)
        assertNull(artist.wideMotion)
    }

    private fun artistWith(fields: String) = requireNotNull(mapper.artist(gson.fromJson(
        """{"id":"123","type":"artists","attributes":{"name":"Artist",$fields}}""",
        JsonObject::class.java,
    )))

    private companion object {
        const val TRACK = """{"id":"1440857781","type":"songs","attributes":{"name":"Song","artistName":"Artist","durationInMillis":1000,"hasLyrics":true,"artwork":{"url":"https://is1-ssl.mzstatic.com/image/thumb/Music/{w}x{h}bb.{f}"}}}"""
        const val TRACK_WITHOUT_LYRICS = """{"id":"1440857785","type":"songs","attributes":{"name":"Noise","artistName":"Artist","durationInMillis":1000,"hasLyrics":false}}"""
        const val ALBUM_WITHOUT_ARTWORK = """{"id":"1440857782","type":"albums","attributes":{"name":"Album"}}"""
        const val LIBRARY_ALBUM_WITH_TWIN = """{"id":"p.5Yf3e7k2Q","type":"library-albums","attributes":{"name":"Album"},"relationships":{"catalog":{"data":[{"id":"1440857782","type":"albums"}]}}}"""
        const val LIBRARY_ALBUM_WITHOUT_TWIN = """{"id":"p.5Yf3e7k2Q","type":"library-albums","attributes":{"name":"Album","playParams":{"id":"p.5Yf3e7k2Q","isLibrary":true,"kind":"album"}}}"""
    }
}
