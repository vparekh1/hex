package ly.anoma.hex

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import ly.anoma.hex.typing.TypingPreferences
import ly.anoma.hex.keyboard.ClipboardHistory
import ly.anoma.hex.keyboard.ScreenshotRules
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ly.anoma.hex.speech.*
import ly.anoma.hex.typing.TypingBenchmark

@Composable internal fun DevPlusRows(speech: SpeechPreferences, revision: Int, style: Style, clean: Boolean) {
    val app = LocalContext.current.applicationContext
    val selected = remember(revision) { speech.cleanupMode }
    var expanded by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val download by S1Model.state.collectAsState()
    val status by S1Worker.status.collectAsState()
    val installed = remember(download) { S1Model.installed(app) }
    val partial = remember(download) { S1Model.partialSize(app) > 0 }
    val detail = when {
        !clean -> "Enable cleanup for English dictation to use this mode."
        style == Style.Verbatim -> "Verbatim skips cleanup. Choose another style to use this mode."
        selected.usesS1 && !installed -> "Using Smart until you download S1-mini below."
        else -> "English keyboard dictation only. " + selected.description
    }
    Entry("Keyboard cleanup", detail, selected.name, { expanded = !expanded }, noteLines = 4)
    if (expanded) {
        for (mode in CleanupMode.entries) {
            Rule()
            Entry(mode.name, mode.description, if (mode == selected) "✓" else "", {
                speech.cleanupMode = mode
                expanded = false
            }, noteLines = 4)
        }
    }
    if (selected.usesS1 || installed || partial || download.busy || expanded) {
        Rule()
        when {
            download.busy -> Entry("S1-mini by Superwhisper", download.note, "Pause", S1Model::pause, titleLines = 3)
            installed -> {
                Entry("S1-mini by Superwhisper", "Verified 6-bit model. Runs on this device. " + status,
                    if (confirm) "Cancel" else "Remove", { confirm = !confirm }, titleLines = 3, noteLines = Int.MAX_VALUE)
                val state by S1Worker.backend.collectAsState()
                val backend = state ?: remember(app) { S1Worker.current(app) }
                Rule()
                val engine = backend.engine.label
                when {
                    backend.testing -> {
                        val progress by S1Worker.testStatus.collectAsState()
                        Entry("Testing $engine", "$progress\nAllow up to 5 minutes. Dictation uses Smart during the test.",
                            "Cancel", { S1Worker.useCpu(app) }, titleLines = 2, noteLines = Int.MAX_VALUE)
                    }
                    backend.enabled -> Entry("S1-mini on $engine", backend.note,
                        "Use CPU", { S1Worker.useCpu(app) }, titleLines = 2, noteLines = Int.MAX_VALUE)
                    else -> Entry("S1-mini on CPU", backend.note.ifBlank {
                        "CPU is the default. Each accelerator must pass three checks before use."
                    }, noteLines = Int.MAX_VALUE)
                }
                if (!backend.testing) {
                    for (target in S1Engine.entries) {
                        if (target == S1Engine.Cpu || target == backend.engine) continue
                        if (target == S1Engine.Hexagon && !S1Worker.elite) continue
                        val detail = when (target) {
                            S1Engine.Hexagon -> "Experimental. Uses Qualcomm Hexagon v81 if your phone allows access."
                            S1Engine.Draft -> "Experimental. Checks up to 16 copied tokens together. Avoid if your display has gone black during GPU use."
                            else -> "Conservative GPU mode. Generates one token at a time. Avoid if your display has gone black during GPU use."
                        }
                        Rule()
                        Entry(target.label, detail, "Enable", { S1Worker.test(app, target) }, titleLines = 2, noteLines = 7)
                    }
                }
                if (confirm) {
                    Rule()
                    Entry("Remove model?", "Intelligent and Rambler will fall back to Smart.",
                        "Remove", { confirm = false; S1Model.remove(app) }, noteLines = 3)
                }
            }
            else -> {
                Entry("S1-mini by Superwhisper", "623 MB from GitHub. Q6_K by tjmehta. Apache 2.0 with a naming term. Use Wi-Fi. " +
                    "Dictation stays on device. " + download.note,
                    if (partial) "Resume" else "Download", { S1Model.download(app) }, titleLines = 3, noteLines = 9)
                if (partial) {
                    Rule()
                    Entry("Partial download", value = "Delete", action = { S1Model.remove(app) })
                }
            }
        }
    }
}

@Composable internal fun TypingSpeedRow() {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("Test fixed English samples and save the faster CPU path for short and long predictions.") }
    val test: () -> Unit = {
        busy = true
        scope.launch {
            try {
                // Release the benchmark's thread-local native helpers when the test ends.
                note = Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
                    withContext(worker) { TypingBenchmark.run(app) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e !is Exception && e !is LinkageError && e !is OutOfMemoryError) throw e
                note = "Could not finish the speed test. Check the model installation and try again."
            } finally {
                busy = false
            }
        }
    }
    Entry("English typing speed", if (busy) "Timing the 38M model on this phone…" else note, "Test",
        if (busy) null else test, noteLines = 6)
}

@Composable internal fun ContactNamesRow(typing: TypingPreferences, revision: Int, dictation: Boolean = false) {
    fun set(value: Boolean) {
        if (dictation) typing.voiceContacts = value else typing.swipeContacts = value
    }
    val context = LocalContext.current
    var denied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        set(granted)
        denied = !granted
    }
    val allowed = context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    val enabled = remember(revision) { if (dictation) typing.voiceContacts else typing.swipeContacts }
    Toggle(if (dictation) "Dictate contact names" else "Swipe contact names", if (denied || (enabled && !allowed))
        "Contacts access is off. Allow Contacts in Android app permissions to use names."
        else if (dictation) "Help Parakeet on NPU recognize first and last names in English. Only names are read. They stay on this phone."
        else "Use first and last names after phrases like “call” or “thanks,” in English. Names stay in memory on your phone. Requires autocorrect.",
        enabled && allowed, noteLines = Int.MAX_VALUE) { on ->
        denied = false
        if (!on || allowed) set(on)
        else permission.launch(Manifest.permission.READ_CONTACTS)
    }
}

@Composable internal fun ClipboardImageRows(typing: TypingPreferences, revision: Int, history: Boolean) {
    val app = LocalContext.current.applicationContext
    val images = remember(revision) { typing.clipboardImagesSince > 0 }

    if (history) {
        Toggle("Clipboard images", "Show copied pictures in the strip for 2 minutes and keep them in Clipboard for an hour unless pinned. Skips sensitive copies. Turning this off deletes saved pictures.",
            images, noteLines = Int.MAX_VALUE) { on ->
            typing.clipboardImagesSince = if (on) System.currentTimeMillis() else 0L
            if (!on) ClipboardHistory.removeImages(app)
        }
        Rule()
    }
    ScreenshotToggle("Suggest screenshots",
        "Offer new screenshots for 2 minutes in compatible apps. Saving them to Clipboard is a separate choice.",
        remember(revision) { typing.screenshotsSince > 0 }) { typing.screenshotsSince = it }
    if (history && images) {
        ScreenshotToggle("Save screenshots to Clipboard",
            "Save new screenshots privately on this phone for an hour unless pinned, even if you delete the original. Turning this off stops new saves. Clear saved items in Clipboard.",
            remember(revision) { typing.screenshotHistorySince > 0 }) { typing.screenshotHistorySince = it }
    }
}

@Composable private fun ScreenshotToggle(title: String, detail: String, enabled: Boolean, setSince: (Long) -> Unit) {
    val app = LocalContext.current.applicationContext
    var denied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val granted = ScreenshotRules.allowed(app)
        setSince(if (granted) System.currentTimeMillis() else 0L)
        denied = !granted
    }
    val allowed = ScreenshotRules.allowed(app)
    Toggle(title, if (denied || (enabled && !allowed))
        "Allow all photos in Android app permissions to find new screenshots. Copied pictures work without photo access."
        else "$detail Requires access to all photos to find new screenshots.",
        enabled, noteLines = Int.MAX_VALUE) { on ->
        denied = false
        if (!on || allowed) setSince(if (on) System.currentTimeMillis() else 0L)
        else permission.launch(if (android.os.Build.VERSION.SDK_INT >= 34)
            arrayOf(ScreenshotRules.permission, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            else arrayOf(ScreenshotRules.permission))
    }
    Rule()
}
