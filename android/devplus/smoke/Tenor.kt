package ly.anoma.hex.smoke

import ly.anoma.hex.keyboard.Tenor

/** Manual live check. Queries only the public landing page and a fixed English search. */
fun main() {
    for (query in listOf("", "happy dance")) {
        val name = query.ifEmpty { "featured" }
        try {
            val gifs = Tenor.search(query) { true }
            check(gifs.isNotEmpty())
            val first = gifs.first()
            val small = Tenor.download(first.preview, true) { true }
            val full = Tenor.download(first.full, false) { true }
            println("::notice::Tenor $name passed with ${gifs.size} results, ${small.size} preview and ${full.size} full GIF bytes")
        } catch (e: Exception) {
            println("::warning::Tenor $name failed: ${e.javaClass.simpleName} ${(e as? java.io.IOException)?.message?.take(60).orEmpty()}")
        }
    }
}
