package ly.anoma.hex.speech

/** Exact, fixed transcripts exercise both prompts without reading anything from the keyboard. */
internal object VulkanCheck {
    val cases = listOf(
        "Do not send the report to Anika until 2:30." to false,
        "What is the capital of Canada?" to true
    )
    fun passes(run: (String, Boolean) -> String?): Boolean = cases.all { (input, ramble) ->
        val output = run(input, ramble)?.trim()
        output == input && TranscriptGuard.accept(input, output, ramble)
    }
}
