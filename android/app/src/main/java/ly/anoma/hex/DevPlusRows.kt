package ly.anoma.hex

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
                    if (confirm) "Cancel" else "Remove", { confirm = !confirm }, noteLines = 5)
                val state by QwenWorker.backend.collectAsState()
                val backend = state ?: remember(app) { QwenWorker.current(app) }
                Rule()
                when {
                    backend.testing -> Entry("Testing Vulkan", "Checking two sample transcripts. Allow up to 90 seconds. Dictation uses Smart during the test.",
                        "Cancel", { QwenWorker.useCpu(app) }, noteLines = 5)
                    backend.enabled -> Entry("Qwen on Vulkan", backend.note.ifBlank { "Using the GPU for Intelligent and Rambler." },
                        "Use CPU", { QwenWorker.useCpu(app) }, noteLines = 4)
                    else -> Entry("Qwen on CPU", backend.note.ifBlank { "Test two fixed samples and switch to GPU only if both pass." },
                        "Test Vulkan", { QwenWorker.test(app) }, noteLines = 4)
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
    var note by remember { mutableStateOf("Compare both CPU paths using fixed English samples. No typing history is read.") }
    val test: () -> Unit = {
        busy = true
        scope.launch {
            try {
                note = withContext(Dispatchers.Default) { TypingBenchmark.run(app.assets) }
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
