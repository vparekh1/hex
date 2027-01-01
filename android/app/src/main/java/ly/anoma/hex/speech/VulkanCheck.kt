package ly.anoma.hex.speech

/** Fixed checks never use a recording. A different sentence must not enable the GPU. */
internal object VulkanCheck {
    const val BUDGET_MS = 300_000L
    val cases = listOf(
        "Do not send the report to Anika until 2:30." to false,
        "What is the capital of Canada?" to true
    )
    fun failure(run: (String, Boolean) -> String?): String? {
        for ((input, ramble) in cases) {
            val name = if (ramble) "Rambler" else "Intelligent"
            val output = run(input, ramble)?.trim() ?: return "$name produced no output"
            if (input != output) return "$name changed the fixed test sentence"
            if (!TranscriptGuard.accept(input, output, ramble)) return "$name failed the transcript safety check"
        }
        return null
    }

    fun passes(run: (String, Boolean) -> String?) = failure(run) == null
}
