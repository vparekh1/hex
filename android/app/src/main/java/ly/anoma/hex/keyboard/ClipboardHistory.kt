package ly.anoma.hex.keyboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.net.Uri
import android.os.PersistableBundle
import android.util.AtomicFile
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import ly.anoma.hex.typing.TypingPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Text and images share one ordered history. Saved screenshots use private files, never gallery URIs. */
internal data class ClipboardItem(val text: String, val copiedAt: Long, val pinned: Boolean = false,
                                  val image: ClipImage? = null, val captured: Boolean = false,
                                  val privateText: PrivateText? = null) {
    val sensitive get() = privateText != null
    val pasteText get() = privateText?.value ?: text
    fun sameAs(other: ClipboardItem) = if (sensitive || other.sensitive)
        privateText === other.privateText else text == other.text && image == other.image

    companion object {
        fun masked(value: String, at: Long, pinned: Boolean = false) =
            ClipboardItem("•".repeat(minOf(value.length, 1024)), at, pinned, privateText = PrivateText(value))
    }
}

/** Clipboard history's rules, without Android: what is kept, in which order and for how long. */
internal object ClipboardRules {
    /** Unpinned texts kept, newest first; pinned ones have their own limit. */
    const val RECENT = 20
    const val PINNED = 20
    /** An unpinned text goes an hour after it was copied, as Android 13's own clipboard and Gboard's history. */
    const val LIFETIME_MS = 60 * 60 * 1000L
    const val MAX_LENGTH = 100_000
    /** ClipDescription.EXTRA_IS_SENSITIVE from Android 13; password managers set the same key below it. */
    const val SENSITIVE = "android.content.extra.IS_SENSITIVE"
    /** On Hex's own copies (Home's Copy, the Quick Settings tile, Diagnostics), which require the additional opt-in. */
    const val OWN = "ly.anoma.hex.extra.OWN_COPY"

    fun allowed(sensitive: Boolean, own: Boolean, secureField: Boolean, noLearning: Boolean) =
        !sensitive && !own && !secureField && !noLearning

    enum class Handling { Skip, Normal, Masked }

    /** Only explicit copies made since opting in. Treat a recovered copy from
     * a private field as sensitive even if the source omitted Android's flag. */
    fun handling(at: Long, privateSince: Long, sensitive: Boolean, own: Boolean, restricted: Boolean): Handling =
        when {
            !sensitive && !own && !restricted -> Handling.Normal
            privateSince <= 0 || at <= privateSince -> Handling.Skip
            sensitive || restricted -> Handling.Masked
            else -> Handling.Normal
        }

    /** A listener can report an undated new copy. On reopen we need a system
     * timestamp to distinguish a missed copy from a cleared or pre-opt-in one. */
    fun copyTime(timestamp: Long, now: Long, seen: Long, resume: Long, recovering: Boolean, privateSince: Long = 0L): Long? {
        if (recovering && timestamp <= 0) return null
        val at = if (timestamp > 0) timestamp else now
        val floor = if (privateSince > 0) minOf(resume, privateSince) else resume
        return at.takeIf { it > seen && it > floor && it <= now && now - it < LIFETIME_MS }
    }

    /** Some clipboard providers omit the timestamp on the returned payload.
     * Only recover plain text in that case, after checking the live description
     * again. Never treat a different dated clip as the one we asked for. */
    fun matches(timestamp: Long, payload: Long, plainText: Boolean, stillCurrent: () -> Boolean) =
        payload == timestamp || (plainText && timestamp > 0 && payload == 0L && stillCurrent())

    /** Only actual text. Never turn a link to an image into text. */
    fun validText(text: String?, isText: Boolean) =
        isText && text != null && text.length <= MAX_LENGTH && text.isNotBlank()

    /** A clip's description marks it sensitive: the Android 13 constant and the literal key password managers set below
     * it are the same key. [extra] reads one boolean of the description's extras. */
    fun sensitive(extra: (String) -> Boolean) = extra(SENSITIVE)
    /** A clip is one of Hex's own copies ([hexClip]). */
    fun own(extra: (String) -> Boolean) = extra(OWN)

    /** [text] copied at [at]: a text kept already moves to the top and keeps its pin. */
    fun add(items: List<ClipboardItem>, text: String, at: Long, masked: Boolean = false): List<ClipboardItem> {
        val (matching, others) = items.partition { it.image == null && it.pasteText == text }
        val pinned = matching.any { it.pinned }
        // A re-copy from an app that dropped the flag must never unmask a saved password.
        val item = if (masked || matching.any { it.sensitive }) ClipboardItem.masked(text, at, pinned)
            else ClipboardItem(text, at, pinned)
        return ordered(listOf(item) + others)
    }

    /** Some phones copy screenshots to the system clipboard too. Keep one file and preserve any pin.
     * An explicit copy still gets the normal two-minute copied-image offer. */
    fun addImage(items: List<ClipboardItem>, incoming: ClipboardItem): List<ClipboardItem> {
        val digest = incoming.image?.digest
        val match = if (digest == null) null else items.firstOrNull { it.image?.digest == digest }
        if (match == null) return ordered(items + incoming)
        val merged = when {
            incoming.copiedAt < match.copiedAt -> match
            incoming.copiedAt == match.copiedAt -> match.copy(captured = match.captured && incoming.captured)
            else -> match.copy(copiedAt = incoming.copiedAt, captured = incoming.captured)
        }
        return ordered(items.map { if (it == match) merged else it })
    }

    /** What is still kept at [now]: pinned first, then the newest. An unpinned text an hour old goes, and so does one
     * dated after [now] by a clock set back, rather than staying for longer than an hour. */
    fun current(items: List<ClipboardItem>, now: Long): List<ClipboardItem> =
        ordered(items.filter { it.pinned || now - it.copiedAt in 0 until LIFETIME_MS })

    /** When the next unpinned text kept at [now] expires, or null when none will (nothing kept, or every text pinned):
     * the keyboard sets its timer for that moment, and none at all when this is null. */
    fun nextExpiry(items: List<ClipboardItem>, now: Long): Long? =
        current(items, now).filter { !it.pinned }.minOfOrNull { it.copiedAt + LIFETIME_MS }

    private fun ordered(items: List<ClipboardItem>): List<ClipboardItem> {
        val (pinned, recent) = items.partition { it.pinned }
        return pinned.sortedByDescending { it.copiedAt }.take(PINNED) + recent.sortedByDescending { it.copiedAt }.take(RECENT)
    }

    fun pin(items: List<ClipboardItem>, item: ClipboardItem, on: Boolean) =
        ordered(items.map { if (it.sameAs(item)) it.copy(pinned = on) else it })
    fun delete(items: List<ClipboardItem>, item: ClipboardItem) = items.filterNot { it.sameAs(item) }
    /** Clear: every unpinned text goes, pinned ones stay. */
    fun clear(items: List<ClipboardItem>) = items.filter { it.pinned }

    /** Labs › Keyboard › Delete all copied texts: offered only while a text is pinned, since Clear deletes the rest. */
    fun canDeleteAll(enabled: Boolean, items: List<ClipboardItem>) = enabled && items.any { it.pinned }

    /** Three visible lines and one more so TextView can still show an ellipsis. */
    fun preview(text: String) = text.lineSequence().map(String::trim).filter(String::isNotEmpty)
        .take(4).joinToString("\n")
}

/** Whether Hex listens for copies at all: only while the lab is on. Off, the listener is never added and the
 * clipboard is never read, as before the lab existed; turning it off removes the listener and deletes every text. */
internal class ClipboardKeeper(private val enabled: () -> Boolean, private val listen: (Boolean) -> Unit,
                               private val read: (Boolean) -> Unit, private val forget: () -> Unit) {
    var listening = false
        private set
    /** The lab's setting, as Hex starts or as it changes. */
    fun sync() {
        val on = enabled()
        if (on == listening) return
        listening = on
        listen(on)
        if (!on) forget()
    }
    /** Android announced a copy, or the keyboard opened on one it may have missed. */
    fun copied(recovering: Boolean = false) { if (listening && enabled()) read(recovering) }
    /** The keyboard is going away: the listener goes, what was kept stays. */
    fun stop() { if (listening) { listening = false; listen(false) } }
}

/** A copy Hex makes itself (a dictation, a diagnostics report), marked for the private copies opt-in. */
internal fun hexClip(label: CharSequence, text: CharSequence): ClipData = ClipData.newPlainText(label, text).apply {
    description.extras = PersistableBundle().apply { putBoolean(ClipboardRules.OWN, true) }
}

/** Coalesces clipboard-history snapshots and full-wipe deletes onto one background thread so
 * `AtomicFile.finishWrite` (`fsync`) never blocks the IME main thread, and `deleteAll` always
 * orders after or supersedes any queued write. */
internal class ClipboardPersistence<T>(
    private val executor: Executor,
    private val write: (File, T) -> Unit,
    private val remove: (File) -> Unit = { AtomicFile(it).delete() },
) {
    private sealed interface Action<out T> {
        val file: File
        data class Write<T>(override val file: File, val snapshot: T) : Action<T>
        data class Delete(override val file: File) : Action<Nothing>
    }

    private val lock = Any()
    private var pending: Action<T>? = null
    private var running = false

    fun save(file: File, snapshot: T) = enqueue(Action.Write(file, snapshot))
    fun delete(file: File) = enqueue(Action.Delete(file))

    private fun enqueue(action: Action<T>) {
        val start: Boolean
        synchronized(lock) {
            pending = action
            start = !running
            if (start) running = true
        }
        if (start) executor.execute(::drain)
    }

    private fun drain() {
        try {
            while (true) {
                val next = synchronized(lock) {
                    val a = pending ?: run { running = false; return }
                    pending = null
                    a
                }
                runCatching {
                    when (next) {
                        is Action.Write -> write(next.file, next.snapshot)
                        is Action.Delete -> remove(next.file)
                    }
                }
            }
        } catch (t: Throwable) {
            synchronized(lock) { running = false }
            throw t
        }
    }
}

/** Private text and image metadata live in noBackupFilesDir. Image bytes use the private provider directory,
 * excluded from both cloud and device backups. Only an explicit paste shares a URI. */
internal object ClipboardHistory {
    private const val FILE = "clipboard-history.json"
    private data class Snapshot(val seen: Long, val items: List<ClipboardItem>, val cursor: ScreenshotCursor)

    private var loaded: List<ClipboardItem>? = null
    /** The newest copy already looked at: reopening the keyboard never brings back a deleted text, and turning the lab
     * on keeps only what is copied after. */
    private var seen = 0L
    private var cursor = ScreenshotCursor()
    private var generation = 0L
    private var pending = 0

    // The same serial queue imports and removes files. A clear during an import invalidates the result.
    private fun sweep(context: Context) {
        val app = context.applicationContext
        ClipboardImages.files.execute {
            val live = synchronized(this) { loaded.orEmpty().mapNotNull { it.image?.file }.toSet() }
            ClipboardImages.directory(app).listFiles()?.forEach { if (it.name !in live) it.delete() }
        }
    }

    private fun importImage(context: Context, uri: Uri, at: Long) {
        if (pending >= 4) return
        val app = context.applicationContext
        val token = generation
        pending++
        ClipboardImages.files.execute {
            val image = runCatching {
                if (synchronized(this) { generation == token }) ClipboardImages.save(app, uri) else null
            }.getOrNull()
            synchronized(this) {
                pending--
                if (image != null) {
                    if (generation == token) update(app, ClipboardRules.addImage(items(app), ClipboardItem("", at, image = image)))
                    if (loaded.orEmpty().none { it.image == image }) sweep(app)
                }
            }
        }
    }

    /** The scan may have started before a clear. Check the durable cursor and the opt-in again on the
     * file queue before opening each URI. The cursor and the saved entries share one atomic snapshot. */
    @Synchronized fun saveScreenshots(context: Context, candidates: List<ClipboardItem>, enabled: () -> Boolean) {
        if (candidates.isEmpty()) return
        val app = context.applicationContext
        val token = generation
        items(app)
        val batch = cursor.select(candidates)
        if (batch.isEmpty()) return
        ClipboardImages.files.execute {
            fun active() = synchronized(this) { generation == token } && enabled() && ScreenshotRules.allowed(app)
            if (!active()) return@execute
            val fresh = synchronized(this) { cursor.select(batch) }
            if (fresh.isEmpty()) return@execute
            val saved = mutableListOf<ClipboardItem>()
            var newest: ScreenshotCursor? = null
            for (item in fresh) {
                if (!active()) break
                val image = runCatching { ClipboardImages.saveScreenshot(app, checkNotNull(item.image)) }.getOrNull()
                    ?: continue
                // An unfinished or unreadable newest capture can be retried on the next notification.
                if (newest == null) newest = ScreenshotCursor.after(item)
                saved.add(ClipboardItem("", item.copiedAt, image = image, captured = true))
            }
            val next = newest ?: return@execute
            synchronized(this) {
                if (active()) {
                    cursor = next
                    val merged = saved.asReversed().fold(items(app), ClipboardRules::addImage)
                    update(app, merged)
                }
                if (saved.any { entry -> loaded.orEmpty().none { it.image == entry.image } }) sweep(app)
            }
        }
    }

    private val persistence = ClipboardPersistence<Snapshot>(
        executor = Executors.newSingleThreadExecutor { Thread(it, "Hex clipboard history").apply { isDaemon = true } },
        write = ::writeSnapshot,
    )

    /** Told after each change, so the keyboard sets its timer for the next expiry again. */
    @Volatile var changed: (() -> Unit)? = null

    private fun targetFile(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)
    private fun file(context: Context) = AtomicFile(targetFile(context))

    /** Expired texts leave the file now, not when someone next looks; returns when the next one expires, if any. */
    @Synchronized fun purge(context: Context, now: Long = System.currentTimeMillis()): Long? =
        ClipboardRules.nextExpiry(items(context, now), now)

    @Synchronized fun items(context: Context, now: Long = System.currentTimeMillis()): List<ClipboardItem> {
        val first = loaded == null
        val all = loaded ?: read(context)
        val current = ClipboardRules.current(all, now)
        val changed = loaded == null && current != all || loaded != null && current != loaded
        loaded = current
        if (changed) write(context)
        if ((first && ClipboardImages.directory(context).exists()) || (changed && all.any { it.image != null })) sweep(context)
        return current
    }

    /** The lab turned on: only copies made from now on are kept. */
    @Synchronized fun begin(context: Context) {
        items(context)
        seen = maxOf(seen, System.currentTimeMillis())
        write(context)
        changed?.invoke()
    }

    /** Returns true only for a transient read failure. Do not consume the
     * timestamp until we actually have the clip or explicitly exclude it. */
    @Synchronized fun copied(context: Context, description: ClipDescription, clip: () -> ClipData?,
                             secureField: Boolean, noLearning: Boolean, imagesSince: Long, privateSince: Long,
                             recovering: Boolean, resume: Long, current: () -> ClipDescription?): Boolean {
        val now = System.currentTimeMillis()
        val items = items(context, now)
        val at = ClipboardRules.copyTime(description.timestamp, now, seen, resume, recovering, privateSince) ?: return false
        val restricted = secureField || noLearning || at <= resume
        var sensitive = false
        var own = false
        // A flag on any matching description wins, including the last recheck
        // for devices that strip the timestamp from the returned payload.
        fun inspect(info: ClipDescription): ClipboardRules.Handling {
            val extras = info.extras
            sensitive = sensitive || ClipboardRules.sensitive { extras?.getBoolean(it) == true }
            own = own || ClipboardRules.own { extras?.getBoolean(it) == true }
            return ClipboardRules.handling(at, privateSince, sensitive, own, restricted)
        }
        fun skip(privateCopy: Boolean): Boolean {
            seen = at
            if (privateCopy) offered(at)
            write(context)
            if (privateCopy) changed?.invoke()
            return false
        }
        if (inspect(description) == ClipboardRules.Handling.Skip) return skip(true)
        val isText = description.hasMimeType("text/*")
        val image = imagesSince > 0 && at > imagesSince && description.hasMimeType("image/*") &&
            ClipboardRules.allowed(sensitive, own, secureField, noLearning || at <= resume)
        if (!isText && !image) return skip(false)
        val data = clip() ?: return true
        val info = data.description
        if (info.timestamp > 0 && info.timestamp != description.timestamp) return true
        if (inspect(info) == ClipboardRules.Handling.Skip) return skip(true)
        if (data.itemCount == 0) return true
        val first = data.getItemAt(0)
        val plain = isText && info.hasMimeType("text/*") && first.uri == null && first.text != null
        if (!ClipboardRules.matches(description.timestamp, info.timestamp, plain) {
                val live = current()
                if (live == null || live.timestamp != description.timestamp || !live.hasMimeType("text/*")) false
                else { inspect(live); true }
            }) return true
        val handling = ClipboardRules.handling(at, privateSince, sensitive, own, restricted)
        if (handling == ClipboardRules.Handling.Skip) return skip(true)

        seen = at
        if (image && info.hasMimeType("image/*") && first.uri != null && !sensitive && !own) {
            importImage(context, checkNotNull(first.uri), at)
            write(context)
            return false
        }
        // Never coerce a content URI to text.
        val text = first.text?.toString()
        if (!ClipboardRules.validText(text, plain)) return skip(sensitive || restricted || own)
        update(context, ClipboardRules.add(items, checkNotNull(text), at, handling == ClipboardRules.Handling.Masked))
        return false
    }

    /** Labs › Keyboard › Offer what I just copied: the newest copy already tapped, dismissed or typed past, in memory
     * only (a copy is offered for 2 minutes, so a restarted process at most offers it once more). */
    private var offered = 0L
    /** The copy the strip may offer now ([JustCopied.fresh]). */
    @Synchronized fun fresh(context: Context, history: Boolean, screenshot: ClipboardItem?,
                            now: Long = System.currentTimeMillis()): ClipboardItem? {
        // Captures have their own opt-in for the suggestion strip, independent of storing a copy.
        val items = if (history) items(context, now).filterNot { it.captured } else emptyList()
        return JustCopied.fresh(if (screenshot == null) items else items + screenshot, now, offered)
    }
    /** The copy made at [copiedAt] was tapped, dismissed or typed past: it is never offered again. */
    @Synchronized fun offered(copiedAt: Long) { offered = maxOf(offered, copiedAt) }

    @Synchronized fun pin(context: Context, item: ClipboardItem, on: Boolean) =
        update(context, ClipboardRules.pin(items(context), item, on))
    @Synchronized fun delete(context: Context, item: ClipboardItem) {
        if (item.captured) offered(item.copiedAt)
        update(context, ClipboardRules.delete(items(context), item))
    }

    private fun clearPendingImages() {
        generation++
        cursor = ScreenshotCursor(System.currentTimeMillis(), Long.MAX_VALUE)
        offered(cursor.at)
    }
    @Synchronized fun clearUnpinned(context: Context, includeImages: Boolean) {
        if (includeImages) clearPendingImages()
        val items = items(context)
        update(context, if (includeImages) ClipboardRules.clear(items) else items.filter { it.pinned || it.image != null })
    }
    @Synchronized fun removeSensitive(context: Context) {
        update(context, items(context).filterNot { it.sensitive })
    }
    @Synchronized fun removeImages(context: Context) {
        generation++
        val keep = items(context).filter { it.image == null }
        cursor = ScreenshotCursor()
        update(context, keep)
        sweep(context)
    }
    /** Delete all on the Clipboard page: every text goes, pinned ones too, and the lab stays on. */
    @Synchronized fun clearAll(context: Context, includeImages: Boolean) {
        if (includeImages) clearPendingImages()
        update(context, if (includeImages) emptyList() else items(context).filter { it.image != null })
    }
    /** The lab turned off: every text goes, from memory and from the phone. */
    @Synchronized fun deleteAll(context: Context) {
        generation++
        cursor = ScreenshotCursor()
        loaded = emptyList(); seen = 0L; offered = 0L
        persistence.delete(targetFile(context))
        sweep(context)
        changed?.invoke()
    }

    private fun update(context: Context, items: List<ClipboardItem>) {
        val previous = loaded.orEmpty()
        loaded = ClipboardRules.current(items, System.currentTimeMillis())
        if (previous.any { it.image != null && it !in loaded.orEmpty() }) sweep(context)
        write(context)
        changed?.invoke()
    }

    private fun read(context: Context): List<ClipboardItem> = runCatching {
        val json = JSONObject(String(file(context).readFully()))
        seen = json.optLong("seen")
        cursor = ScreenshotCursor(json.optLong("shotAt"), json.optLong("shotId"))
        val list = json.getJSONArray("items")
        val masked = if (!json.has("private")) emptyList() else runCatching {
            val since = TypingPreferences(context).privateCopiesSince
            if (since <= 0) emptyList() else PrivateClipboard.decode(json.getString("private")).filter { it.copiedAt > since }
        }.getOrDefault(emptyList())
        masked + (0 until list.length()).mapNotNull { index ->
            val entry = list.getJSONObject(index)
            val at = entry.getLong("at")
            val pinned = entry.optBoolean("pinned")
            if (!entry.has("image")) ClipboardItem(entry.getString("text"), at, pinned)
            else {
                val name = entry.getString("image")
                val image = ClipImage.stored(name, entry.optString("digest").ifBlank { null }) ?: return@mapNotNull null
                if (!File(ClipboardImages.directory(context), name).isFile) return@mapNotNull null
                ClipboardItem("", at, pinned, image, captured = entry.optBoolean("captured"))
            }
        }
    }.getOrDefault(emptyList())

    private fun write(context: Context) {
        persistence.save(targetFile(context), Snapshot(seen, loaded.orEmpty().toList(), cursor))
    }

    private fun writeSnapshot(target: File, snapshot: Snapshot) {
        val json = JSONObject().put("seen", snapshot.seen)
            .put("shotAt", snapshot.cursor.at).put("shotId", snapshot.cursor.id)
        val (masked, ordinary) = snapshot.items.partition { it.sensitive }
        // A locked or unavailable Keystore must never result in a plaintext copy.
        if (masked.isNotEmpty()) runCatching { PrivateClipboard.encode(masked) }.getOrNull()?.let {
            json.put("private", it)
        }
        json.put("items", JSONArray().apply {
            ordinary.forEach {
                val entry = JSONObject().put("at", it.copiedAt).put("pinned", it.pinned)
                if (it.image == null) entry.put("text", it.text) else entry.put("image", checkNotNull(it.image.file))
                if (it.captured) entry.put("captured", true)
                it.image?.digest?.let { digest -> entry.put("digest", digest) }
                put(entry)
            }
        })
        val bytes = json.toString().toByteArray()
        val f = AtomicFile(target)
        runCatching {
            val out = f.startWrite()
            try {
                out.write(bytes)
                f.finishWrite(out)
            } catch (t: Throwable) {
                f.failWrite(out)
                throw t
            }
        }
    }
}
