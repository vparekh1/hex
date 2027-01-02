package ly.anoma.hex.speech

internal enum class CleanupMode(val description: String, val usesS1: Boolean = false) {
    Standard("Use the built-in Android rules."),
    Smart("Remove fillers and false starts as you speak. Uses only CleanupTagger v3.1."),
    Intelligent("Use S1-mini as you speak with recent context for quick cleanup.", true),
    Rambler("Run Smart and give S1-mini the full draft after Stop. Longer notes use large sections. Takes a few extra seconds.", true);

    companion object {
        fun saved(name: String?) = entries.find { it.name == name } ?: Smart
    }

    /** Null requests the formatter's usual Android rules. */
    fun applyTo(tag: () -> String?, rewrite: (String) -> String?): String? {
        if (this == Standard) return null
        val tagged = tag()?.takeIf { it.isNotBlank() } ?: return null
        return if (usesS1) rewrite(tagged)?.takeIf { it.isNotBlank() } ?: tagged else tagged
    }
}
