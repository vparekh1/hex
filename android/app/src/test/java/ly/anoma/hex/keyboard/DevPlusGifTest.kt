package ly.anoma.hex.keyboard

import java.io.File
import java.io.DataInputStream
import org.junit.Assert.*
import org.junit.Test

class DevPlusGifTest {
    @Test fun bundledReactionsAreSearchableAnimatedGifs() {
        val root = File("src/debug/assets/reactions")
        val gifs = File(root, "index.tsv").readLines().map { line ->
            val fields = line.split('\t')
            assertEquals(line, 4, fields.size)
            Reaction(fields[0], fields[1], fields[2], fields[3])
        }
        assertEquals(24, gifs.size)
        assertEquals(gifs.size, gifs.distinctBy { it.id }.size)
        val lol = gifs.single { it.title == "LOL" }
        assertTrue(lol.matches("Joy LAUGH"))
        assertTrue(lol.matches("lol"))
        assertFalse(lol.matches("laugh sad"))
        for (reaction in GifReaction.entries) {
            assertTrue(reaction.name, gifs.any { it.matches(reaction.offline) })
            assertTrue(Tenor.page(reaction.search).startsWith("https://tenor.com/search/"))
        }
        for (gif in gifs) {
            val file = File(root, gif.id + ".gif")
            DataInputStream(file.inputStream().buffered()).use { input ->
                assertTrue(file.name, frames(input) > 1)
            }
        }
    }

    @Test fun matchesOnlyCompleteReactionPhrasesOnTheCurrentLine() {
        assertEquals(GifReaction.Celebration, GifReaction.match("Hey Alex, CONGRATS!!! "))
        assertEquals(GifReaction.Thanks, GifReaction.match("Thank you so much."))
        assertEquals(GifReaction.Excited, GifReaction.match("Let’s go!"))
        assertEquals(GifReaction.Night, GifReaction.match("Hi\nGood night"))
        for (text in listOf("not so funny", "I don’t love it", "happy\nbirthday", "thanks\n", "thanks for",
                "myhello", "https://example.org/hello", "user@wow", "#sorry", "congratulation", "we did")) {
            assertNull(text, GifReaction.match(text))
        }
    }

    // Android's test classpath has no desktop ImageIO. Walk GIF89a blocks
    // so compressed pixels containing a separator cannot count as frames.
    private fun frames(input: DataInputStream): Int {
        fun byte() = input.readUnsignedByte()
        fun size() = byte() + (byte() shl 8)
        fun skip(length: Int) = assertEquals(length, input.skipBytes(length))
        fun palette(flags: Int) {
            if (flags and 128 != 0) skip(6 shl (flags and 7))
        }
        fun blocks() {
            var count = byte()
            while (count != 0) { skip(count); count = byte() }
        }
        val header = ByteArray(6)
        input.readFully(header)
        assertEquals("GIF89a", header.decodeToString())
        assertTrue(size() in 1..512 && size() in 1..512)
        val flags = byte()
        skip(2)
        palette(flags)
        var frames = 0
        while (true) {
            when (byte()) {
                0x21 -> { skip(1); blocks() }
                0x2c -> { skip(8); palette(byte()); skip(1); blocks(); frames++ }
                0x3b -> return frames
                else -> error("Invalid GIF block")
            }
        }
    }
}
