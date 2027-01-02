package ly.anoma.hex.keyboard

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

internal data class TenorGif(val id: String, val title: String, val preview: String, val full: String)

/** Public Tenor pages. No WebView, page scripts, API keys, editor context or identifiers.
 * Only the GIF panel's explicit query is allowed into a search URL. */
internal object Tenor {
    const val MAX_QUERY = 48
    const val MAX_GIF = 6 * 1024 * 1024
    private const val MAX_PREVIEW = 1536 * 1024
    private const val MAX_PAGE = 4 * 1024 * 1024
    private val words = Regex("""[\p{L}\p{M}\p{N}\p{So}\p{Sk}\u200D]+""")
    private val numeric = Regex("[0-9]{1,20}")
    private val mediaHost = Regex("media[0-9]{0,2}[.]tenor[.]com")
    private val store = Regex("""<script\b[^>]{0,512}\bid\s*=\s*["']store-cache["'][^>]{0,512}>""", RegexOption.IGNORE_CASE)

    fun page(query: String): String {
        if (query.isBlank()) return "https://tenor.com/"
        val slug = words.findAll(query.take(MAX_QUERY).lowercase()).joinToString("-") { it.value }
        require(slug.isNotEmpty())
        return "https://tenor.com/search/${java.net.URLEncoder.encode(slug, "UTF-8")}-gifs"
    }

    fun media(url: String): Boolean {
        if (url.length !in 20..1024) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.scheme == "https" && uri.rawAuthority == uri.host && mediaHost.matches(uri.host.orEmpty()) &&
            uri.rawFragment == null && uri.rawPath.orEmpty().endsWith(".gif", ignoreCase = true)
    }

    /** Read just the visible results' metadata from the server-rendered page.
     * A layout change fails closed, so the keyboard can offer a retry or local GIFs. */
    fun parse(html: String, featured: Boolean): List<TenorGif> {
        val start = store.find(html)?.range?.last?.plus(1) ?: throw IOException("Missing Tenor results")
        val end = html.indexOf("</script>", start, ignoreCase = true)
        if (end <= start) throw IOException("Incomplete Tenor results")
        val data = JSONObject(html.substring(start, end))
        val results = if (featured) data.optJSONObject("gifs")?.optJSONObject("featured")?.optJSONArray("results")
        else data.optJSONObject("universal")?.optJSONObject("search")?.let { searches ->
            searches.keys().asSequence().mapNotNull { searches.optJSONObject(it)?.optJSONArray("results") }.firstOrNull()
        }
        return entries(results ?: throw IOException("Missing Tenor results"))
    }

    private fun entries(rows: JSONArray): List<TenorGif> {
        val found = linkedMapOf<String, TenorGif>()
        for (i in 0 until minOf(100, rows.length())) {
            val row = rows.optJSONObject(i) ?: continue
            val number = row.optString("id")
            if (!numeric.matches(number) || number in found) continue
            val flags = row.optString("flags")
            if (flags.contains("sticker") || flags.contains("static") ||
                row.optString("content_rating").uppercase() in setOf("R", "NC-17")) continue
            val formats = row.optJSONObject("media_formats") ?: continue
            fun format(name: String, limit: Int): String? {
                val format = formats.optJSONObject(name) ?: return null
                if (format.optLong("size", 0L) > limit) return null
                return format.optString("url").takeIf(::media)
            }
            val preview = format("tinygif", MAX_PREVIEW) ?: format("nanogif", MAX_PREVIEW)
                ?: format("gif", MAX_PREVIEW) ?: continue
            val full = format("gif", MAX_GIF) ?: format("mediumgif", MAX_GIF) ?: preview
            val title = row.optString("content_description").ifBlank { row.optString("h1_title") }
                .trim().take(96).ifBlank { "Tenor GIF" }
            found[number] = TenorGif("tenor-$number", title, preview, full)
        }
        return found.values.toList()
    }

    fun search(query: String, active: () -> Boolean): List<TenorGif> =
        parse(fetch(page(query), MAX_PAGE, active).decodeToString(), query.isBlank())

    fun download(url: String, preview: Boolean, active: () -> Boolean): ByteArray {
        require(media(url))
        val bytes = fetch(url, if (preview) MAX_PREVIEW else MAX_GIF, active)
        if (bytes.size < 6 || bytes.copyOfRange(0, 6).decodeToString() !in listOf("GIF87a", "GIF89a"))
            throw IOException("Invalid GIF")
        return bytes
    }

    private fun fetch(url: String, limit: Int, active: () -> Boolean): ByteArray {
        check(active())
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 5000
            connection.readTimeout = 7000
            connection.setRequestProperty("Accept-Language", "en")
            connection.setRequestProperty("User-Agent", "Hex-Android/1.0")
            val code = connection.responseCode
            if (code != 200) throw IOException("Tenor HTTP $code")
            if (connection.contentLengthLong > limit) throw IOException("Response too large")
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16384)
            connection.inputStream.use { input ->
                while (active()) {
                    val n = input.read(buffer)
                    if (n < 0) return out.toByteArray()
                    if (n > limit - out.size()) throw IOException("Response too large")
                    out.write(buffer, 0, n)
                }
            }
            throw IOException("Closed GIF panel")
        } finally {
            connection.disconnect()
        }
    }
}
