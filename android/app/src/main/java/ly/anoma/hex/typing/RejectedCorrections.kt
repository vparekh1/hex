package ly.anoma.hex.typing

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keep the existing count keys so old decisions still apply. Only explicit
 * undos in fields that allow learning reach this store. Never store context. */
internal class RejectedCorrections(
    private val prefs: SharedPreferences,
    private val executor: Executor = writer,
    private val key: () -> SecretKey = { deviceKey() }
) {
    data class Words(val language: String, val original: String, val replacement: String, val time: Long)
    data class Entry(val id: String, val count: Int, val words: Words?)

    var saveWords: Boolean
        get() = prefs.getBoolean(OPT_IN, false)
        set(value) = synchronized(lock) {
            val edit = prefs.edit().putBoolean(OPT_IN, value)
            if (!value) prefs.all.keys.filter { it.startsWith(LABEL) }.forEach { edit.remove(it) }
            edit.apply()
        }

    fun blocked(language: String, original: String, replacement: String) =
        prefs.getInt(id(language, original, replacement), 0) >= 2

    fun undo(language: String, original: String, replacement: String) {
        val id = id(language, original, replacement)
        val count = synchronized(lock) {
            val next = (prefs.getInt(id, 0) + 1).coerceAtMost(2)
            prefs.edit().putInt(id, next).apply()
            if (!saveWords) return
            next
        }
        val words = Words(language, original, replacement, System.currentTimeMillis())
        // Keystore operations can take tens of milliseconds. Never wait on the IME thread.
        executor.execute {
            val encrypted = runCatching { encrypt(id, words) }.getOrNull() ?: return@execute
            synchronized(lock) {
                if (saveWords && prefs.getInt(id, 0) == count)
                    prefs.edit().putString(LABEL + id, encrypted).apply()
            }
        }
    }

    /** Called off the UI thread. A missing key or old installation leaves
     * the count visible and reversible, with no plaintext fallback. */
    fun entries(): List<Entry> {
        val all = prefs.all
        return all.mapNotNull { (id, count) ->
            if (count !is Int || count !in 1..2 || !PAIR.matches(id)) return@mapNotNull null
            val label = all[LABEL + id] as? String
            val words = label?.let { runCatching { decrypt(id, it) }.getOrNull() }
            Entry(id, count, words)
        }.sortedWith(compareByDescending<Entry> { it.words?.time ?: 0 }.thenBy { it.id })
    }

    fun restore(id: String) = synchronized(lock) {
        require(PAIR.matches(id))
        prefs.edit().remove(id).remove(LABEL + id).apply()
    }

    fun clear() = synchronized(lock) {
        val edit = prefs.edit()
        for ((id, count) in prefs.all) {
            if (id.startsWith(LABEL) || (count is Int && count in 1..2 && PAIR.matches(id))) edit.remove(id)
        }
        edit.apply()
    }

    private fun encrypt(id: String, words: Words): String {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(id.encodeToByteArray())
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use {
            it.writeLong(words.time)
            it.writeUTF(words.language)
            it.writeUTF(words.original)
            it.writeUTF(words.replacement)
        }
        check(cipher.iv.size == 12)
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(buffer.toByteArray()))
    }

    private fun decrypt(id: String, value: String): Words {
        val data = Base64.getDecoder().decode(value)
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(id.encodeToByteArray())
        return DataInputStream(cipher.doFinal(data, 12, data.size - 12).inputStream()).use {
            val time = it.readLong()
            Words(it.readUTF(), it.readUTF(), it.readUTF(), time)
        }
    }

    companion object {
        private val lock = Any()
        private val writer = Executors.newSingleThreadExecutor()
        private val PAIR = Regex("[A-Za-z0-9+/]{43}=")
        private const val LABEL = "rejected.words."
        private const val OPT_IN = "saveRejectedWords"
        private const val ALIAS = "hex-rejected-words-v1"
        private const val CIPHER = "AES/GCM/NoPadding"

        fun id(language: String, original: String, replacement: String): String {
            fun normalize(text: String) = text.lowercase().replace('’', '\'')
            val bytes = "$language\u0000${normalize(original)}\u0000${normalize(replacement)}".encodeToByteArray()
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
        }

        private val deviceSecret by lazy {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build())
                generateKey()
            }
        }
        internal fun deviceKey(): SecretKey = deviceSecret
    }
}
