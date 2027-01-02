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
    private val families: Map<String, Map<String, String>>,
    private val fullNames: Set<String>,
    private val byPart: Map<String, Set<String>>
) {
    // One prepared contact list, scoped to this permission-checked snapshot. Never cache
    // a field, a learned continuation, or even the preceding word. Only the filtering policy
    // depends on the preceding word. Pair probabilities are computed afresh at decode time.
    private class Prepared(val decoder: SpatialDecoder, val personal: PersonalWords?, val filter: Int,
                           val swears: Boolean, val reader: SwipeReader)
    private var prepared: Prepared? = null

    fun reader(decoder: SpatialDecoder, selected: Map<String, String>, previous: String?,
               swears: Boolean): SwipeReader {
        fun create() = SwipeReader(decoder, selected).apply { prepare(swears, previous) }
        if (selected !== names || selected.isEmpty()) return create()
        val model = decoder.model
        val filter = model.neverSuggest.restrictedContext(previous?.lowercase()?.let(model::index) ?: -1)
        val personal = decoder.personal
        prepared?.let {
            if (it.decoder === decoder && it.personal === personal && it.swears == swears && it.filter == filter)
                return it.reader
        }
        return create().also { prepared = Prepared(decoder, personal, filter, swears, it) }
    }

    fun forText(before: String): Map<String, String> {
        val line = before.takeLast(96).substringAfterLast('\n').trimEnd()
        val last = line.takeLastWhile { it.isLetter() || it in "-'’" }
        val prefix = line.dropLast(last.length).trimEnd()
        if (last.isNotEmpty() && cue.containsMatchIn(prefix)) {
            families[key(last)]?.let { return it }
        }
        return if (cue.containsMatchIn(line)) names else emptyMap()
    }

    /** A name mentioned in the draft or typed recently can bring its other
     * half into the shortlist even when it is far down a large address book. */
    fun voiceTerms(context: Set<String>, limit: Int): Set<String> {
        val out = linkedSetOf<String>()
        val relevant = context.map { key(it) }
        for (word in relevant) {
            names[word]?.let(out::add)
            if (out.size >= limit) return out
        }
        fun include(terms: Iterable<String>) {
            for (name in terms) {
                if (out.size >= limit) break
                out.add(name)
            }
        }
        for (word in relevant) include(byPart[word].orEmpty())
        include(fullNames)
        include(names.values)
        return out
    }

    companion object {
        private val cue = Regex(
            """(?:^|[\s,])(?:hi|hey|hello|dear|thanks|thank you|good morning|good afternoon|good evening|call|called|calling|text|texted|email|emailed|message|messaged|ask|asked|tell|told|meet|meeting|met|invite|invited|contact|cc|ping|spoke to|talk to|speaking to|send it to|say hi to|meeting with|lunch with|dinner with)[,!]?\s*$""",
            RegexOption.IGNORE_CASE)
        private val whitespace = Regex("\\s+")
        fun key(name: String) = SpatialDecoder.foldAccents(name.lowercase()).filterNot { it in "-'’" }

        fun from(rows: Sequence<Pair<String?, String?>>): SwipeContacts {
            val all = linkedMapOf<String, String>()
            val fullNames = linkedSetOf<String>()
            val byPart = mutableMapOf<String, MutableSet<String>>()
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
                // Index the actual structured name once on the contact worker.
                // Combining swipe options would invent names for compound surnames.
                val parts = first + last
                if (parts.size >= 2) {
                    val full = parts.joinToString(" ") { it.second }
                    if (full.length <= 80 && fullNames.add(full)) {
                        for ((word, _) in parts) byPart.getOrPut(word) { linkedSetOf() }.add(full)
                    }
                }
                for ((word, _) in first) if (last.isNotEmpty()) {
                    val options = family.getOrPut(word) { linkedMapOf() }
                    for ((k, v) in last) options.putIfAbsent(k, v)
                }
            }
            return SwipeContacts(all, family, fullNames, byPart)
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
    // Read-only snapshot for the speech worker. Only the IME thread updates the index.
    fun forVoice(): SwipeContacts? = if (allowed()) names else null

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
