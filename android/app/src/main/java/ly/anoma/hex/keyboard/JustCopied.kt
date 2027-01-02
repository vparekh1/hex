package ly.anoma.hex.keyboard

/** Labs › Keyboard › Offer what I just copied (#3188): the text copied in the last 2 minutes, as a chip in the strip's
 * empty line where Keyboard tools would show. It reads only what Clipboard history already kept, never the clipboard, so
 * sensitive copies show only dots and never offer extracted links or codes. */
internal object JustCopied {
    /** How long after its copy a text is offered, as Gboard's suggestion row does. */
    const val FRESH_MS = 2 * 60 * 1000L

    /** The newest kept text when it was copied in the last [FRESH_MS] before [now], and after [offered], the newest copy
     * already tapped, dismissed or typed past: each copy is offered once. A clock set back offers nothing. */
    fun fresh(items: List<ClipboardItem>, now: Long, offered: Long): ClipboardItem? =
        items.maxByOrNull { it.copiedAt }?.takeIf { it.copiedAt > offered && now - it.copiedAt in 0 until FRESH_MS }

    /** Image and screenshot suggestions have separate opt-ins. Keep the original text-chip requirements. */
    fun offer(enabled: Boolean, history: Boolean, tools: Boolean, busy: Boolean, secure: () -> Boolean,
              images: Boolean = false, screenshots: Boolean = false,
              accepts: (ClipImage) -> Boolean = { false }, privateCopies: Boolean = false,
              fresh: () -> ClipboardItem?): ClipboardItem? {
        val text = enabled && history && tools
        if (busy || (!text && !(history && images) && !screenshots)) return null
        val password = secure()
        if (password && !(privateCopies && text)) return null
        val item = fresh() ?: return null
        if (item.sensitive && !privateCopies) return null
        val image = item.image ?: return item.takeIf { text }
        if (password) return null
        val allowed = if (image.screenshot) screenshots else images && history
        return item.takeIf { allowed && accepts(image) }
    }

    fun part(item: ClipboardItem, secure: Boolean = false) =
        if (item.image == null && !item.sensitive && !secure) CopiedParts.find(item.text) else null

    // Gboard also masks the newest text chip in password fields when the
    // source app did not mark that copy as sensitive.
    fun label(item: ClipboardItem, secure: Boolean) =
        if (secure || item.sensitive) "•".repeat(item.pasteText.length) else label(item.text)

    /** The chip's words: the text's first line that isn't blank, trimmed. */
    fun label(text: String) = text.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty()
}
