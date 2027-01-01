package ly.anoma.hex.keyboard

import java.io.File
import javax.imageio.ImageIO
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
            ImageIO.createImageInputStream(File(root, fields.first() + ".gif")).use { input ->
                val reader = ImageIO.getImageReaders(input).next()
                try {
                    reader.input = input
                    assertEquals("gif", reader.formatName.lowercase())
                    assertTrue(reader.getNumImages(true) > 1)
                    assertTrue(reader.getWidth(0) <= 512)
                } finally { reader.dispose() }
            }
        }
    }
}
