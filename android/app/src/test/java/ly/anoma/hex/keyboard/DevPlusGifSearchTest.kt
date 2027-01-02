package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import java.io.File
import java.lang.reflect.Proxy
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.*
import org.junit.Test

class DevPlusGifSearchTest {
    @Test fun editingDoesNotPublishDraftOrReuseTheLastVoiceDestination() {
        val first = GifSearchSession(true, "happy")
        val next = GifSearchSession(false, "")
        assertTrue(first.ticket < 0)
        assertNotEquals(first.ticket, next.ticket)
        assertEquals("happy", first.result(false, "unsent"))
        assertEquals("happy dance", first.result(true, " happy dance "))
        assertEquals("", next.result(false, "don't send me"))
        assertEquals(5, first.info.initialSelStart)
        assertEquals(5, first.info.initialSelEnd)
        assertEquals(EditorInfo.IME_ACTION_SEARCH, EnterKey.from(first.info).action)
        val kind = FieldTyping.of(first.info.inputType, first.info.imeOptions)
        assertTrue(kind.words && kind.corrects)
        assertFalse(kind.learns)
    }

    @Test fun normalTypingSwipeAlternativesAndSearchStayOnTheLocalConnection() {
        val prefs = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, m, args ->
            when (m.name) {
                "getAll" -> emptyMap<String, Any>()
                "contains" -> false
                else -> args?.getOrNull(1)
            }
        } as SharedPreferences
        val query = StringBuilder()
        var submissions = 0
        val connection = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(InputConnection::class.java)) { _, m, args ->
            when (m.name) {
                "getTextBeforeCursor" -> query.toString().takeLast(args[0] as Int)
                "getTextAfterCursor", "getSelectedText" -> ""
                "getCursorCapsMode" -> 0
                "commitText" -> { query.append(args[0]); true }
                "deleteSurroundingText", "deleteSurroundingTextInCodePoints" -> {
                    query.setLength(query.length - (args[0] as Int))
                    true
                }
                "beginBatchEdit", "endBatchEdit", "finishComposingText" -> true
                else -> error("Unexpected editor call ${m.name}")
            }
        } as InputConnection
        val target = InputConnectionTarget({ connection }, { submissions++; true }) { error("Unexpected key $it") }
        val model = TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
        val engine = KeyboardEngine(target, TypingPreferences(prefs), { Spoken.English }, { "en" },
            { SpatialDecoder(model) }, clock = { 1000L }, main = null, localSearch = true)
        var suggestions = emptyList<String>()
        engine.surface = object : KeyboardSurface {
            override fun showPage(page: KeyboardPage) { assertEquals(EditorInfo.IME_ACTION_SEARCH, page.enter.action) }
            override fun shown(slots: List<Suggestion?>) { suggestions = slots.mapNotNull { it?.text } }
            override fun undoDictation(shown: Boolean) {}
        }
        engine.startInput(GifSearchSession(true, "").info)
        engine.configureTyping()
        assertTrue(engine.swipes)
        assertNotNull(engine.beginSwipe())
        engine.endSwipe(listOf("happy", "harry", "hoppy"))
        assertEquals("happy", query.toString())
        assertTrue("harry" in suggestions)
        engine.pickSuggestion("harry")
        assertEquals("harry", query.toString().trim())
        engine.type("2")
        engine.type("!")
        engine.delete()
        assertTrue(query.endsWith("2"))
        assertEquals(0, submissions)
        engine.enter()
        assertEquals(1, submissions)
        assertFalse(query.contains('\n'))
        engine.leave()
    }
}
