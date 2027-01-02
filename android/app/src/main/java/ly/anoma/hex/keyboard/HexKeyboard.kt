package ly.anoma.hex.keyboard

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.provider.UserDictionary
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import android.inputmethodservice.InputMethodService
import android.util.Size
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import android.widget.inline.InlinePresentationSpec
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import kotlin.math.roundToInt
import ly.anoma.hex.BuildConfig
import ly.anoma.hex.MainActivity
import ly.anoma.hex.R
import ly.anoma.hex.diagnostics.Diagnostics
import ly.anoma.hex.speech.LOW_MEMORY_NOTE
import ly.anoma.hex.speech.MIC_MUTED_NOTE
import ly.anoma.hex.speech.LocalSpeech
import ly.anoma.hex.speech.DictationFixStore
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.DictationPlace
import ly.anoma.hex.speech.FieldWords
import ly.anoma.hex.speech.MicCapture
import ly.anoma.hex.speech.VoiceRanker
import ly.anoma.hex.speech.CleanupMode
import ly.anoma.hex.speech.Style
import ly.anoma.hex.speech.NpuHintContext
import ly.anoma.hex.speech.NpuSpeech
import ly.anoma.hex.speech.RecentVoiceWords
import ly.anoma.hex.speech.Signature
import ly.anoma.hex.speech.SpeechPhase
import ly.anoma.hex.speech.SpeechOptions
import ly.anoma.hex.speech.SpeechModel
import ly.anoma.hex.speech.SpeechPreferences
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.speech.keepAwake
import ly.anoma.hex.speech.swipeUnreadableIn
import ly.anoma.hex.speech.typingLayout
import ly.anoma.hex.typing.AdaptiveTouchStore
import ly.anoma.hex.typing.DictionaryEntry
import ly.anoma.hex.typing.FastTaps
import ly.anoma.hex.typing.ImportedWords
import ly.anoma.hex.typing.TypingVoiceHints
import ly.anoma.hex.typing.PersonalDictionary
import ly.anoma.hex.typing.ContactIndex
import ly.anoma.hex.typing.NeuralContext
import ly.anoma.hex.typing.PersonalWords
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingNetwork
import ly.anoma.hex.typing.TypingPreferences
import ly.anoma.hex.updates.Updates

/** The input method: the editor's lifecycle, the views and dictation. Typing lives in [KeyboardEngine]. */
/** Dictation's notes arrive from MicCapture as English sentences: the ones a person sees, in the phone's
 * language (one not listed here shows as it is). */
internal fun Context.speechNote(note: String?) = when (note) {
    "Allow the microphone in Hex" -> getString(R.string.keyboard_hint_microphone)
    "Microphone unavailable. Try again." -> getString(R.string.keyboard_note_microphone)
    "Couldn’t transcribe. Try again." -> getString(R.string.keyboard_note_transcribe)
    "No speech heard" -> getString(R.string.keyboard_note_no_speech)
    MIC_MUTED_NOTE -> getString(R.string.keyboard_note_mic_muted)
    "Speech model unavailable" -> getString(R.string.keyboard_note_model)
    "Stopped at 1 minute" -> getString(R.string.keyboard_note_minute)
    LOW_MEMORY_NOTE -> getString(R.string.keyboard_note_low_memory)
    else -> note
}

class HexKeyboard : InputMethodService() {
    private var view: KeyboardView? = null
    /** Labs › Keyboard › Voice-only mode's bar, in place of the keyboard while the voice subtype is current. */
    private var bar: VoiceBarView? = null
    /** The subtype the system last announced; a fresh bind may announce none, so [subtypeMode] asks the manager. */
    private var currentSubtype: InputMethodSubtype? = null
    /** The bar asked to go back for this dictation: its note won't ask again, and only ✕ forces a retry. */
    private var left = false
    /** Posted after a failed dictation's note, so the note is read before the keyboard comes back. */
    private val pendingLeave = Runnable { leaveVoiceOnly() }
    /** The current subtype's mode, "voice" for Labs › Keyboard › Voice-only mode's subtype. */
    private fun subtypeMode(): String? {
        val manager = getSystemService(InputMethodManager::class.java).currentInputMethodSubtype
        if (manager != null) currentSubtype = manager
        return (manager ?: currentSubtype)?.mode
    }
    /** The bar's mode, asked only while the lab is on: with it off the system query never runs. */
    private fun voiceOnly(subtype: InputMethodSubtype? = null) =
        feedback.voiceOnly && VoiceOnly.shows(true, subtype?.mode ?: subtypeMode())
    /** Labs › Keyboard › Voice bar from the Hex menu: the menu's Voice only collapsed the keys for this showing. */
    private var collapsed = false
    /** What the input view should be: null for the keys, false for the voice subtype's bar, true for the collapsed bar.
     * The voice subtype's bar wins, and a password field always gets its keys. */
    private fun barKind(subtype: InputMethodSubtype? = null): Boolean? = when {
        voiceOnly(subtype) -> false
        VoiceOnly.collapses(feedback.voiceBarFromMenu || onSwitch(), collapsed, engine.secure) -> true
        else -> null
    }
    /** Whether a new showing starts as the collapsed bar (Labs › Keyboard › Open as the voice bar, or Voice bar from the
     * keyboard switcher). */
    private fun opensCollapsed() = onSwitch() || VoiceOnly.opensCollapsed(feedback.voiceBarFromMenu, feedback.voiceBarFirst)
    /** Labs › Keyboard › Voice bar from the keyboard switcher: when the collapsed bar listens by itself and goes back. */
    private val switcher by lazy { SwitcherBar(feedback.staysOnHex) }
    private fun onSwitch() = SwitcherBar.applies(feedback.voiceOnly, feedback.voiceBarOnSwitch)
    /** That lab, or Voice-only mode under it, was switched with Hex already in use: nothing records by itself, and Hex stays. */
    private fun switcherChanged() {
        switcher.waitForTap()
        feedback.staysOnHex = onSwitch()
        collapsed = opensCollapsed()
    }
    /** The collapsed bar starts listening as it opens, with that lab on. */
    private fun listenOnOpen() {
        if (onSwitch() && bar?.collapsed == true && switcher.startsListening() && capture.canStart) beginVoice()
    }
    private lateinit var capture: MicCapture
    /** The field dictations are spoken in, so a text only ever goes back into its own. */
    private val field = DictationField()
    internal val preferences by lazy { SpeechPreferences(this) }
    /** Labs › Learn from my fixes: the word pairs, their counts and when each was last made, and the
     * tracker's reports. */
    private val fixes by lazy { DictationFixStore(this) }
    internal var nextEnglish: Boolean? = null
    /** The options the dictation in flight started with: its language decides mid-sentence case. */
    internal val feedback by lazy { TypingPreferences(this) }
    /** The layout the keys draw: the pinned one, unless it is a Labs layout (العربية, 한국어) whose switch is off
     * (it stays pinned, so turning the lab back on restores it), else the dictation language's own, else English's. */
    internal val layoutLanguage get() = feedback.pinnedLayout ?: preferences.spoken.layout ?: Spoken.English
    /** The keys' typing model, or none when the layout is only English's stand-in for a dictation language
     * without one: English keys and accents, but no English next words or autocorrections for its text. A pinned
     * العربية or 한국어 reads like Русский: no model of its own, and nothing English in its place. */
    internal val typingLanguage get() = typingLayout(feedback.pinnedLayout, preferences.spoken)?.layoutCode
    // Android's personal dictionary is read off the main thread, and again whenever it changes.
    private val words = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue(),
        { Thread(it, "Hex personal words") }, ThreadPoolExecutor.DiscardPolicy())
    private val dictionaryChanged = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            engine.personalWordsChanged()
            // Labs › Keyboard › Learn new words: once the dictionary is read back (the reloads above run first on the
            // same thread), what it holds decides; a word removed in Android's settings can be learned again.
            words.execute { added.clear() }
        }
    }
    private val contacts by lazy { ContactIndex(applicationContext, words) }
    private fun refreshContacts() {
        if (!BuildConfig.DEBUG) return
        val info = currentInputEditorInfo
        val allowed = info != null && FieldTyping.of(info.inputType, info.imeOptions).allowsContext(info.inputType)
        val swipe = feedback.swipeContacts && feedback.smartContext && feedback.autocorrect &&
            feedback.swipe && typingLanguage == "en"
        val voice = allowed && (feedback.voiceContacts || feedback.voiceHints) && preferences.fastEnglish &&
            NpuSpeech.enabled(applicationContext)
        if (voice && feedback.voiceHints) {
            if (engine.recentVoice == null) engine.recentVoice = RecentVoiceWords()
        } else engine.recentVoice = null
        if (allowed && (swipe || voice && feedback.voiceContacts)) contacts.refresh() else contacts.clear()
    }
    private val neural = if (BuildConfig.DEBUG) NeuralContext { TypingNetwork.load(applicationContext, it) } else null
    private val editorEngine by lazy { makeEngine(InputConnectionTarget(this)) }
    private var gifEngine: KeyboardEngine? = null
    private var gifEditor: GifSearchBar? = null
    internal val engine get() = gifEngine ?: editorEngine
    internal val canOpenGifs get() = imageField && gifEditor == null && feedback.gifKeyboard

    internal val transcribingFile get() = capture.importing
    private var recordingRequest: String? = null
    private var recordingTarget: RecordingTarget? = null
    internal val canTranscribeFile get() = BuildConfig.DEBUG && feedback.transcribeFiles &&
        gifEditor == null && !engine.secure && fieldType.first and android.text.InputType.TYPE_MASK_CLASS == android.text.InputType.TYPE_CLASS_TEXT

    private fun recordingEditor(): RecordingEditor? {
        if (!inField || !canTranscribeFile || currentInputConnection == null) return null
        return RecordingEditor(fieldPackage ?: return null, currentInputBinding?.uid ?: return null, fieldId,
            fieldType.first, engine.selectionStart, engine.selectionEnd)
    }

    internal fun pickRecording() {
        if (capture.phase != SpeechPhase.Idle) return
        val origin = recordingEditor() ?: return
        val target = RecordingTarget(origin, field.current)
        // Snapshot preferences and allowed hints before DocumentsUI gets focus.
        val options = dictationOptions()
        recordingRequest = RecordingPickerActivity.open(this) { file ->
            recordingRequest = null
            if (!feedback.transcribeFiles || capture.phase != SpeechPhase.Idle) {
                runCatching { file.close() }
                return@open
            }
            recordingTarget = target
            nextEnglish = null
            if (target.accepts(recordingEditor(), field.current)) engine.clearForDictation()
            capture.transcribeFile(file, options) { text, heard, written, note ->
                if (text == null) {
                    android.widget.Toast.makeText(this, speechNote(note) ?: "Couldn’t transcribe recording.",
                        android.widget.Toast.LENGTH_LONG).show()
                } else if (target.accepts(recordingEditor(), field.current)) {
                    engine.clearForDictation()
                    insertSpoken(text, heard ?: text, written)
                } else {
                    keep(text, heard ?: text, written, origin.app)
                }
            }
        }
    }

    internal fun startGifSearch(remote: Boolean, query: String) {
        view?.startGifSearch(remote, query)
    }

    internal fun useGifEditor(bar: GifSearchBar) {
        clearInline()
        editorEngine.surface = null
        gifEditor = bar
        val local = makeEngine(bar.target, localSearch = true)
        gifEngine = local
        local.surface = view
        local.startInput(bar.session.info)
        local.configureTyping()
        bar.connect(local)
        emojiSearchOpen(true)
    }

    internal fun leaveGifEditor() {
        if (gifEditor == null) return
        if (capture.phase != SpeechPhase.Idle) capture.cancel()
        gifEngine?.surface = null
        gifEngine?.leave()
        gifEngine = null
        gifEditor = null
        editorEngine.surface = view
        emojiSearchOpen(false)
    }

    private fun makeEngine(target: KeyboardTextTarget, localSearch: Boolean = false): KeyboardEngine =
        KeyboardEngine(target, feedback, { layoutLanguage }, { typingLanguage },
            { SpatialDecoder(TypingModel.sharedAsset(assets, it)) },
            readPersonal = { PersonalWords.read(contentResolver, it, if (feedback.importedWords) ImportedWords.read(this) else emptyList()) },
            background = words, neural = neural, contacts = { if (BuildConfig.DEBUG) contacts.current() else null },
            emoji = EmojiWords(assets, words),
            learned = { if (preferences.learnFixes) fixes.record(it) },
            adaptiveTouch = { if (feedback.adaptiveTouch) AdaptiveTouchStore.get(this) else null },
            fastTaps = { if (feedback.fastTaps) FastTaps(feedback.fastTapsGain) { feedback.fastTapsGain = it } else null },
            swipeUnavailable = ::swipeUnavailable,
            learnWord = ::learnWord, localSearch = localSearch)
    /** Labs › Keyboard › Emoji search's index, read the first time a search opens. */
    internal val emojiSearchIndex by lazy { EmojiSearchIndex(assets, words) }
    private val typingChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == ly.anoma.hex.typing.TypingJournal.STYLE) engine.styleChanged()
        if (key == "smartContext" || key == "autocorrect") neural?.clear()
        if (key == "swipeContacts" || key == "voiceContacts" || key == "typingVoiceHints" || key == "smartContext" || key == "autocorrect" || key == "swipe") refreshContacts()
        if (key == TypingPreferences.SUGGEST_SWEAR_WORDS) engine.swearWordsChanged()
        if (key == TypingPreferences.KEY_COLORS || key == TypingPreferences.KEY_COLOR) recolor()
        if (key == TypingPreferences.NUMBER_ROW) engine.numberRowChanged()
        if (key == TypingPreferences.SWIFTKEY_LAYOUT) engine.swiftKeyLayoutChanged()
        if (key == TypingPreferences.COMPACT_GERMAN) engine.compactGermanChanged()
        if (key == TypingPreferences.HUNGARIAN_QWERTY) engine.hungarianQwertyChanged()
        if (key == TypingPreferences.SPLIT_UNFOLDED) engine.splitChanged()
        // Labs › Keyboard › Arabic layout: turning it on or off draws العربية's keys, or the layout it falls back to.
        if (key == TypingPreferences.ARABIC_LAYOUT || key == TypingPreferences.KOREAN_LAYOUT) engine.configureTyping()
        if (key == TypingPreferences.LOCAL_CURRENCY) engine.localCurrencyChanged()
        if (key == TypingPreferences.EMOJI_SUGGESTIONS) engine.emojiSuggestionsChanged()
        if (key == TypingPreferences.KEYBOARD_TOOLS) { engine.keyboardToolsChanged(); watchClipboard() }
        if (key == TypingPreferences.TOOLS_BETWEEN_WORDS) engine.keyboardToolsChanged()
        if (key == TypingPreferences.VOICE_ONLY) { if (feedback.voiceBarOnSwitch) switcherChanged(); modeChanged() }
        if (key == TypingPreferences.VOICE_BAR_ON_SWITCH) { switcherChanged(); modeChanged(keepDictation = true) }
        if (key == TypingPreferences.VOICE_BAR_FROM_MENU || key == TypingPreferences.VOICE_BAR_FIRST) {
            collapsed = opensCollapsed(); modeChanged(keepDictation = true)
        }
        if (key == "gifSuggestions" || key == "tenorGifs") view?.toolsChanged()
        if (key == "transcribeFiles") {
            if (!feedback.transcribeFiles) {
                RecordingPickerActivity.forget(recordingRequest)
                if (capture.importing) capture.cancel()
            }
            view?.toolsChanged()
        }
        if (key == "gifKeyboard") {
            if (!feedback.gifKeyboard) {
                view?.reset()
                engine.configureTyping(keepWord = true)
            }
            view?.toolsChanged()
        }
        if (key == TypingPreferences.PASSWORD_MANAGER_SUGGESTIONS) clearInline()
        if (key == TypingPreferences.HEIGHT || key == TypingPreferences.CUSTOM_HEIGHT ||
            key == TypingPreferences.CUSTOM_HEIGHT_PERCENT) resize()
        if (key == TypingPreferences.ADAPTIVE_TOUCH) engine.adaptiveTouchChanged()
        if (key == TypingPreferences.FAST_TAPS) engine.fastTapsChanged()
        if (key == TypingPreferences.FAST_TAPS_GAIN) engine.fastTapsGainChanged(feedback.fastTapsGain)
        if (key == TypingPreferences.LETTER_SPACES) engine.letterSpacesChanged()
        if (key == TypingPreferences.SHIFTED_WORDS) engine.shiftedWordsChanged()
        if (key == TypingPreferences.HEX_KEY_LEFT) view?.hexKeySideChanged()
        if (key == TypingPreferences.USE_IMPORTED_WORDS || key == TypingPreferences.IMPORTED_WORDS) engine.personalWordsChanged()
        if (key == TypingPreferences.CLIPBOARD_HISTORY) clipKeeper.sync()
        if (key == TypingPreferences.PRIVATE_COPIES || key == TypingPreferences.SCREENSHOTS || key == TypingPreferences.SCREENSHOT_HISTORY ||
            key == TypingPreferences.CLIPBOARD_IMAGES || key == TypingPreferences.CLIPBOARD_HISTORY) {
            syncClipboardAccess()
            view?.clipboardChanged()
        }
        if (key == TypingPreferences.OFFER_COPIED || key == TypingPreferences.CLIPBOARD_HISTORY ||
            key == TypingPreferences.OFFER_COPIED_PARTS || key == TypingPreferences.CLIPBOARD_KEYS) view?.toolsChanged()
    }
    // The strip's Paste tool comes and goes with the clipboard (Labs › Keyboard › Keyboard tools): the
    // listener exists only while the lab is on and the input view is shown.
    private val clipboard by lazy { getSystemService(ClipboardManager::class.java) }
    @Volatile private var hasClip = false
    private val clipboardChanged = ClipboardManager.OnPrimaryClipChangedListener {
        hasClip = clipboard?.hasPrimaryClip() == true
        engine.clipboardChanged()
    }
    private var viewing = false
    private var watchingClipboard = false
    /** Labs › Keyboard › Hardware keyboard: the view built is the strip without keys (or would be if it were built). */
    private var compactShown = false
    /** The keys Hex took in [onKeyDown], so their lift goes with them. */
    private val taken = HashSet<Int>()
    // Labs › Keyboard › Hardware keyboard: the dictation shortcut's Space is down, so its repeats are swallowed even
    // once the modifier is let go first, and whether this press started a dictation that its release finishes (Hold
    // the shortcut to talk).
    private var shortcutDown = false
    private var shortcutHolds = false
    private var screenshots: ScreenshotSuggestions? = null
    private var privateUntil = 0L
    internal val imageField get() = BuildConfig.DEBUG && !engine.secure && engine.learnsTyping
    private var clipboardResume = 0L
    private fun syncClipboardAccess() {
        clipboardResume = feedback.clipboardResume(inField && (engine.secure || !engine.learnsTyping),
            System.currentTimeMillis())
        if (!BuildConfig.DEBUG) return
        val restricted = inField && !imageField
        val save = feedback.screenshotStart(restricted, System.currentTimeMillis())
        val suggest = if (!restricted && viewing && bar == null && feedback.screenshotsSince > 0 &&
            currentInputEditorInfo?.contentMimeTypes?.any { it.startsWith("image/") || it == "*/*" } == true)
            maxOf(feedback.screenshotsSince, privateUntil) else 0L
        if (save == 0L && suggest == 0L) {
            screenshots?.watch(0)
            return
        }
        if (screenshots == null) screenshots = ScreenshotSuggestions(this) { view?.toolsChanged() }
        screenshots?.watch(suggest, if (save > 0) maxOf(save, privateUntil) else 0L)
    }

    internal fun recentCopy(busy: Boolean): ClipboardItem? {
        if (busy) return null
        val history = feedback.clipboardHistory
        val screenshot = if (imageField) screenshots?.latest else null
        return JustCopied.offer(feedback.offerCopied, history, feedback.keyboardTools, busy,
            secure = { engine.secure }, images = imageField && feedback.clipboardImagesSince > 0,
            screenshots = screenshot != null, accepts = { ClipboardImages.accepts(currentInputEditorInfo, it) },
            privateCopies = privateCopies) {
            ClipboardHistory.fresh(this, history, screenshot)
        }
    }

    internal fun pasteImage(item: ClipboardItem): Boolean {
        val image = item.image ?: return false
        if (!imageField || !inField) return false
        val available = if (image.screenshot) {
            screenshots?.latest == item && feedback.screenshotsSince > 0 && ScreenshotRules.allowed(this) &&
                System.currentTimeMillis() - item.copiedAt in 0 until JustCopied.FRESH_MS
        } else feedback.clipboardHistory && feedback.clipboardImagesSince > 0 && item in ClipboardHistory.items(this)
        if (!available || !ClipboardImages.insert(this, currentInputEditorInfo, currentInputConnection, image)) {
            android.widget.Toast.makeText(this, R.string.keyboard_image_unavailable, android.widget.Toast.LENGTH_SHORT).show()
            return false
        }
        ClipboardHistory.offered(item.copiedAt)
        engine.pasted()
        return true
    }

    private fun watchClipboard() {
        syncClipboardAccess()
        val watch = viewing && feedback.keyboardTools && bar == null
        if (watch == watchingClipboard) return
        watchingClipboard = watch
        if (watch) {
            hasClip = clipboard?.hasPrimaryClip() == true
            clipboard?.addPrimaryClipChangedListener(clipboardChanged)
        } else clipboard?.removePrimaryClipChangedListener(clipboardChanged)
    }
    internal fun hasClipboard(): Boolean {
        if (!watchingClipboard) hasClip = clipboard?.hasPrimaryClip() == true
        return hasClip
    }
    internal val previewAllowed get() = !engine.secure

    // Labs › Keyboard › Clipboard history: while the lab is on, every copy is looked at as Android announces it,
    // with the keyboard shown or not (Android lets the default keyboard read the clipboard and shows it no notice).
    // Off, the listener is gone and nothing is read.
    private val clipCopied: ClipboardManager.OnPrimaryClipChangedListener =
        ClipboardManager.OnPrimaryClipChangedListener { clipKeeper.copied() }
    private val clipKeeper: ClipboardKeeper = ClipboardKeeper(enabled = { feedback.clipboardHistory },
        listen = { on -> if (on) clipboard.addPrimaryClipChangedListener(clipCopied) else clipboard.removePrimaryClipChangedListener(clipCopied) },
        read = ::keepClip, forget = { ClipboardHistory.deleteAll(this) })
    /** Only explicit clipboard events are eligible. Never read a password from the editor. */
    private var inField = false
    private val retryClip = Runnable { clipKeeper.copied(recovering = true) }

    private fun keepClip(recovering: Boolean) {
        main.removeCallbacks(retryClip)
        val retry = try {
            val description = clipboard.primaryClipDescription
            description == null || ClipboardHistory.copied(this, description, { clipboard.primaryClip },
                secureField = inField && engine.secure, noLearning = inField && !engine.learnsTyping,
                imagesSince = if (BuildConfig.DEBUG) feedback.clipboardImagesSince else 0L,
                privateSince = if (BuildConfig.DEBUG) feedback.privateCopiesSince else 0L,
                recovering = recovering, resume = clipboardResume, current = { clipboard.primaryClipDescription })
        } catch (_: SecurityException) { true }
        // Retry a racing notification only once. A later keyboard open can
        // still recover the newest eligible text if Android withheld access.
        if (retry && !recovering) main.postDelayed(retryClip, 180)
    }
    // Expired texts leave the file when they expire, not when someone next looks: a timer for the earliest expiry while
    // this process lives (none while nothing unpinned is kept), and a purge as the keyboard starts and each time it
    // shows. The timer counts only while the phone is awake and never sees a clock moved on, so the screen coming on and
    // a clock change purge too, listened for only while a text waits to expire. No alarm, no permission, nothing that
    // keeps Hex running; if Android has stopped Hex, the next start purges.
    private val expiry = Handler(Looper.getMainLooper())
    private val expire = Runnable { expireClips() }
    private val wakeOrClock = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = expireClips()
    }
    private var awaitingExpiry = false
    private fun expireClips() {
        expiry.removeCallbacks(expire)
        val next = if (feedback.clipboardHistory) ClipboardHistory.purge(this) else null
        if (next != null) expiry.postDelayed(expire, (next - System.currentTimeMillis()).coerceAtLeast(0))
        awaitExpiry(next != null)
        // Labs › Keyboard › Offer what I just copied: a new copy, or one gone, shows in an open strip at once.
        if (feedback.offerCopied || feedback.clipboardHistory || screenshots != null) view?.clipboardChanged()
    }
    private fun awaitExpiry(await: Boolean) {
        if (await == awaitingExpiry) return
        awaitingExpiry = await
        if (!await) return unregisterReceiver(wakeOrClock)
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_TIME_CHANGED) }
        // Registered directly, not through ContextCompat: before Android 13 that needs the
        // DYNAMIC_RECEIVER_NOT_EXPORTED permission the manifest removes, and throws without it. Both actions are
        // protected system broadcasts, so no other app can send them on Android 12 either.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerReceiver(wakeOrClock, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(wakeOrClock, filter)
    }
    internal val privateCopies get() = BuildConfig.DEBUG && feedback.privateCopiesSince > 0
    internal val clipboardPageAllowed get() = feedback.clipboardHistory && (!engine.secure || privateCopies)

    /** A deliberate history tap may paste into a password field. Never offer tools,
     * read editor text or learn from the paste in order to do so. */
    internal fun pasteHistory(item: ClipboardItem) {
        if (!clipboardPageAllowed || item.image != null || item.sensitive && !privateCopies ||
            item !in ClipboardHistory.items(this)) return
        pasteCopiedText(item.pasteText)
    }

    /** Ordinary clipboard chip and extracted parts stay out of password fields. */
    internal fun pasteCopied(text: String) {
        if (engine.secure) return
        pasteCopiedText(text)
    }
    private fun pasteCopiedText(text: String) {
        val committed = gifEditor?.paste(text) ?: currentInputConnection?.commitText(text, 1)
        if (committed == true) engine.pasted()
    }

    override fun onCreate() {
        setTheme(R.style.HexIme)
        super.onCreate()
        getSharedPreferences("typing", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(typingChanged)
        contentResolver.registerContentObserver(UserDictionary.Words.CONTENT_URI, true, dictionaryChanged)
        capture = MicCapture(applicationContext, LocalSpeech(applicationContext), DictationPlace.Keyboard, update = ::showStatus, meter = ::showLevel,
            insert = ::commitSpeech)
        // The lab off is the keyboard it always was: never touch the system's subtype list for it.
        if (feedback.voiceOnly) VoiceOnly.setEnabled(this, true)
        collapsed = opensCollapsed()
        clipKeeper.sync()
        ClipboardHistory.changed = { expiry.post(expire) }
        expireClips()
        syncClipboardAccess()
    }
    override fun onEvaluateFullscreenMode() = false
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        matchNavigationBar()
        // A keyboard attached or folded away, or Android's "Show on-screen keyboard" changed: the strip or the keys.
        if (view != null && compactShown != hardwareStrip()) rebuildView()
    }

    /** The strip and the keys swapped while the same field stays open ([KeyboardView] built again at once). */
    private fun rebuildView() {
        val old = view ?: return
        old.cancelGestures(); old.reset()
        setInputView(inputView())
        if (!isInputViewShown) return
        engine.configureTyping(keepWord = true); view?.status(capture.phase, idleHint())
        viewing = true; watchClipboard()
    }

    /** HexIme's navigation bar colour and icon tint reach the window once, in the light or dark mode it was made in;
     * the keys follow a later switch, so the bar under them (Android's back and switcher) is set again to match. */
    private fun matchNavigationBar() {
        val w = window?.window ?: return
        @Suppress("DEPRECATION") // Still the colour Android draws under the IME's back and switcher buttons.
        w.navigationBarColor = getColor(R.color.keyboard)
        val light = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        w.insetsController?.setSystemBarsAppearance(if (resources.getBoolean(R.bool.light_bars)) light else 0, light)
    }
    override fun onCreateInputView(): View = inputView()

    /** Labs › Keyboard › Hardware keyboard: Android hides the whole input view (mic and strip included) while a
     * physical keyboard is attached, so Hex answers with its strip instead. Any other case is Android's to decide. */
    override fun onEvaluateInputViewShown(): Boolean = hardwareStrip() || super.onEvaluateInputViewShown()

    /** The same for Android's own second check: without it the keys stay hidden even when the input view says it
     * wants to show (the "Show on-screen keyboard" setting is off while a keyboard is attached). */
    override fun onShowInputRequested(flags: Int, configChange: Boolean): Boolean =
        hardwareStrip() || super.onShowInputRequested(flags, configChange)

    /** Whether the showing is Labs › Keyboard › Hardware keyboard's strip: the lab is on, a Bluetooth or USB keyboard
     * is attached, and the person has not asked Android to keep the on-screen keyboard up with it. The voice bar,
     * whose showing is explicit, is never replaced. */
    internal fun hardwareStrip(): Boolean = barKind() == null && HardwareKeyboard.strip(feedback.hardwareKeyboard,
        resources.configuration.keyboard, resources.configuration.hardKeyboardHidden, showImeWithHardKeyboard())

    /** Android's "Show on-screen keyboard" while a physical keyboard is attached: on, the keys are the person's own
     * choice and Hex only reads what is typed. Some makers keep this in their own settings; a read that fails is the
     * off Hex needs. */
    private fun showImeWithHardKeyboard(): Boolean = try {
        // Settings.Secure.SHOW_IME_WITH_HARD_KEYBOARD, which the public SDK doesn't expose.
        Settings.Secure.getInt(contentResolver, "show_ime_with_hard_keyboard", 0) == 1
    } catch (_: RuntimeException) {
        false
    }

    /** The bar for the voice subtype with the lab on, or the collapsed bar, else the full keyboard. */
    private fun inputView(): View {
        view?.finishGifSearch(false, false)
        bar?.removeCallbacks(pendingLeave)
        val kind = barKind()
        if (kind != null) {
            view = null; engine.surface = null
            return VoiceBarView(this, ::tapVoice, ::cancelVoiceOnly, collapsed = kind).also { bar = it; left = false }
        }
        bar = null
        val compact = hardwareStrip()
        compactShown = compact
        return KeyboardView(this, this, compact).also {
            it.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) { viewing = false; watchClipboard() }
            })
            view = it; engine.surface = it
        }
    }

    /** The voice subtype, or its lab, changed under a shown or remembered view: swap it and start dictation.
     * [keepDictation]: collapsing or expanding the keys in the same field, so a dictation going on carries over. */
    private fun modeChanged(subtype: InputMethodSubtype? = null, keepDictation: Boolean = false) {
        // The voice subtype's bar takes over: coming back to Hex's keyboard subtype shows the keys, not the collapsed bar
        // (unless Labs › Keyboard › Voice bar from the keyboard switcher opens that one as the bar too).
        if (voiceOnly(subtype)) collapsed = onSwitch()
        if (barKind(subtype) == bar?.collapsed) return
        if (view == null && bar == null) return // Nothing shown yet: onCreateInputView picks the mode.
        // Neither mode inherits a dictation started in the other, except the keys and their collapsed bar.
        if (!keepDictation) capture.cancel() else { view?.cancelGestures(); view?.reset() }
        setInputView(inputView())
        if (!isInputViewShown) return
        val voice = bar
        if (voice != null) {
            if (voice.collapsed) {
                voice.status(capture.phase, barText(capture.phase)); viewing = true; watchClipboard()
                listenOnOpen()
            }
            else beginVoice()
        } else {
            // The swapped-in keyboard is shown for the first time: give it what onStartInputView would. Back from the
            // collapsed bar in the same field, a word half-typed before Voice only keeps its suggestions.
            engine.configureTyping(keepWord = keepDictation)
            view?.status(capture.phase, idleHint())
            Updates.keyboardShown(this, engine.secure) { view?.notice(it) }
            viewing = true
            watchClipboard()
            // Only Show keyboard (or the lab going off) offers a dictation waiting from the collapsed bar; the voice
            // subtype coming back to the keys stays as it was.
            if (keepDictation) offerKept()
        }
    }
    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        currentSubtype = newSubtype
        modeChanged(newSubtype)
    }
    /** Labs › Keyboard › Key colors changed (tried in Hex's own settings, the keyboard may be showing): the keys are
     * built again in the new colours, at once unless a dictation is running; then the next showing has them. */
    private fun recolor() {
        val old = view ?: return
        if (old.colored(feedback.drawnKeyColor) || capture.phase != SpeechPhase.Idle) return
        old.cancelGestures(); old.reset()
        setInputView(inputView())
        if (!isInputViewShown) return
        engine.configureTyping(keepWord = true); view?.status(capture.phase, idleHint())
        viewing = true; watchClipboard()
    }

    /** The field's type as Hex last started in it: an app can change it in place (restarting the same box). */
    private var fieldType = 0 to 0
    private var fieldPackage: String? = null
    private var fieldId = 0
    private var typeChanged = false
    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        view?.finishGifSearch(false, false)
        typeChanged = restarting && fieldType != attribute.inputType to attribute.imeOptions
        fieldType = attribute.inputType to attribute.imeOptions
        val sameEditor = restarting && inField && !capture.importing && capture.phase != SpeechPhase.Idle &&
            !typeChanged && attribute.packageName == fieldPackage && attribute.fieldId == fieldId &&
            !FieldTyping.of(attribute.inputType, attribute.imeOptions).secure &&
            (attribute.fieldId > 0 || (attribute.initialSelStart == engine.selectionStart && attribute.initialSelEnd == engine.selectionEnd))
        fieldPackage = attribute.packageName
        fieldId = attribute.fieldId
        if (!sameEditor) nextEnglish = null
        // Another field never receives an old result: its dictation is kept to offer. An in-place restart on the
        // exact same editor while dictating (Compose recomposition, window resize) preserves the active dictation.
        field.started(attribute.packageName, sameField = sameEditor)
        if (!sameEditor) capture.leave()
        if (BuildConfig.DEBUG && inField && !imageField) privateUntil = System.currentTimeMillis()
        engine.startInput(attribute, keepState = sameEditor)
        inField = true
        recordingTarget?.returnedTo(recordingEditor(), field.current)
        syncClipboardAccess()
    }
    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        refreshContacts()
        matchNavigationBar()
        // Some Android builds suppress clipboard events while the IME is hidden.
        // Reconcile text as well as images, using their original copy times.
        clipKeeper.copied(recovering = true)
        expireClips()
        // A subtype or lab change may have arrived while no view existed: it shows the right one.
        if (voiceOnly()) collapsed = onSwitch()
        val kind = barKind()
        if (kind != bar?.collapsed || (kind == null && view == null)) setInputView(inputView())
        bar?.takeIf { it.collapsed }?.let {
            // The collapsed bar stays idle in a new field until its Hex key is tapped, except as it opens with Labs ›
            // Keyboard › Voice bar from the keyboard switcher on.
            it.status(capture.phase, barText(capture.phase))
            viewing = true; watchClipboard()
            listenOnOpen()
            return
        }
        if (bar != null) {
            // A restart after the bar asked to leave (text inserted, or Android's picker standing in for a
            // switch) keeps it idle instead of recording the same field again.
            if (VoiceOnly.startsOnShow(restarting, left)) beginVoice()
            else bar?.status(SpeechPhase.Idle, getString(R.string.voice_only_hint))
            viewing = true
            return
        }
        // Settings › Keyboard › Height or Labs › Keyboard › Key colors changed while a dictation ran: the new keys
        // now, before they show. Labs › Keyboard › Hardware keyboard's lab may have changed too: the strip or the keys.
        if (view?.sized(feedback.heightShare) == false || view?.colored(feedback.drawnKeyColor) == false ||
            (view != null && view?.compact != hardwareStrip())) setInputView(inputView())
        view?.cancelGestures()
        // Another type in the same box: back to its keys, as a new field opens (configureTyping draws them).
        if (typeChanged) view?.closeMenu(configure = false)
        engine.configureTyping()
        view?.status(capture.phase, idleHint())
        // Hex Preview's update line (Play builds have none); never in a password field.
        Updates.keyboardShown(this, engine.secure) { view?.notice(it) }
        if (BuildConfig.DIAGNOSTICS) Diagnostics.keyboardShown(this, info.packageName, engine.secure) { view?.notice(it) }
        viewing = true
        watchClipboard()
        offerKept()
    }
    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
                                   candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        editorEngine.updateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
    }

    // Android 11's inline autofill suggestions (Labs › Keyboard › Password manager suggestions): the
    // service builds the chips and fills the field when one is tapped; Hex asks for them and lays
    // them out, and never reads one. Off, no request is made, so the system's own autofill dropdown
    // is exactly as before.
    /** A response's inflation still running when the strip moves on is dropped, not shown late. */
    private var inlineGeneration = 0
    /** The strip's inline chips go: a new field, the keyboard hiding, or the lab turning off. */
    private fun clearInline() {
        inlineGeneration++
        view?.inlineSuggestions(emptyList(), emptyList())
    }
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        // The voice-only bar has no strip to show chips in: asking would put Android in inline mode
        // where nothing shows them, so the system's own autofill UI would never appear either.
        if (gifEditor != null || !feedback.passwordManagerSuggestions || barKind() != null) return null
        val density = resources.displayMetrics.density
        val strip = (if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
            KeyboardMetrics.STRIP_LANDSCAPE else KeyboardMetrics.STRIP) * density
        val height = InlineAutofill.chipHeight(strip.roundToInt(), density)
        val widths = InlineAutofill.chipWidths(density)
        // Password managers draw their own chip only when the style bundle carries the androidx
        // UiVersions they know; its text follows the strip's. The chip's background is set too,
        // tinted with the key colour: left out, the service draws its own white pill, and the
        // strip's light dark-mode text on it was unreadable (#2888).
        val chip = ViewStyle.Builder().setBackground(
            Icon.createWithResource(this, R.drawable.autofill_chip).setTint(getColor(R.color.key)))
            .build()
        val style = InlineSuggestionUi.newStyleBuilder()
            .setChipStyle(chip)
            .setTitleStyle(TextViewStyle.Builder().setTextColor(getColor(R.color.ink))
                .setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f).build())
            .setSubtitleStyle(TextViewStyle.Builder().setTextColor(getColor(R.color.quiet))
                .setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f).build())
            .build()
        val spec = InlinePresentationSpec.Builder(Size(widths.first, height), Size(widths.last, height))
            .setStyle(UiVersions.newStylesBuilder().addStyle(style).build())
            .build()
        return InlineSuggestionsRequest.Builder(listOf(spec))
            .setMaxSuggestionCount(InlineAutofill.MAX)
            .build()
    }
    /** The service's answer. A tap lets Android fill the field; Hex never reads a login, a code or
     * a card. The unpinned chips fill the scrolling row and the pinned ones sit at its edge. */
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        if (gifEditor != null || !feedback.passwordManagerSuggestions || barKind() != null) return false
        val strip = view ?: return false
        val suggestions = response.inlineSuggestions
        val split = InlineAutofill.split(suggestions.map { it.info.isPinned })
        // A new answer replaces the old row at once, then each chip appears as its inflation
        // lands: one that never does cannot keep stale chips up or hold back the rest.
        val generation = ++inlineGeneration
        strip.inlineSuggestions(emptyList(), emptyList())
        if (suggestions.isEmpty()) return true
        val views = arrayOfNulls<View>(suggestions.size)
        for (index in suggestions.indices) {
            val suggestion = suggestions[index]
            suggestion.inflate(this, Size(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), mainExecutor) { content ->
                if (generation != inlineGeneration || view !== strip) return@inflate
                views[index] = content
                strip.inlineSuggestions(
                    split.unpinned.mapNotNull { views[it] }, split.pinned.mapNotNull { views[it] })
            }
        }
        return true
    }

    /** The strip's Paste tool: the editor's own paste, so Hex never reads the clipboard itself. */
    internal fun pasteClipboard() {
        if (gifEditor != null) {
            clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.let { pasteCopiedText(it.toString()) }
            return
        }
        if (!engine.secure && currentInputConnection?.performContextMenuAction(android.R.id.paste) == true) engine.pasted()
    }
    /** Labs › Keyboard › Clipboard keys' Copy: the selection, or the whole field when nothing is selected, as an ordinary
     * copy (Android 13 and later show their own copied preview), so Clipboard history keeps it by its usual rules.
     * Never in a password field; a field whose text Hex can't read (a terminal's `TYPE_NULL` editor) copies nothing. */
    internal fun copyField() {
        if (engine.secure) return
        gifEditor?.let { bar ->
            bar.copyText()?.let { clipboard?.setPrimaryClip(ClipData.newPlainText(null, it)) }
            return
        }
        val ic = currentInputConnection ?: return
        val text = ClipboardKeys.copied(ic.getSelectedText(0)) {
            ic.getExtractedText(ExtractedTextRequest(), 0)?.text
                ?: "${ic.getTextBeforeCursor(COPY_FALLBACK_CHARS, 0) ?: ""}${ic.getTextAfterCursor(COPY_FALLBACK_CHARS, 0) ?: ""}"
        } ?: return
        clipboard?.setPrimaryClip(ClipData.newPlainText(null, text))
    }
    /** The strip's Settings tool: Hex opens on its Keyboard page, not Home. */
    internal fun openKeyboardSettings() = startActivity(Intent(this, MainActivity::class.java)
        .putExtra(MainActivity.EXTRA_PAGE, MainActivity.PAGE_KEYBOARD)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))

    /** Settings › Keyboard › Height or Labs › Keyboard › Custom height changed: the keys are built again at the new size, at once unless a
     * dictation is running (its bar stays until it ends; the next time the keyboard opens has them). */
    private fun resize() {
        val old = view ?: return
        if (old.sized(feedback.heightShare) || capture.phase != SpeechPhase.Idle) return
        old.cancelGestures(); old.reset()
        setInputView(inputView())
        if (isInputViewShown) { engine.configureTyping(keepWord = true); view?.status(capture.phase, idleHint()) }
    }

    internal fun nextIme() {
        capture.cancel()
        if (!switchToNextInputMethod(false)) getSystemService(InputMethodManager::class.java).showInputMethodPicker()
    }
    private fun idleHint(): String = when {
        engine.secure -> getString(R.string.keyboard_hint_password)
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
            getString(R.string.keyboard_hint_microphone)
        // Labs › Keyboard › Hardware keyboard: the hint names the chord picked, or only the Hex key with none.
        compactShown -> feedback.hardwareShortcut.hint(this)
        else -> getString(R.string.keyboard_hint_hold)
    }
    internal fun removePersonalWord(entry: DictionaryEntry, done: (Boolean) -> Unit) {
        engine.removingPersonalWord(entry)
        words.execute {
            val removed = entry.remove(contentResolver)
            if (removed) added.clear()
            main.post {
                if (removed) engine.personalWordsChanged()
                done(removed)
            }
        }
    }

    // Labs › Keyboard › Learn new words: what this process added, touched only on the words thread.
    private val added = HashSet<String>()
    /** Labs › Keyboard › Learn new words: [word] joins Android's personal dictionary off the main thread (the content
     * observer then reads it back), and the strip says so until typing starts; a tap on the line takes it out again. */
    private fun learnWord(word: String, language: String) {
        words.execute {
            // The same word kept twice before the dictionary is read back (its chip tapped again) is added once.
            val key = "$language:${word.lowercase()}"
            if (!added.add(key)) return@execute
            if (!PersonalDictionary.add(this, word, language)) { added.remove(key); return@execute }
            main.post {
                // Another notice (Hex Preview's update line) keeps the line, and this one gives the strip back to its
                // suggestions after a few seconds if no key took it away first.
                val strip = view ?: return@post
                if (strip.shownNotice != null) return@post
                val note = StripNotice(getString(R.string.keyboard_note_learned, word), getString(R.string.keyboard_note_dismiss),
                    tap = { words.execute { PersonalDictionary.remove(contentResolver, word, language); added.remove(key) } },
                    dismiss = {})
                strip.notice(note)
                main.postDelayed({ if (view?.shownNotice === note) view?.notice(null) }, LEARNED_NOTICE_MS)
            }
        }
    }
    /** A swipe in a dictation language without a typing model types nothing: the strip names the language until typing
     * starts, a tap or its ✕ (in place of Hex Preview's update line, which comes back in the next field). */
    private fun swipeUnavailable() {
        val language = swipeUnreadableIn(feedback.pinnedLayout, preferences.spoken) ?: return
        view?.notice(StripNotice(getString(R.string.keyboard_note_swipe, language), getString(R.string.keyboard_note_dismiss),
            tap = {}, dismiss = {}))
    }
    /** The next dictation's options. With Labs › Dictation › Words in the field on, the names and terms around the
     * cursor and in the selection join its hints, read once now and dropped with the dictation: never in a password,
     * email or number field, a terminal's, or one that asks not to be learned from. Nothing read is kept or logged. */
    private fun dictationOptions(): SpeechOptions {
        var options = preferences.options(nextEnglish)
        // Search has no app draft, signature, or correction history of its own.
        if (gifEditor != null) {
            val ranker = if (neural != null && options.acceptsTypingHints && options.clean &&
                options.cleanupMode.usesS1 && options.style != Style.Verbatim) {
                neural.prepareSpeech()
                VoiceRanker(neural::prefersSpelling)
            } else null
            return options.copy(learnFixes = false, ramblerRanker = ranker)
        }
        val voice = BuildConfig.DEBUG && feedback.voiceHints && options.acceptsTypingHints
        val npu = options.npuEnglish && options.acceptsTypingHints
        val rambler = neural != null && options.acceptsTypingHints && options.clean &&
            options.cleanupMode.usesS1 && options.style != Style.Verbatim
        if (!rambler && !preferences.fieldWords && !voice && !(npu && feedback.voiceContacts)) return options
        val editor = currentInputEditorInfo ?: return options
        val kind = FieldTyping.of(editor.inputType, editor.imeOptions)
        if (!FieldWords.allowed(kind.secure, kind.words, kind.keyEvents, kind.learns)) return options
        if (rambler && kind.allowsContext(editor.inputType)) {
            neural.prepareSpeech()
            options = options.copy(ramblerRanker = VoiceRanker(neural::prefersSpelling))
        }
        if (npu && kind.allowsContext(editor.inputType)) {
            val prefs = feedback
            val speech = preferences
            val index = if (prefs.voiceContacts) contacts.also { it.refresh() } else null
            options = options.copy(npuContext = NpuHintContext(
                recent = if (voice) engine.recentVoice?.snapshot().orEmpty() else emptyList(),
                typing = { prefs.voiceHints },
                contacts = { if (prefs.voiceContacts) index?.forVoice() else null },
                field = { speech.fieldWords }
            ))
        }
        if (voice && kind.allowsContext(editor.inputType)) {
            val prefs = feedback
            val cached = engine.englishPersonalWords()
            val app = applicationContext
            val hints = TypingVoiceHints({ prefs.voiceHints }, { prefs.journal.enabled })
            if (npu) hints.loadPhrases(prefs.journal)
            hints.load(words, prefs.journal, dictionary = {
                // The collapsed voice bar may start without an English key plane.
                cached ?: PersonalWords.read(app.contentResolver, TypingModel.sharedAsset(app.assets, "en"))
            }, blocked = { original, target -> prefs.blocked("en", original, target) })
            options = options.copy(typingHints = hints)
        }
        if (!preferences.fieldWords) return options
        val ic = currentInputConnection ?: return options
        // Each read waits on the app's main thread (up to 2 s) before the microphone opens, so the selection is asked
        // for only while the one the field last reported is unknown or not empty, as KeyboardEngine does.
        val start = engine.selectionStart
        val end = engine.selectionEnd
        val selected = if (start >= 0 && end >= 0 && start == end) null else ic.getSelectedText(0)?.toString()
        val text = FieldWords.around(ic.getTextBeforeCursor(FieldWords.BEFORE, 0)?.toString(), selected,
            ic.getTextAfterCursor(FieldWords.AFTER, 0)?.toString())
        // German capitalizes every noun, so a capital alone says nothing about a name there.
        val capitals = DictationLanguage.German !in options.languages
        options.npuContext?.draft(text.take(FieldWords.BEFORE + FieldWords.AFTER + 512))
        return options.withFieldHints(FieldWords.extract(text, options.recognitionHints, capitals))
    }
    internal fun beginSpeech(): Boolean {
        if (engine.secure || currentInputConnection == null || !capture.canStart ||
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            view?.status(capture.phase, idleHint())
            return false
        }
        engine.clearForDictation()
        capture.start(dictationOptions(), gifEditor?.session?.ticket ?: field.current)
        nextEnglish = null
        return true
    }
    internal fun toggleSpeech() = when (capture.phase) {
        // A dictation may start while the one before still transcribes; texts go in in order.
        SpeechPhase.Idle, SpeechPhase.Transcribing -> { beginSpeech(); Unit }
        SpeechPhase.Opening, SpeechPhase.Listening -> finishSpeech()
    }
    internal fun finishSpeech() {
        if (capture.phase == SpeechPhase.Listening || capture.phase == SpeechPhase.Opening) capture.finish()
    }
    internal fun cancelSpeech() = capture.cancelLatest()

    /** The bar records as it appears, with [beginSpeech]'s guards: a field or microphone that can't dictate
     * says why in the bar, which keeps its ✕ to go back. */
    private fun beginVoice() {
        val voice = bar ?: return
        voice.removeCallbacks(pendingLeave)
        left = false
        val blocked = when {
            engine.secure -> getString(R.string.keyboard_hint_password)
            currentInputConnection == null -> getString(R.string.voice_only_unavailable)
            !capture.canStart -> getString(R.string.keyboard_note_microphone)
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                getString(R.string.keyboard_hint_microphone)
            else -> null
        }
        if (blocked != null) { voice.status(SpeechPhase.Idle, blocked); return }
        engine.clearForDictation()
        capture.start(dictationOptions(), gifEditor?.session?.ticket ?: field.current)
        nextEnglish = null
    }
    /** The bar's ✓: finish the dictation, or start one again after a blocked or failed start. */
    private fun tapVoice() {
        if (bar == null) return
        when (capture.phase) {
            SpeechPhase.Idle -> beginVoice()
            SpeechPhase.Opening, SpeechPhase.Listening -> finishSpeech()
            SpeechPhase.Transcribing -> Unit
        }
    }
    /** Labs › Keyboard › Voice bar from the Hex menu: the menu's Voice only collapses the keys into the bar in this
     * field; the text, the cursor and the field stay, as does a dictation still transcribing. */
    internal fun collapseKeys() {
        if (!feedback.voiceBarFromMenu || engine.secure) return
        collapsed = true
        modeChanged(keepDictation = true)
    }
    /** The collapsed bar's Show keyboard: the keys again in the same field. A recording finishes as with ✓, so what
     * was said still goes in. */
    private fun expandKeys() {
        finishSpeech()
        collapsed = false
        switcher.stay()
        modeChanged(keepDictation = true)
    }
    /** The bar's ✕: always leaves, even when an automatic leave only opened Android's picker. The collapsed bar's
     * first key is Show keyboard instead. */
    private fun cancelVoiceOnly() {
        if (bar?.collapsed == true) { expandKeys(); return }
        cancelSpeech()
        left = false
        leaveVoiceOnly()
    }
    /** The bar is done: back to the keyboard that opened it, or Android's picker when there is none. A picker
     * is not a leave (Hex is still up), so only ✕ asks again; its note never does. */
    private fun leaveVoiceOnly() {
        val voice = bar ?: return
        // The collapsed bar is the full keyboard's own: it stays, idle, for the next dictation, unless Hex was switched to
        // just for this one.
        if (left || (voice.collapsed && !collapsedLeaves()) || !isInputViewShown) return
        left = true
        voice.removeCallbacks(pendingLeave)
        if (voice.collapsed) {
            // With no keyboard to go back to, the bar stays instead of opening Android's picker.
            if (!switchToPreviousInputMethod()) switcher.stay()
            return
        }
        // Voice only may go back to Hex's own keyboard, whose bar must not record the same field again.
        switcher.waitForTap()
        if (!switchToPreviousInputMethod()) getSystemService(InputMethodManager::class.java).showInputMethodPicker()
    }
    /** Whether the collapsed bar goes back after a dictation. A text still waiting for its field keeps it: leaving would
     * drop the text. */
    private fun collapsedLeaves() = onSwitch() && switcher.returns && kept == null
    private fun showStatus(phase: SpeechPhase, note: String?) {
        if (phase == SpeechPhase.Idle) recordingTarget = null
        // Hands-free dictation can outlast the display timeout; a hidden IME would cancel it.
        window?.window.keepAwake(phase)
        val spoken = speechNote(note)
        val voice = bar
        if (voice != null) {
            voice.status(phase, spoken ?: barText(phase))
            if (voice.collapsed && !collapsedLeaves()) return
            // A failed dictation says so for a moment before the keyboard comes back, unless its text
            // already went back: the 1-minute stop inserts and then adds that note.
            if (spoken != null && phase == SpeechPhase.Idle && !left) {
                voice.removeCallbacks(pendingLeave)
                voice.postDelayed(pendingLeave, VOICE_NOTE_MS)
            }
            return
        }
        view?.status(phase, spoken ?: idleHint(), note != null)
    }
    /** The bar's line for [phase] when there is no note. */
    private fun barText(phase: SpeechPhase) = getString(when (phase) {
        SpeechPhase.Opening, SpeechPhase.Listening -> R.string.voice_only_listening
        SpeechPhase.Transcribing -> R.string.keyboard_transcribing
        SpeechPhase.Idle -> when {
            bar?.collapsed != true -> R.string.voice_only_hint
            kept?.let(::offerable) == true -> R.string.voice_bar_kept
            else -> R.string.voice_bar_hint
        }
    })
    private fun showLevel(level: Float) {
        bar?.setLevel(level); view?.setLevel(level)
    }
    /** A dictation's text, for the field it was spoken in ([spokenIn]): typed there even with the keyboard hidden, or
     * dropped when that field is gone. */
    private fun commitSpeech(text: String, heard: String, options: SpeechOptions, spokenIn: Int) {
        // A late search recording must never reach a chat or the kept-text offer.
        if (spokenIn < 0) {
            if (spokenIn == gifEditor?.session?.ticket) gifEngine?.insertDictation(text, if (options.translate) "en" else options.spoken.code)
            return
        }
        if (gifEditor != null) return
        if (field.takes(spokenIn, currentInputConnection != null, engine.secure)) insertSpoken(text, heard, options)
        else keep(text, heard, options, field.appOf(spokenIn))
        leaveVoiceOnly()
    }
    private fun insertSpoken(text: String, heard: String, options: SpeechOptions) {
        // Read now, so a toggle or text changed while it transcribed applies to this dictation. Hex's own
        // fields, such as Settings' practice box, never get the signature.
        val own = currentInputEditorInfo?.packageName == packageName
        val signed = if (own) null else Signature.append(text, preferences.signatureText, preferences.signature,
            preferences.signatureSameLine)
        engine.insertDictation(signed ?: text, if (options.translate) "en" else options.spoken.code, signed != null,
            heard, options.learnFixes && preferences.learnFixes && !options.translate)
    }

    /** A dictation whose field went away, held in memory only for [KEPT_MS], never written to disk, the clipboard or a
     * log. The strip offers it once, in a field of the same app that isn't a password one; it goes when inserted,
     * dismissed, when that showing ends, or after [KEPT_MS]. Several join in the order they were spoken. */
    private class Kept(val text: String, val heard: String, val options: SpeechOptions, val app: String) {
        var offered = false
    }
    private var kept: Kept? = null
    private val main = Handler(Looper.getMainLooper())
    private val forgetKept = Runnable { dropKept() }
    private fun keep(text: String, heard: String, options: SpeechOptions, app: String?) {
        if (app == null) return
        val earlier = kept?.takeIf { it.app == app && !it.offered }
        kept = Kept(earlier?.let { it.text + " " + text } ?: text, earlier?.let { it.heard + " " + heard } ?: heard, options, app)
        main.removeCallbacks(forgetKept)
        main.postDelayed(forgetKept, KEPT_MS)
        offerKept()
    }
    private fun offerable(waiting: Kept) = !waiting.offered && isInputViewShown && currentInputConnection != null &&
        DictationField.offersKept(waiting.app, currentInputEditorInfo?.packageName, engine.secure)
    private fun offerKept() {
        val waiting = kept ?: return
        if (!offerable(waiting)) return
        // The collapsed bar has no strip: its line says a dictation waits, and Show keyboard offers it there.
        val voice = bar
        if (voice?.collapsed == true) { if (capture.phase == SpeechPhase.Idle) voice.status(SpeechPhase.Idle, barText(SpeechPhase.Idle)); return }
        val strip = view ?: return
        waiting.offered = true
        strip.notice(StripNotice(getString(R.string.keyboard_kept), getString(R.string.keyboard_kept_discard),
            tap = { insertKept(waiting) }, dismiss = { dropKept() }))
    }
    private fun insertKept(waiting: Kept) {
        if (kept !== waiting) return
        dropKept()
        if (currentInputConnection != null && DictationField.offersKept(waiting.app, currentInputEditorInfo?.packageName, engine.secure))
            insertSpoken(waiting.text, waiting.heard, waiting.options)
    }
    private fun dropKept() {
        val had = kept != null
        kept = null; main.removeCallbacks(forgetKept)
        // The collapsed bar's "dictation waiting" line goes with it.
        val voice = bar
        if (had && voice?.collapsed == true && capture.phase == SpeechPhase.Idle) voice.status(SpeechPhase.Idle, barText(SpeechPhase.Idle))
    }
    /** The keyboard goes away. Hidden with its field still there (an app hiding it, Back), a recording stops as with ✓
     * and its text still goes into that field; with the field gone ([fieldGone]), it stops the same way and its text is
     * kept to offer, never typed into another field. Either way the microphone closes now. A kept dictation the strip
     * already offered goes with this showing. */
    private fun leaveEditor(fieldGone: Boolean) {
        bar?.removeCallbacks(pendingLeave)
        viewing = false; watchClipboard()
        taken.clear()
        // The chord's Space may lift elsewhere: a later plain Space must neither be swallowed nor finish a dictation.
        shortcutDown = false; shortcutHolds = false
        clearInline(); view?.reset(); view?.cancelGestures(); engine.leave(); nextEnglish = null
        if (fieldGone) capture.leave() else finishSpeech()
        if (kept?.offered == true) { dropKept(); view?.notice(null) }
    }
    // Labs › Keyboard › Emoji search: Back while it is open leaves the search and the panel for the letters, typing into
    // the field again, instead of hiding the keyboard. Android 13 and later deliver Back to the keyboard's window as a
    // back callback, held only while the search is open; Android 12 sends the key.
    private fun leaveSearch() { view?.backFromSearch() }
    private val searching get() = gifEditor != null || view?.searchingEmoji == true
    private var backRegistered = false
    private val searchBack: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        android.window.OnBackInvokedCallback { leaveSearch() } else null
    internal fun emojiSearchOpen(open: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val callback = searchBack as android.window.OnBackInvokedCallback
        val dispatcher = window?.onBackInvokedDispatcher ?: return
        val register = open || gifEditor != null
        if (register == backRegistered) return
        backRegistered = register
        if (register) dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
        else dispatcher.unregisterOnBackInvokedCallback(callback)
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && searching) { event.startTracking(); return true }
        // Labs › Keyboard › Hardware keyboard: Ctrl+Space (or the shortcut picked) dictates and, in a field Hex can
        // correct, letters, spaces and marks are typed through its own model; every other key stays the app's. The
        // lab off, no key is looked at.
        if (keysOfHardwareKeyboard()) {
            if (shortcutDown && keyCode == KeyEvent.KEYCODE_SPACE && event.repeatCount > 0) return true
            when (HardwareKeyboard.action(keyCode, event.metaState, event.unicodeChar, feedback.hardwareShortcut)) {
                HardwareKeyboard.Action.Dictate -> {
                    if (event.repeatCount == 0) {
                        shortcutDown = true
                        shortcutHolds = when (capture.phase) {
                            SpeechPhase.Idle, SpeechPhase.Transcribing -> beginSpeech() && feedback.hardwareShortcutHold
                            SpeechPhase.Opening, SpeechPhase.Listening -> { finishSpeech(); false }
                        }
                    }
                    taken.add(keyCode); return true
                }
                HardwareKeyboard.Action.Delete -> if (typesHardwareKeys()) {
                    engine.hardwareBackspace()
                    taken.add(keyCode); return true
                }
                HardwareKeyboard.Action.Finish -> engine.hardwareFinish()
                HardwareKeyboard.Action.Type -> if (typesHardwareKeys()) {
                    val char = event.unicodeChar.toChar()
                    val typed = when {
                        char.isLetter() -> engine.hardwareLetter(char.toString())
                        // A quote inside a word joins it, as the keys' own quote does.
                        char == '\'' || char == '"' -> { engine.quote(char); true }
                        else -> { engine.type(char.toString()); true }
                    }
                    if (typed) { taken.add(keyCode); return true }
                }
                HardwareKeyboard.Action.Pass -> Unit
            }
        }
        // Keep editing keys (including spaces and shortcuts) away from the app during local search.
        if (gifEditor != null && !event.isSystem) {
            when (keyCode) {
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> view?.finishGifSearch(true)
                KeyEvent.KEYCODE_ESCAPE -> leaveSearch()
                else -> gifEditor?.hardware(event)
            }
            taken.add(keyCode)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && searching) {
            if (event.isTracking && !event.isCanceled) leaveSearch()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_SPACE && shortcutDown) {
            shortcutDown = false
            // Hold the shortcut to talk: held past the hold delay, letting go finishes; a tap stays hands-free.
            if (shortcutHolds && HardwareShortcut.held(event.eventTime - event.downTime,
                    feedback.holdSpaceMillis(ViewConfiguration.getLongPressTimeout().toLong()))) finishSpeech()
            shortcutHolds = false
        }
        if (taken.remove(keyCode)) return true
        return super.onKeyUp(keyCode, event)
    }
    /** A physical keyboard is attached and Labs › Keyboard › Hardware keyboard is on: its keys are Hex's to read. */
    private fun keysOfHardwareKeyboard(): Boolean = feedback.hardwareKeyboard &&
        HardwareKeyboard.attached(resources.configuration.keyboard)
    /** Whether Hex types a physical key into the editor itself: a field the model reads words and corrections for, and
     * never under the voice bar, which has no text to type into. */
    private fun typesHardwareKeys() = bar == null && engine.hardwareTyping
    override fun onFinishInputView(finishingInput: Boolean) { leaveEditor(finishingInput); super.onFinishInputView(finishingInput) }
    override fun onFinishInput() {
        field.finished(); fieldPackage = null; fieldId = 0
        if (BuildConfig.DEBUG && inField && !imageField) privateUntil = System.currentTimeMillis()
        leaveEditor(fieldGone = true); inField = false; syncClipboardAccess(); super.onFinishInput()
    }
    // The keyboard dismissed: the next showing has its keys again (Labs › Keyboard › Voice bar from the Hex menu), or
    // the bar with Labs › Keyboard › Open as the voice bar on.
    override fun onWindowHidden() {
        leaveEditor(fieldGone = false); collapsed = opensCollapsed()
        if (onSwitch()) { switcher.closed(); feedback.staysOnHex = true }
        super.onWindowHidden()
    }
    // The speech model is a few hundred MB while loaded; give it back on memory pressure or background/hidden trim
    // (Android 14+ delivers TRIM_MEMORY_UI_HIDDEN and TRIM_MEMORY_BACKGROUND rather than RUNNING_*).
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) { neural?.clear(); SpeechModel.releaseSoon() }
    }
    override fun onDestroy() {
        RecordingPickerActivity.forget(recordingRequest)
        view?.finishGifSearch(false, false)
        neural?.close()
        if (BuildConfig.DEBUG) contacts.clear()
        dropKept()
        // Another keyboard was picked: the next switch to Hex goes back to it (Voice bar from the keyboard switcher).
        if (feedback.staysOnHex && !VoiceOnly.isPicked(this)) feedback.staysOnHex = false
        getSharedPreferences("typing", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(typingChanged)
        contentResolver.unregisterContentObserver(dictionaryChanged); words.shutdownNow()
        viewing = false; watchClipboard()
        main.removeCallbacks(retryClip)
        clipKeeper.stop()
        screenshots?.close(); screenshots = null
        ClipboardHistory.changed = null; expiry.removeCallbacks(expire); awaitExpiry(false)
        bar?.removeCallbacks(pendingLeave)
        view?.cancelGestures(); view = null; bar = null; engine.surface = null; capture.close(); super.onDestroy()
    }

    private companion object {
        /** A failed voice-only dictation's note stays this long before the keyboard comes back. */
        const val VOICE_NOTE_MS = 1_200L
        /** How long a dictation whose field went away waits, in memory only, to be offered. */
        const val KEPT_MS = 120_000L
        /** Labs › Keyboard › Learn new words' line gives the strip back after this long. */
        const val LEARNED_NOTICE_MS = 4_000L
        /** Clipboard keys' Copy reads this much either side of the cursor from an editor with no extracted text. */
        const val COPY_FALLBACK_CHARS = 10_000
    }
}
