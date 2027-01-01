package ly.anoma.hex.typing

import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import java.util.concurrent.Executor

/** Structured names only. Keys are English swipe paths, values retain contact spelling.
 * Nothing here is added to a learned dictionary or written back to the phone. */
internal class SwipeContacts private constructor(
    private val names: Map<String, String>,
    private val families: Map<String, Map<String, String>>
) {
    fun forText(before: String): Map<String, String> {
        val line = before.takeLast(96).substringAfterLast('\n').trimEnd()
        val last = line.takeLastWhile { it.isLetter() || it in "-'’" }
        val prefix = line.dropLast(last.length).trimEnd()
        if (last.isNotEmpty() && cue.containsMatchIn(prefix)) {
            families[key(last)]?.let { return it }
        }
        return if (cue.containsMatchIn(line)) names else emptyMap()
    }

    companion object {
        private val cue = Regex(
            """(?:^|[\s,])(?:hi|hey|hello|dear|thanks|thank you|good morning|good afternoon|good evening|call|called|calling|text|texted|email|emailed|message|messaged|ask|asked|tell|told|meet|meeting|met|invite|invited|contact|cc|ping|spoke to|talk to|speaking to|send it to|say hi to|meeting with|lunch with|dinner with)[,!]?\s*$""",
            RegexOption.IGNORE_CASE)
        private val whitespace = Regex("\\s+")
        fun key(name: String) = SpatialDecoder.foldAccents(name.lowercase()).filterNot { it in "-'’" }

        fun from(rows: Sequence<Pair<String?, String?>>): SwipeContacts {
            val all = linkedMapOf<String, String>()
            val family = mutableMapOf<String, MutableMap<String, String>>()
            fun parts(value: String?) = value.orEmpty().trim().split(whitespace).mapNotNull { part ->
                if (part.length !in 2..32 || part.any { !it.isLetter() && it !in "-'’" }) return@mapNotNull null
                val word = key(part)
                if (word.length !in 2..32 || word.any { it !in 'a'..'z' }) return@mapNotNull null
                val shown = part.replaceFirstChar { it.uppercaseChar() }
                all.putIfAbsent(word, shown)
                word to shown
            }
            for ((given, surname) in rows) {
                val first = parts(given)
                val last = parts(surname)
                for ((word, _) in first) if (last.isNotEmpty()) {
                    val options = family.getOrPut(word) { linkedMapOf() }
                    for ((k, v) in last) options.putIfAbsent(k, v)
                }
            }
            return SwipeContacts(all, family)
        }
    }
}

/** Refresh on the personal dictionary worker. A permission or setting change
 * invalidates an in-flight query before it can publish its results. */
internal class ContactIndex(private val app: Context, private val worker: Executor) {
    @Volatile private var names: SwipeContacts? = null
    @Volatile private var generation = 0
    private var refreshed = 0L

    private fun allowed() = app.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    fun current(): SwipeContacts? {
        if (names != null && !allowed()) clear()
        return names
    }

    fun clear() {
        generation++
        refreshed = 0
        names = null
    }

    fun refresh() {
        if (!allowed()) { clear(); return }
        val now = android.os.SystemClock.elapsedRealtime()
        if (refreshed != 0L && now - refreshed < 60_000) return
        refreshed = now
        val request = ++generation
        worker.execute {
            val data = try {
                app.contentResolver.query(ContactsContract.Data.CONTENT_URI,
                    arrayOf(StructuredName.GIVEN_NAME, StructuredName.FAMILY_NAME),
                    "${ContactsContract.Data.MIMETYPE} = ?", arrayOf(StructuredName.CONTENT_ITEM_TYPE), null)?.use { cursor ->
                    SwipeContacts.from(sequence {
                        while (request == generation && cursor.moveToNext()) {
                            yield(cursor.getString(0) to cursor.getString(1))
                        }
                    })
                }
            } catch (_: Exception) { null }
            app.mainExecutor.execute { if (generation == request && allowed()) names = data }
        }
    }
}
