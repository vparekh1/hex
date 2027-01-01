package ly.anoma.hex

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import ly.anoma.hex.typing.TypingPreferences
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
                val running by S1Worker.benchmark.collectAsState()
                val state by S1Worker.backend.collectAsState()
                val backend = state ?: remember(app) { S1Worker.current(app) }
                Rule()
                when {
                    running != null -> Entry(if (backend.enabled) "S1-mini on Vulkan" else "S1-mini on CPU",
                        "Dictation uses Smart during the test. Your selection stays the same.", noteLines = 4)
                    backend.testing -> {
                        val progress by S1Worker.testStatus.collectAsState()
                        Entry("Testing Vulkan", "$progress\nAllow up to 5 minutes. Dictation uses Smart during the test.",
                            "Cancel", { S1Worker.useCpu(app) }, noteLines = Int.MAX_VALUE)
                    }
                    backend.enabled -> Entry("S1-mini on Vulkan", backend.note.ifBlank { "Using the GPU for Intelligent and Rambler." },
                        "Use CPU", { S1Worker.useCpu(app) }, noteLines = Int.MAX_VALUE)
                    else -> Entry("S1-mini on CPU", backend.note.ifBlank { "CPU recommended. Avoid Vulkan if your screen has gone black during GPU use." },
                        "Test Vulkan", { S1Worker.test(app) }, noteLines = Int.MAX_VALUE)
                }
                if (!backend.testing) {
                    for (kind in S1Worker.Benchmark.entries) {
                        val result by kind.result.collectAsState()
                        val compare = kind == S1Worker.Benchmark.Compare
                        val title = if (compare) "S1-mini CPU vs Vulkan" else "S1-mini CPU benchmark"
                        Rule()
                        val needsVulkan = compare && !backend.enabled
                        val note = when {
                            needsVulkan -> "Tap Test Vulkan above first to compare Rambler on CPU and GPU."
                            result.isNotBlank() -> result
                            compare -> "Compare the wait after Stop for the same 2, 3 and 5 minutes of English dictation. Uses fixed text, no microphone."
                            else -> "Estimate the wait after 2, 3 and 5 minutes of English dictation with Rambler. Uses fixed text, no microphone."
                        }
                        val label = when {
                            running == kind -> "Cancel"
                            compare -> "Compare"
                            else -> "Test"
                        }
                        val action: (() -> Unit)? = when {
                            running == kind -> S1Worker::cancelBenchmark
                            running != null || needsVulkan -> null
                            else -> { { S1Worker.startBenchmark(app, kind) } }
                        }
                        Entry(title, note, label, action, titleLines = 2, noteLines = Int.MAX_VALUE)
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

@Composable internal fun SwipeContactsRow(typing: TypingPreferences, revision: Int) {
    val context = LocalContext.current
    var denied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        typing.swipeContacts = granted
        denied = !granted
    }
    val allowed = context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    val enabled = remember(revision) { typing.swipeContacts }
    Toggle("Swipe contact names", if (denied || (enabled && !allowed))
        "Contacts access is off. Allow Contacts in Android app permissions to use names."
        else "Use first and last names after phrases like “call” or “thanks,” in English. Names stay in memory on your phone. Requires autocorrect.",
        enabled && allowed, noteLines = Int.MAX_VALUE) { on ->
        denied = false
        if (!on || allowed) typing.swipeContacts = on
        else permission.launch(Manifest.permission.READ_CONTACTS)
    }
}
