package ly.anoma.hex.typing

import android.content.SharedPreferences
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Small, encrypted aggregate. No timestamps, surrounding text, field IDs or
 * sequence of events. All reads of the Keystore happen on the serial worker. */
internal class TypingJournal(
    private val prefs: SharedPreferences,
    private val writer: Executor = worker,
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
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        c.updateAAD(DATA.encodeToByteArray())
        check(c.iv.size == 12)
        return Base64.getEncoder().encodeToString(c.iv + c.doFinal(bytes.toByteArray()))
    }

    private fun read(value: String): List<PairCount> {
        val bytes = Base64.getDecoder().decode(value)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        c.updateAAD(DATA.encodeToByteArray())
        return DataInputStream(c.doFinal(bytes, 12, bytes.size - 12).inputStream()).use { data ->
            List(data.readInt().also { require(it in 0..200) }) {
                PairCount(data.readUTF(), data.readUTF(), data.readInt(), data.readBoolean())
            }
        }
    }

    companion object {
        private const val OPT_IN = "personalTypingJournal"
        private const val DATA = "typingJournal.v1"
        private val worker = Executors.newSingleThreadExecutor { Thread(it, "Hex typing journal") }
        private var shared: TypingJournal? = null
        @Synchronized fun shared(prefs: SharedPreferences): TypingJournal =
            shared?.takeIf { it.prefs === prefs } ?: TypingJournal(prefs).also { shared = it }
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
