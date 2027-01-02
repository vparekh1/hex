package ly.anoma.hex.keyboard

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class DevPlusTenorTest {
    private val preview = "https://media1.tenor.com/example/preview.gif"
    private val full = "https://media.tenor.com/example/full.gif"
    private val row = """{"id":"123", "content_description":"Happy dance",
        "media_formats":{"tinygif":{"url":"$preview"},"gif":{"url":"$full","size":100000}}}"""
    private fun page(rows: String, featured: Boolean = false): String {
        val data = if (featured) """{"gifs":{"featured":{"results":[$rows]}}}"""
            else """{"universal":{"search":{"happy-dance":{"results":[$rows]}}}}"""
        return """<script type="text/x-cache" id="store-cache">$data</script>"""
    }

    @Test fun blankGetsFeaturedAndQueriesStayOnTenor() {
        assertEquals("https://tenor.com/", Tenor.page(""))
        assertEquals("https://tenor.com/search/happy-dance-gifs", Tenor.page("  Happy dance! "))
        assertEquals("https://tenor.com/search/test-42-gifs", Tenor.page("//test?#42"))
        assertTrue(Tenor.page("a".repeat(200)).length < 100)
    }

    @Test fun searchKeepsAccentsAndEmojiInsideOneEncodedPathSegment() {
        val url = java.net.URI(Tenor.page("Café 🥳 / ?#"))
        assertEquals("tenor.com", url.host)
        assertEquals("/search/café-🥳-gifs", url.path)
        assertNull(url.query)
        assertNull(url.fragment)
    }

    @Test fun distinctSearchAndFeaturedResults() {
        val expected = listOf(TenorGif("tenor-123", "Happy dance", preview, full))
        for (featured in listOf(true, false)) {
            assertEquals(expected, Tenor.parse(page("$row,$row", featured), featured))
            assertTrue(Tenor.parse(page("", featured), featured).isEmpty())
        }
    }

    @Test fun rejectsNonGifAndUnsafeSources() {
        for (url in listOf("http://media.tenor.com/a.gif", "https://media.tenor.com.evil.com/a.gif",
            "https://evil.com@media.tenor.com/a.gif", "https://media.tenor.com:8888/a.gif",
            "file:///tmp/media.tenor.com/a.gif", "https://media.tenor.com/a.mp4")) assertFalse(Tenor.media(url))
        for (bad in listOf(row.replace("123", "../x"), row.replace("media", "invalid"),
            row.replaceFirst("{", """{"flags":["sticker"],"""), row.replaceFirst("{", """{"content_rating":"R","""))) {
            assertTrue(Tenor.parse(page(bad), false).isEmpty())
        }
    }

    @Test fun sizeLimitFallsBackToSmallerGif() {
        val capped = row.replace("100000", "99999999")
        assertEquals(preview, Tenor.parse(page(capped), false).single().full)
    }

    @Test(expected = IOException::class) fun layoutChangeIsNotAnEmptySearch() {
        Tenor.parse("<html></html>", false)
    }
}
