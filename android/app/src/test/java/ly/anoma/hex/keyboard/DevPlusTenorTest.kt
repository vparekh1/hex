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

    @Test fun searchUsesOneEncodedTenorPathOrTheFeaturedPage() {
        for ((query, path) in listOf("" to "/", "  Happy dance! " to "/search/happy-dance-gifs",
            "//test?#42" to "/search/test-42-gifs", "Café 🥳 / ?#" to "/search/café-🥳-gifs")) {
            val url = java.net.URI(Tenor.page(query))
            assertEquals(query, "https", url.scheme)
            assertEquals(query, "tenor.com", url.rawAuthority)
            assertEquals(query, path, url.path)
            if (path.all { it.code < 128 }) assertEquals(query, path, url.rawPath)
            assertNull(query, url.query)
            assertNull(query, url.fragment)
        }
        assertTrue(Tenor.page("a".repeat(200)).length < 100)
    }

    @Test fun bothLayoutsFilterUnsafeResultsDeduplicateAndEnforceSizeLimits() {
        val gif = TenorGif("tenor-123", "Happy dance", preview, full)
        val capped = row.replace("100000", "99999999")
        for (featured in listOf(true, false)) {
            val layout = if (featured) "featured" else "search"
            fun parse(rows: String) = Tenor.parse(page(rows, featured), featured)
            assertEquals("$layout duplicates", listOf(gif), parse("$row,$row"))
            assertEquals("$layout size fallback", listOf(gif.copy(full = preview)), parse(capped))
            assertTrue("$layout empty", parse("").isEmpty())
            assertThrows(layout, IOException::class.java) { Tenor.parse("<html></html>", featured) }
            for (bad in listOf(row.replace("123", "../x"), row.replace("media", "invalid"),
                row.replaceFirst("{", """{"flags":["sticker"],"""), row.replaceFirst("{", """{"content_rating":"R","""))) {
                assertTrue("$layout $bad", Tenor.parse(page(bad, featured), featured).isEmpty())
            }
        }

        for (url in listOf("http://media.tenor.com/a.gif", "https://media.tenor.com.evil.com/a.gif",
            "https://evil.com@media.tenor.com/a.gif", "https://media.tenor.com:8888/a.gif",
            "file:///tmp/media.tenor.com/a.gif", "https://media.tenor.com/a.mp4")) assertFalse(url, Tenor.media(url))
    }
}
