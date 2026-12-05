package app.tubereway

import app.tubereway.net.Doh
import app.tubereway.net.GoogleOnlyVerifier
import app.tubereway.yt.Yt
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    @Test fun `every link shape gives the id`() {
        for (s in listOf("https://www.youtube.com/watch?v=aqz-KE-bpKQ", "https://youtu.be/aqz-KE-bpKQ?si=x",
            "https://m.youtube.com/watch?feature=share&v=aqz-KE-bpKQ", "https://youtube.com/shorts/aqz-KE-bpKQ",
            "aqz-KE-bpKQ", "نگاه کن https://youtu.be/aqz-KE-bpKQ")) assertEquals(s, "aqz-KE-bpKQ", Yt.videoId(s))
        assertNull(Yt.videoId("گربه بامزه"))
    }

    @Test fun `only Google names pass the certificate check`() {
        for (n in listOf("*.c.docs.google.com", "www.google.com", "*.googlevideo.com", "i.ytimg.com", "youtube.com")) assertTrue(n, GoogleOnlyVerifier.isGoogleName(n))
        for (n in listOf("evil.com", "google.com.evil.com", "notgoogle.com", "googlevideo.com.attacker.net")) assertFalse(n, GoogleOnlyVerifier.isGoogleName(n))
    }

    @Test fun `the total length comes from Content-Range`() {
        assertEquals(12345678L, app.tubereway.net.ChunkedSource.totalFrom("bytes 0-4194303/12345678"))
        assertNull(app.tubereway.net.ChunkedSource.totalFrom(null))
    }

    @Test fun `DoH answer skips the CNAME`() {
        val j = """{"Status":0,"Answer":[{"name":"a","type":5,"data":"b."},{"name":"b","type":1,"data":"173.194.6.138"}]}"""
        assertEquals("173.194.6.138", Doh.parseA(j))
        assertNull(Doh.parseA("""{"Status":3}"""))
    }

    @Test fun `player answer gives streams and the choice prefers one stream with sound`() {
        val j = JSONObject("""{"videoDetails":{"title":"T","author":"A","lengthSeconds":"60"},"streamingData":{
          "formats":[{"itag":18,"url":"u18","mimeType":"video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"","height":360,"bitrate":500000}],
          "adaptiveFormats":[
            {"itag":136,"url":"u136","mimeType":"video/mp4; codecs=\"avc1.4d401f\"","height":720,"bitrate":1500000},
            {"itag":398,"url":"u398","mimeType":"video/mp4; codecs=\"av01.0.08M.08\"","height":720,"bitrate":1900000},
            {"itag":137,"url":"u137","mimeType":"video/mp4; codecs=\"avc1.640028\"","height":1080,"bitrate":3000000},
            {"itag":140,"url":"u140","mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":130000},
            {"itag":251,"signatureCipher":"x","mimeType":"audio/webm; codecs=\"opus\"","bitrate":160000}]}}""")
        val v = Yt.parsePlayer("aqz-KE-bpKQ", j)
        assertEquals(5, v.streams.size)
        // The single stream with sound wins while adaptive streams need a token we do not send.
        assertEquals("u18" to null, Yt.choose(v, 720).let { it.first.url to it.second?.url })
        assertEquals(listOf(360), Yt.heights(v))
        val noMuxed = v.copy(streams = v.streams.filter { it.itag != 18 })
        assertEquals("u136" to "u140", Yt.choose(noMuxed, 720).let { it.first.url to it.second?.url })
    }

    @Test fun `watch-next parses the new lockupViewModel shape`() {
        // YouTube replaced compactVideoRenderer with lockupViewModel in watch-next (2026). Without this
        // parsing, related() is empty and autoplay never advances.
        val j = JSONObject("""{"contents":{"x":[
          {"lockupViewModel":{"contentType":"LOCKUP_CONTENT_TYPE_VIDEO","contentId":"kywHsH74CkI",
            "contentImage":{"thumbnailViewModel":{
              "image":{"sources":[{"url":"https://t/small.jpg"},{"url":"https://t/big.jpg"}]},
              "overlays":[{"thumbnailBottomOverlayViewModel":{"badges":[{"thumbnailBadgeViewModel":{"text":"28:22"}}]}}]}},
            "metadata":{"lockupMetadataViewModel":{"title":{"content":"A long video"},
              "metadata":{"contentMetadataViewModel":{"metadataRows":[
                {"metadataParts":[{"text":{"content":"Some Channel"}}]},
                {"metadataParts":[{"text":{"content":"7.7 میلیون"}},{"text":{"content":"7 ماه پیش"}}]}]}}}}}},
          {"lockupViewModel":{"contentType":"LOCKUP_CONTENT_TYPE_VIDEO","contentId":"ZZZZZZZZZZZ",
            "contentImage":{"thumbnailViewModel":{"image":{"sources":[{"url":"https://t/2.jpg"}]},
              "overlays":[{"thumbnailBottomOverlayViewModel":{"badges":[{"thumbnailBadgeViewModel":{"text":"0:45"}}]}}]}},
            "metadata":{"lockupMetadataViewModel":{"title":{"content":"A short"}}}}}]}}""")
        val hits = Yt.parseCompact(j)
        assertEquals(2, hits.size)
        val first = hits.first { it.id == "kywHsH74CkI" }
        assertEquals("A long video", first.title)
        assertEquals("Some Channel", first.author)
        assertEquals("28:22", first.length)
        assertEquals("https://t/big.jpg", first.thumb)
        assertEquals(7_700_000L, first.views)
        assertEquals(1702, Yt.lengthSeconds("28:22"))
    }

    @Test fun `abbreviated Persian view counts`() {
        assertEquals(7_700_000L, Yt.parseCount("7.7 میلیون"))
        assertEquals(187_000L, Yt.parseCount("187 هزار"))
        assertEquals(921L, Yt.parseCount("921"))
        assertEquals(2_000_000_000L, Yt.parseCount("۲ میلیارد"))
    }
}
