package ly.anoma.hex.typing

import android.content.SharedPreferences
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Base64
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReferenceArray
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.pow
import kotlin.math.roundToInt

/** Encrypted correction pairs and optional English sequence counts.
 * No app IDs, full drafts or event log. All reads of the Keystore happen on the serial worker. */
internal class TypingJournal(
    private val prefs: SharedPreferences,
    private val writer: Executor = worker,
    private val directory: File? = null,
    private val key: () -> SecretKey = { RejectedCorrections.deviceKey() }
) {
    data class PairCount(val from: String, val to: String, val count: Int, val rejected: Boolean)
    @Volatile private var snapshot: List<PairCount>? = null
    private var generation = 0L
    var enabled: Boolean
        get() = prefs.getBoolean(OPT_IN, false)
        set(value) = synchronized(this) {
            if (!value) clear()
            prefs.edit().putBoolean(OPT_IN, value).apply()
        }

    fun clear() = synchronized(this) {
        generation++
        snapshot = emptyList()
        prefs.edit().remove(DATA).apply()
    }

    fun warm() {
        if (enabled && snapshot == null) update { it }
    }

    fun entries() = if (enabled) snapshot.orEmpty().sortedByDescending { it.count } else emptyList()
    fun suggestion(typed: String): String? {
        if (!enabled) return null
        val related = snapshot?.filter { it.from.equals(typed, true) } ?: return null
        val fix = related.singleOrNull { !it.rejected } ?: return null
        return fix.to.takeIf { fix.count >= 2 && related.none { it.rejected && it.to == fix.to } }
    }

    fun record(original: String, replacement: String, reject: Boolean = false) {
        if (!enabled) return
        val a = normalize(original)
        val b = normalize(replacement)
        if (!valid(a) || !valid(b) || a == b || (!reject && !slip(a, b))) return
        update { rows ->
            val old = rows.find { it.from == a && it.to == b && it.rejected == reject }
            listOf(PairCount(a, b, minOf(9999, (old?.count ?: 0) + 1), reject)) +
                rows.filterNot { it == old }.take(199)
        }
    }

    fun remove(row: PairCount) = update { rows -> rows.filterNot { it == row } }
    fun edit(row: PairCount, value: String) {
        val to = normalize(value)
        if (!valid(to) || row.from == to || row.rejected) return
        update { rows ->
            if (row !in rows) rows else listOf(row.copy(to = to)) +
                rows.filterNot { it == row || (it.from == row.from && it.to == to && !it.rejected) }
        }
    }

    private fun update(change: (List<PairCount>) -> List<PairCount>) {
        val token = synchronized(this) { if (!enabled) return else generation }
        writer.execute {
            try {
                val rows = snapshot ?: prefs.getString(DATA, null)?.let(::read).orEmpty()
                val next = change(rows)
                val encoded = if (rows == next) null else encode(next)
                synchronized(this) {
                    if (generation != token || !enabled) return@execute
                    snapshot = next
                    if (encoded != null) prefs.edit().putString(DATA, encoded).apply()
                }
            } catch (_: Exception) { /* Locked or unavailable key. Never write plaintext. */ }
        }
    }

    /** Settings calls this off-main, ordered after any queued journal edits. */
    fun load(done: (List<PairCount>) -> Unit) {
        warm()
        writer.execute { done(entries()) }
    }

    // A separate opt-in keeps the existing correction-pair consent unchanged.
    // Only the journal worker opens these files or touches the Keystore.
    @Volatile private var book: Sequences? = null
    @Volatile private var loading = false
    @Volatile private var stamp = 0L
    private var scheduled = false
    val styleVersion get() = stamp
    var learnStyle: Boolean
        get() = prefs.getString(STYLE, null) != null
        set(value) = synchronized(this) {
            if (value == learnStyle) return
            resetStyle(value)
        }

    @Synchronized fun resetStyle(keepEnabled: Boolean = learnStyle) {
        stamp++
        book = null
        loading = false
        val id = if (keepEnabled) java.util.UUID.randomUUID().toString() else null
        writer.execute {
            directory?.listFiles()?.filter { it.name.startsWith("usage-") }?.forEach { it.delete() }
        }
        if (id == null) prefs.edit().remove(STYLE).apply() else prefs.edit().putString(STYLE, id).apply()
    }

    /** Immutable, bounded buckets let the keyboard read the last published
     * counts without locks, disk access or copying the entire history. */
    data class Usage(val prefix: String, val word: String, val count: Int, val day: Int) {
        val phrase get() = if (prefix.isEmpty()) word else "$prefix $word"
        fun strength(today: Int) = count * 0.5.pow((today - day).coerceAtLeast(0) / 30.0)
    }

    data class Choice(val word: String, val confidence: Double)
    data class Use(val previous: List<String>, val word: String, val weight: Int, val version: Long)

    private class Sequences(val id: String) {
        val buckets = AtomicReferenceArray<List<Usage>>(BUCKETS)
        val dirty = mutableSetOf<Int>()
        fun rows(i: Int) = buckets.get(i).orEmpty()
        fun replace(i: Int, rows: List<Usage>) {
            buckets.set(i, rows)
            dirty.add(i / GROUP)
        }

        fun adjust(prefix: String, word: String, delta: Int, day: Int) {
            val i = bucket(prefix, word)
            val rows = rows(i).toMutableList()
            val index = rows.indexOfFirst { it.prefix == prefix && it.word.equals(word, true) }
            val old = if (index < 0) null else rows.removeAt(index)
            if (old == null && delta < 0) return
            val count = ((old?.strength(day)?.roundToInt() ?: 0) + delta).coerceAtMost(1000)
            if (count > 0) {
                if (rows.size >= PER_BUCKET) rows.removeAt(rows.indices.minBy { rows[it].strength(day) })
                val spelling = if (word.all { it.isLowerCase() } && old != null) old.word else word
                rows.add(Usage(prefix, spelling, count, day))
            }
            replace(i, rows)
        }
    }

    /** Protect the editor from a stale load or delayed undo after a wipe. */
    @Synchronized fun warmStyle() {
        if (loading || book != null) return
        val id = prefs.getString(STYLE, null) ?: return
        val version = stamp
        loading = true
        writer.execute {
            val loaded = runCatching {
                val data = Sequences(id)
                if (directory != null && directory.exists()) {
                    val secret = key()
                    for (group in 0 until BUCKETS / GROUP) {
                        val file = File(directory, "usage-$group")
                        if (!file.exists()) continue
                        val input = decrypt(file.readBytes(), "$id/$group", secret)
                        DataInputStream(input.inputStream()).use { stream ->
                            for (i in group * GROUP until (group + 1) * GROUP) {
                                val n = stream.readInt().also { require(it in 0..PER_BUCKET) }
                                if (n > 0) data.buckets.set(i, List(n) {
                                    Usage(stream.readUTF(), stream.readUTF(), stream.readInt(), stream.readInt())
                                })
                            }
                        }
                    }
                }
                data
            }.getOrNull()
            synchronized(this) {
                if (version == stamp) { book = loaded; loading = false }
            }
        }
    }

    fun learn(use: Use, undo: Boolean = false) {
        if (!learnStyle || use.version != stamp || !safeWord(use.word) ||
            use.previous.size > 3 || !use.previous.all(::safeWord)) return
        warmStyle()
        writer.execute {
            val data = book ?: return@execute
            if (use.version != stamp) return@execute
            val delta = use.weight.coerceIn(1, 2) * if (undo) -1 else 1
            val day = today()
            for (n in 0..use.previous.size) {
                data.adjust(normalize(use.previous.takeLast(n).joinToString(" ")), use.word, delta, day)
            }
            if (!scheduled && writer is ScheduledExecutorService) {
                scheduled = true
                writer.schedule({ scheduled = false; book?.let(::save) }, 10, TimeUnit.SECONDS)
            }
        }
    }

    fun flushStyle() {
        if (book != null || loading) writer.execute { book?.let(::save) }
    }

    private fun save(data: Sequences) {
        val dir = directory ?: return
        if (data.dirty.isEmpty()) return
        runCatching {
            dir.mkdirs()
            val secret = key()
            for (group in data.dirty.toList()) {
                if (book !== data) return
                val bytes = ByteArrayOutputStream()
                DataOutputStream(bytes).use { out ->
                    for (i in group * GROUP until (group + 1) * GROUP) {
                        val rows = data.rows(i)
                        out.writeInt(rows.size)
                        for (row in rows) {
                            out.writeUTF(row.prefix); out.writeUTF(row.word)
                            out.writeInt(row.count); out.writeInt(row.day)
                        }
                    }
                }
                val temp = File(dir, "usage-$group.tmp")
                temp.writeBytes(encrypt(bytes.toByteArray(), "${data.id}/$group", secret))
                if (temp.renameTo(File(dir, "usage-$group"))) data.dirty.remove(group)
            }
        }
    }

    // Require more evidence for a standalone spelling than for a familiar
    // phrase. This protects a repeated unknown word without adding it to Android.
    fun familiar(word: String): Boolean {
        val data = book ?: return false
        val normalized = normalize(word)
        val usage = data.rows(bucket("", normalized)).firstOrNull {
            it.prefix.isEmpty() && it.word.equals(normalized, true)
        } ?: return false
        return usage.count >= 3 && usage.strength(today()) >= 1.5
    }

    /** Try the longest available context first. Require two observations,
     * favor consistent continuations and fall back to shorter matching suffixes. */
    fun choices(before: String, day: Int = today()): List<Choice> {
        val data = book ?: return emptyList()
        val words = normalize(before.takeLast(96).trimEnd(' ')).split(' ').takeLast(3)
        val choices = linkedMapOf<String, Choice>()
        for (n in words.size downTo 1) {
            val tail = words.takeLast(n)
            if (!tail.all(::safeWord)) continue
            val prefix = tail.joinToString(" ")
            val rows = data.rows(bucket(prefix, "")).filter { it.prefix == prefix }
            val total = rows.sumOf { it.strength(day) }
            for (row in rows) {
                val count = row.strength(day)
                if (row.count < 2 || count < 1.0) continue
                val confidence = count / (total + 1.0) * (0.7 + n * 0.1)
                choices.putIfAbsent(normalize(row.word), Choice(row.word, confidence))
            }
        }
        return choices.values.sortedByDescending { it.confidence }.take(8)
    }

    // Worker-only scan, bounded results for the settings page or dictation.
    private fun top(data: Sequences, query: String, limit: Int, voice: Boolean): Pair<Int, List<Usage>> {
        val day = today()
        val order = compareBy<Usage> { it.strength(day) }.thenBy { it.day }.thenBy { it.word }
        val best = java.util.PriorityQueue(limit, order)
        var count = 0
        for (i in 0 until BUCKETS) for (row in data.rows(i)) {
            if (voice) {
                if (row.count < 2 || row.strength(day) < 1) continue
                if (row.prefix.isEmpty() && (row.count < 3 || row.word.length < 4 ||
                        row.word.length < 7 && row.word.none(Char::isUpperCase))) continue
            }
            if (query.isNotBlank() && !row.phrase.contains(query, ignoreCase = true)) continue
            count++
            if (best.size == limit && order.compare(row, best.peek()) <= 0) continue
            if (best.size == limit) best.poll()
            best.add(row)
        }
        return count to best.sortedWith(order.reversed())
    }

    fun review(query: String, page: Int, done: (Int, List<Usage>) -> Unit) {
        warmStyle()
        writer.execute {
            val data = book ?: return@execute done(0, emptyList())
            val (size, rows) = top(data, query.trim(), (page + 1) * 20, false)
            if (book === data) done(size, rows.drop(page * 20)) else done(0, emptyList())
        }
    }

    fun voicePhrases(done: (List<Pair<String, Int>>) -> Unit) {
        warmStyle()
        writer.execute {
            val data = book ?: return@execute
            val rows = top(data, "", 128, true).second
            if (book === data) done(rows.map { it.phrase to it.strength(today()).roundToInt() })
        }
    }

    @Synchronized fun forget(phrase: String) {
        val data = book ?: return
        stamp++
        writer.execute {
            if (book !== data) return@execute
            val term = normalize(phrase)
            for (i in 0 until BUCKETS) {
                val rows = data.rows(i)
                val keep = rows.filterNot { " ${normalize(it.phrase)} ".contains(" $term ") }
                if (keep.size != rows.size) data.replace(i, keep)
            }
            save(data)
        }
    }

    private fun encode(rows: List<PairCount>): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(rows.size)
            for (row in rows) {
                out.writeUTF(row.from)
                out.writeUTF(row.to)
                out.writeInt(row.count)
                out.writeBoolean(row.rejected)
            }
        }
        return Base64.getEncoder().encodeToString(encrypt(bytes.toByteArray(), DATA, key()))
    }

    private fun encrypt(bytes: ByteArray, label: String, secret: SecretKey): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secret)
        c.updateAAD(label.encodeToByteArray())
        check(c.iv.size == 12)
        return c.iv + c.doFinal(bytes)
    }

    private fun decrypt(bytes: ByteArray, label: String, secret: SecretKey): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, bytes, 0, 12))
        c.updateAAD(label.encodeToByteArray())
        return c.doFinal(bytes, 12, bytes.size - 12)
    }

    private fun read(value: String): List<PairCount> {
        return DataInputStream(decrypt(Base64.getDecoder().decode(value), DATA, key()).inputStream()).use { data ->
            List(data.readInt().also { require(it in 0..200) }) {
                PairCount(data.readUTF(), data.readUTF(), data.readInt(), data.readBoolean())
            }
        }
    }

    companion object {
        const val STYLE = "englishWritingStyle"
        private const val BUCKETS = 1000
        private const val PER_BUCKET = 100
        private const val GROUP = 25
        private fun bucket(prefix: String, word: String) =
            (prefix.ifEmpty { normalize(word) }.hashCode() and Int.MAX_VALUE) % BUCKETS
        private fun today() = (System.currentTimeMillis() / 86_400_000L).toInt()
        fun safeWord(text: String): Boolean {
            val word = normalize(text)
            return word == "i" || word == "a" || (valid(word) && word.count { it == '\'' } <= 1)
        }
        private const val OPT_IN = "personalTypingJournal"
        private const val DATA = "typingJournal.v1"
        private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "Hex typing journal") }
        private var shared: TypingJournal? = null
        @Synchronized fun shared(prefs: SharedPreferences, directory: File?): TypingJournal =
            shared?.takeIf { it.prefs === prefs } ?: TypingJournal(prefs, directory = directory).also { shared = it }
        fun normalize(s: String) = s.lowercase().replace('’', '\'')
        fun valid(s: String) = s.length in 2..24 && s.all { it in 'a'..'z' || it == '\'' } &&
            s.first().isLetter() && s.last().isLetter()

        // Adjacent swaps count as one slip. Never learn a completion or a shortening.
        fun slip(a: String, b: String): Boolean {
            if (a.startsWith(b) || b.startsWith(a)) return false
            if (a.replace("'", "") == b.replace("'", "")) return true
            val limit = (maxOf(a.length, b.length) / 4).coerceIn(1, 2)
            if (kotlin.math.abs(a.length - b.length) > limit) return false
            val rows = Array(a.length + 1) { i -> IntArray(b.length + 1) { j -> i + j } }
            for (i in a.indices) for (j in b.indices) {
                val swap = i > 0 && j > 0 && a[i] == b[j-1] && b[j] == a[i-1]
                rows[i+1][j+1] = minOf(rows[i][j+1] + 1, rows[i+1][j] + 1,
                    rows[i][j] + if (a[i] == b[j]) 0 else 1)
                if (swap) rows[i+1][j+1] = minOf(rows[i+1][j+1], rows[i-1][j-1] + 1)
            }
            return rows.last().last() <= limit
        }
    }
}
