package ly.anoma.hex.typing

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DevPlusPersonalPerformanceTest {
    private val model by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }

    @Test fun mergedDictionaryAndSwipeOverlaysInvalidateTogetherWhenImportsChange() {
        val local = listOf("Zorbex", "Apple", "LocalName", "abc123", "won't")
        val imports = PersonalWords.Imports(listOf("zorbex", "Foobarq", "apple", "zorbex", "foobArq", "123", "éé"))
        val row = DictionaryEntry(7, "Zorbex", null)
        val entries = mapOf("zorbex" to row)
        val shortcuts = mapOf("mb" to "My best")
        val expected = PersonalWords(model, local + PersonalWords.newTo(model, imports), shortcuts, entries)
        val merged = PersonalWords(model, local, shortcuts, entries, imports)
        assertEquals(expected.words, merged.words)
        assertEquals(row, merged.removable("Zorbex"))
        assertNull(merged.removable("Foobarq"))
        assertEquals("My best", merged.shortcut("mb"))
        assertSame(imports.entries(model), imports.entries(model))
        val withoutLocal = PersonalWords(model, emptyList(), emptyMap(), imports = imports)
        assertEquals("zorbex", withoutLocal.text(withoutLocal.index("zorbex")))
        val replaced = PersonalWords(model, local, shortcuts, entries, PersonalWords.Imports(listOf("OtherName")))
        assertFalse(replaced.owns("Foobarq"))

        val spatial = SpatialDecoder(model)
        spatial.personal = merged
        val names = mapOf("zorbex" to "Zorbex", "qubex" to "Qubex", "alice" to "Alice")
        val history = listOf("Zorbex", "Qubex", "glippex", "won't").map { TypingJournal.Choice(it, 0.8) }
        val grid = KeyGrid(buildMap {
            listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { row, letters ->
                letters.forEachIndexed { i, c -> put(c, KeyPoint(i * 40.0 + row * 20, row * 56.0)) }
            }
        }, 40.0, 56.0)
        fun read(reader: SwipeReader, reuse: Boolean) = listOf("zorbex", "qubex", "alice", "glippex", "wont").map { path ->
            reader.prepare(false, "hello", reuse)
            val pts = path.map { grid.centres.getValue(it) }
            val result = reader.decode(pts.map { it.x }.toDoubleArray(), pts.map { it.y }.toDoubleArray(),
                null, path.length, grid, "hello", 16)
            result to reader.ranked(result.candidates, "hello")
        }
        val ordinary = read(spatial.swipe, true)
        val ref = read(SwipeReader(spatial, names, history), false)
        assertEquals(ref, read(SwipeReader(spatial, names, history), true))
        assertNotEquals(ref, ordinary)
        assertEquals(ordinary, read(spatial.swipe, true))
        spatial.personal = replaced
        assertEquals(read(SwipeReader(spatial), false), read(spatial.swipe, true))
        spatial.personal = PersonalWords(model, emptyList(), emptyMap())
        assertEquals(read(SwipeReader(spatial), false), read(spatial.swipe, true))
    }
}
