package ly.anoma.hex.keyboard

import java.io.File
import java.io.DataInputStream
import org.junit.Assert.*
import org.junit.Test

class DevPlusGifTest {
    @Test fun reactionSearchMatchesKeywordsAndCategories() {
        val gif = Reaction("1", "LOL", "Joy", "haha laugh funny")
        assertTrue(gif.matches("Joy LAUGH"))
        assertTrue(gif.matches("lol"))
        assertFalse(gif.matches("laugh sad"))
    }

    @Test fun everyPackEntryIsAnAnimatedGif() {
        val root = File("src/debug/assets/reactions")
        val rows = File(root, "index.tsv").readLines()
        assertEquals(24, rows.size)
        assertEquals(rows.size, rows.map { it.substringBefore('\t') }.distinct().size)
        for (line in rows) {
            val fields = line.split('\t')
            assertEquals(4, fields.size)
            val file = File(root, fields.first() + ".gif")
            DataInputStream(file.inputStream().buffered()).use { input ->
                assertTrue(file.name, frames(input) > 1)
            }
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
