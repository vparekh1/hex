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
    val download by QwenModel.state.collectAsState()
    val status by QwenWorker.status.collectAsState()
    val installed = remember(download) { QwenModel.installed(app) }
    val partial = remember(download) { QwenModel.partialSize(app) > 0 }
    val detail = when {
        !clean -> "Enable cleanup for English dictation to use this mode."
        style == Style.Verbatim -> "Verbatim skips cleanup. Choose another style to use this mode."
        selected.usesQwen && !installed -> "Using Smart until you download Qwen below."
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
    if (selected.usesQwen || installed || partial || download.busy || expanded) {
        Rule()
        when {
            download.busy -> Entry("Qwen3-1.7B", download.note, "Pause", QwenModel::pause)
            installed -> {
                Entry("Qwen3-1.7B", "Verified 4-bit model. Runs on this device. " + status,
                    if (confirm) "Cancel" else "Remove", { confirm = !confirm }, noteLines = Int.MAX_VALUE)
                val running by QwenWorker.benchmark.collectAsState()
                val state by QwenWorker.backend.collectAsState()
                val backend = state ?: remember(app) { QwenWorker.current(app) }
                Rule()
                when {
                    running != null -> Entry(if (backend.enabled) "Qwen on Vulkan" else "Qwen on CPU",
                        "Dictation uses Smart during the test. Your selection stays the same.", noteLines = 4)
                    backend.testing -> {
                        val progress by QwenWorker.testStatus.collectAsState()
                        Entry("Testing Vulkan", "$progress\nAllow up to 5 minutes. Dictation uses Smart during the test.",
                            "Cancel", { QwenWorker.useCpu(app) }, noteLines = Int.MAX_VALUE)
                    }
                    backend.enabled -> Entry("Qwen on Vulkan", backend.note.ifBlank { "Using the GPU for Intelligent and Rambler." },
                        "Use CPU", { QwenWorker.useCpu(app) }, noteLines = Int.MAX_VALUE)
                    else -> Entry("Qwen on CPU", backend.note.ifBlank { "Allow up to 5 minutes. Two short checks and a full 70-word section must pass." },
                        "Test Vulkan", { QwenWorker.test(app) }, noteLines = Int.MAX_VALUE)
                }
                if (!backend.testing) {
                    for (kind in QwenWorker.Benchmark.entries) {
                        val result by kind.result.collectAsState()
                        val compare = kind == QwenWorker.Benchmark.Compare
                        val title = if (compare) "Qwen CPU vs Vulkan" else "Qwen CPU benchmark"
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
                            running == kind -> QwenWorker::cancelBenchmark
                            running != null || needsVulkan -> null
                            else -> { { QwenWorker.startBenchmark(app, kind) } }
                        }
                        Entry(title, note, label, action, titleLines = 2, noteLines = Int.MAX_VALUE)
                    }
                }
                if (confirm) {
                    Rule()
                    Entry("Remove model?", "Intelligent and Rambler will fall back to Smart.",
                        "Remove", { confirm = false; QwenModel.remove(app) }, noteLines = 3)
                }
            }
            else -> {
                Entry("Qwen3-1.7B", "1.11 GB from Unsloth on Hugging Face. Apache 2.0. Use Wi-Fi. " +
                    "Dictation stays on device. " + download.note,
                    if (partial) "Resume" else "Download", { QwenModel.download(app) }, noteLines = 7)
                if (partial) {
                    Rule()
                    Entry("Partial download", value = "Delete", action = { QwenModel.remove(app) })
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
