package app.tubereway

import app.tubereway.update.Updater
import app.tubereway.yt.Yt
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesUpdateTest {
    // Shapes copied from YouTube's answers of 12-05 (search with the playlist filter, browse VL<id>).
    private fun listLockup(type: String, id: String, title: String, badge: String) = """
        {"lockupViewModel":{"contentType":"$type","contentId":"$id",
          "contentImage":{"collectionThumbnailViewModel":{"primaryThumbnail":{"thumbnailViewModel":{
            "image":{"sources":[{"url":"https://i.ytimg.com/a.jpg"},{"url":"https://i.ytimg.com/b.jpg"}]},
            "overlays":[{"thumbnailOverlayBadgeViewModel":{"thumbnailBadges":[{"thumbnailBadgeViewModel":{"text":"$badge"}}]}}]}}}},
          "metadata":{"lockupMetadataViewModel":{"title":{"content":"$title"},
            "metadata":{"contentMetadataViewModel":{"metadataRows":[{"metadataParts":[{"text":{"content":"Televika"}}]}]}}}}}}"""

    private fun videoLockup(id: String, title: String) = """
        {"lockupViewModel":{"contentType":"LOCKUP_CONTENT_TYPE_VIDEO","contentId":"$id",
          "metadata":{"lockupMetadataViewModel":{"title":{"content":"$title"}}}}}"""

    @Test fun `playlists and series are read from a playlist search, single-video lists are dropped`() {
        val j = JSONObject("""{"contents":[${listLockup("LOCKUP_CONTENT_TYPE_SHOW", "PLshow", "سریال جیران", "267 قسمت")},
            ${listLockup("LOCKUP_CONTENT_TYPE_PLAYLIST", "PLlist", "جیران", "۱۲ ویدیو")},
            ${listLockup("LOCKUP_CONTENT_TYPE_PLAYLIST", "PLone", "تک", "1 ویدیو")},
            ${videoLockup("aqz-KE-bpKQ", "یک ویدیو")}]}""")
        val got = Yt.parseLists(j)
        assertEquals(listOf("PLshow", "PLlist"), got.map { it.id })
        assertTrue(got.all { it.list })
        assertEquals("267 قسمت", got[0].length)
        assertEquals("Televika", got[0].author)
        assertEquals("https://i.ytimg.com/b.jpg", got[0].thumb)
    }

    @Test fun `a playlist page gives its episodes in order and the next page token`() {
        val j = JSONObject("""{"contents":[${videoLockup("aaaaaaaaaa1", "قسمت 1")},${videoLockup("aaaaaaaaaa2", "قسمت 2")},
            {"continuationItemViewModel":{"trigger":"X","continuationCommand":{"innertubeCommand":{"continuationCommand":{"token":"NEXT"}}}}}]}""")
        val (items, next) = Yt.parsePlaylistPage(j)
        assertEquals(listOf("aaaaaaaaaa1", "aaaaaaaaaa2"), items.map { it.id })
        assertEquals("NEXT", next)
        assertNull(Yt.parsePlaylistPage(JSONObject("""{"contents":[${videoLockup("aaaaaaaaaa3", "x")}]}""")).second)
    }

    @Test fun `an episode whose second line is its age shows no view count`() {
        val lv = JSONObject("""{"contentType":"LOCKUP_CONTENT_TYPE_VIDEO","contentId":"aaaaaaaaaa1","metadata":{"lockupMetadataViewModel":{
            "title":{"content":"قسمت 2"},"metadata":{"contentMetadataViewModel":{"metadataRows":[
            {"metadataParts":[{"text":{"content":"Televika"}}]},{"metadataParts":[{"text":{"content":"1 سال پیش"}}]}]}}}}}""")
        assertEquals(0L, Yt.parseLockup("aaaaaaaaaa1", lv).views)
    }

    @Test fun `a restricted-mode answer is recognised in both languages`() {
        assertTrue(Yt.isRestricted("این ویدیو محدود شده است. لطفاً محدودیت‌های سرپرست Google Workspace و/یا سرپرست شبکه را بررسی کنید."))
        assertTrue(Yt.isRestricted("This video is restricted. Please check the Google Workspace administrator and/or the network administrator restrictions."))
        assertFalse(Yt.isRestricted("Sign in to confirm you’re not a bot"))
        assertFalse(Yt.isRestricted(null))
    }

    @Test fun `bookmarks keep videos and series through a save`() {
        val items = listOf(app.tubereway.yt.SearchHit("aaaaaaaaaa1", "قسمت 1", "Televika", "47:43", "t", 5),
            app.tubereway.yt.SearchHit("PLshow", "سریال جیران", "Televika", "267 قسمت", "c", 0, list = true))
        val back = app.tubereway.play.Bookmarks.decode(app.tubereway.play.Bookmarks.encode(items))
        assertEquals(items, back)
        assertTrue(back[1].list)
    }

    @Test fun `advanced search filters encode to YouTube's own sp values`() {
        assertEquals("CAMSAggD", Yt.Filters(sort = 3, date = 3).sp())   // the home rows' value
        assertEquals("EgIQAw==", Yt.Filters(type = 3).sp())            // playlists only
        assertNull(Yt.Filters().sp())
        assertTrue(Yt.Filters().isDefault)
    }

    @Test fun `the next page token is read from a search answer`() {
        val j = JSONObject("""{"contents":[{"itemSectionRenderer":{}},{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"PAGE2"}}}}]}""")
        assertEquals("PAGE2", Yt.nextToken(j))
        assertNull(Yt.nextToken(JSONObject("{}")))
    }

    @Test fun `shorts in a search answer are read as videos`() {
        val j = JSONObject("""{"contents":[{"shortsLockupViewModel":{"onTap":{"innertubeCommand":{"reelWatchEndpoint":{"videoId":"66ZZhoh9Kxg"}}},
            "overlayMetadata":{"primaryText":{"content":"Funny"},"secondaryText":{"content":"1.4M views"}}}}]}""")
        val hits = Yt.parseSearch(j)
        assertEquals(listOf("66ZZhoh9Kxg"), hits.map { it.id })
        assertEquals("Funny", hits[0].title)
    }

    @Test fun `update versions compare by number`() {
        assertTrue(Updater.newer("0.9.17", "0.9.16"))
        assertTrue(Updater.newer("v0.10.0", "0.9.16"))
        assertTrue(Updater.newer("1.0", "0.9.99"))
        assertFalse(Updater.newer("0.9.16", "0.9.16"))
        assertFalse(Updater.newer("0.9.9", "0.9.16"))
    }

    @Test fun `the version comes from the latest-release redirect`() {
        assertEquals("0.9.17", Updater.versionFrom("https://github.com/Stanleyhardi99/TubeReway/releases/tag/v0.9.17"))
        assertNull(Updater.versionFrom("https://github.com/Stanleyhardi99/TubeReway/releases"))
        assertNull(Updater.versionFrom(null))
    }
}
