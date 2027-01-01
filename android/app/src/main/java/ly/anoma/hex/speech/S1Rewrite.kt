package ly.anoma.hex.speech

/** One bounded attempt per backend. No partial output is ever committed. */
internal object S1Rewrite {
    data class Attempt(val text: String? = null, val issue: String? = null)

    fun run(original: String, mode: CleanupMode, vulkan: Boolean, cancelled: () -> Boolean,
            attempt: (Boolean) -> Attempt, disableGpu: (String) -> Unit, report: (String) -> Unit,
            accelerator: String = "Vulkan"): String? {
        var gpu = vulkan
        while (!cancelled()) {
            val engine = if (gpu) accelerator else "CPU"
            report("Running ${mode.name} on $engine…")
            val response = attempt(gpu)
            if (cancelled()) return null
            val output = response.text
            if (!output.isNullOrBlank()) {
                val text = TranscriptGuard.checked(original, output, mode == CleanupMode.Rambler)
                if (text == null) {
                    report("${mode.name} on $engine failed validation. Kept Smart output.")
                    return null
                }
                val change = if (original.trim() == text) "left the text unchanged" else "rewrote the text"
                report("${mode.name} on $engine $change.")
                return text
            }
            val cause = response.issue ?: "$engine returned no result."
            if (!gpu) {
                report("$cause Kept Smart output.")
                return null
            }
            disableGpu(cause)
            gpu = false
        }
        return null
    }
}
