package ly.anoma.hex

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ly.anoma.hex.typing.RejectedCorrections

@Composable internal fun RejectedCorrectionsPage(store: RejectedCorrections, revision: Int) {
    val enabled = remember(revision) { store.saveWords }
    var confirm by remember { mutableStateOf(false) }
    var limit by remember { mutableIntStateOf(20) }
    val entries by produceState<List<RejectedCorrections.Entry>?>(null, store, revision) {
        value = withContext(Dispatchers.IO) { store.entries() }
    }
    Card {
        Toggle("Save rejected spellings", "Keep the two spellings encrypted on this phone when you undo an autocorrection. Turning this off deletes saved spellings and keeps rejection counts.",
            enabled, noteLines = Int.MAX_VALUE) { store.saveWords = it }
    }
    Label("Undo a correction twice to stop it. Restore clears both rejections for that pair. Your personal dictionary stays unchanged.",
        muted = true, size = 14, lines = Int.MAX_VALUE)
    val rows = entries
    if (rows.isNullOrEmpty()) {
        Label(if (rows == null) "Loading…" else "No rejected corrections.", muted = true)
        return
    }
    val unidentified = rows.filter { !enabled || it.words == null }
    if (unidentified.isNotEmpty()) {
        Card {
            Entry("Find an earlier English correction",
                "Older entries have counts only. Enter both spellings to match a pair on this phone.",
                noteLines = Int.MAX_VALUE, titleLines = 2)
            var original by remember { mutableStateOf("") }
            var replacement by remember { mutableStateOf("") }
            Rule()
            SpellingField("What you typed", original) { original = it }
            Rule()
            SpellingField("What Hex suggested", replacement) { replacement = it }
            if (original.isNotBlank() && replacement.isNotBlank()) {
                val id = RejectedCorrections.id("en", original.trim(), replacement.trim())
                val match = rows.find { it.id == id }
                Rule()
                if (match == null) Entry("No matching rejection", titleLines = 2)
                else Entry("${original.trim()} → ${replacement.trim()}", rejectionStatus(match), "Restore", {
                    store.restore(id)
                    original = ""
                    replacement = ""
                }, titleLines = Int.MAX_VALUE)
            }
        }
    }
    Card {
        rows.take(limit).forEachIndexed { index, entry ->
            key(entry.id) {
                if (index > 0) Rule()
                val words = entry.words?.takeIf { enabled }
                val title = if (words != null) "${words.original} → ${words.replacement}"
                    else "Unlabeled pair · ${entry.id.take(6)}"
                val note = (words?.let { "${it.language.uppercase()} · " } ?: "") + rejectionStatus(entry)
                Entry(title, note, "Restore", { store.restore(entry.id) },
                    titleLines = Int.MAX_VALUE, noteLines = Int.MAX_VALUE)
            }
        }
        if (limit < rows.size) {
            Rule()
            Entry("Show more", "${rows.size - limit} remaining", action = { limit += 20 })
        }
    }
    Card {
        if (confirm) {
            Entry("Restore all corrections?", "Clears all rejection counts and saved spellings.", "Restore all",
                { store.clear(); confirm = false }, titleLines = 2, noteLines = Int.MAX_VALUE)
            Rule()
            Entry("Cancel", value = "", action = { confirm = false })
        } else Entry("Restore all corrections", action = { confirm = true }, titleLines = 2)
    }
}

private fun rejectionStatus(entry: RejectedCorrections.Entry) =
    if (entry.count == 1) "Rejected once · Still active" else "Rejected twice · Blocked"

@Composable internal fun SpellingField(title: String, value: String, change: (String) -> Unit) {
    val ink = colorResource(R.color.ink)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Label(title, muted = true, size = 13)
        BasicTextField(value, { change(it.take(100)) },
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            textStyle = TextStyle(color = ink, fontFamily = inter, fontSize = 16.sp),
            cursorBrush = SolidColor(ink))
    }
}
