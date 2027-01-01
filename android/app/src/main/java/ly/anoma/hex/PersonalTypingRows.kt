package ly.anoma.hex

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ly.anoma.hex.keyboard.GifLibrary
import ly.anoma.hex.keyboard.Reaction
import ly.anoma.hex.typing.TypingJournal
import ly.anoma.hex.typing.TypingPreferences

@Composable internal fun TypingInsightsPage(journal: TypingJournal, revision: Int) {
    val enabled = remember(revision) { journal.enabled }
    var rows by remember(enabled) { mutableStateOf<List<TypingJournal.PairCount>>(emptyList()) }
    var confirm by remember { mutableStateOf(false) }
    var limit by remember { mutableIntStateOf(20) }
    LaunchedEffect(revision, enabled) {
        if (enabled) journal.load { rows = it }
    }
    if (!enabled) {
        Label("Turn on Personalized typing journal in Labs › Keyboard to see the English fixes you make most often.",
            muted = true, lines = Int.MAX_VALUE)
        return
    }
    val fixes = rows.filterNot { it.rejected }
    val rejected = rows.filter { it.rejected }
    Card {
        Entry("Your English typing", "${fixes.sumOf { it.count }} fixes · ${rejected.sumOf { it.count }} rejections · ${fixes.count { journal.suggestion(it.from) != null }} repeated choices",
            value = "", noteLines = Int.MAX_VALUE)
    }
    Label("Hex remembers up to 200 spelling pairs encrypted on this phone. After two consistent fixes, Space can correct an unknown spelling. Known words get suggestions. To unblock a correction, open Rejected corrections.",
        muted = true, size = 14, lines = Int.MAX_VALUE)
    if (rows.isEmpty()) {
        Label("No fixes yet. Pick a suggestion or erase and retype a misspelling.", muted = true, lines = 3)
        return
    }
    Card {
        rows.take(limit).forEachIndexed { i, row ->
            key(row) {
                if (i > 0) Rule()
                var editing by remember { mutableStateOf(false) }
                var target by remember { mutableStateOf(row.to) }
                val state = when {
                    row.rejected -> "Declined"
                    journal.suggestion(row.from) == row.to -> "Learned"
                    else -> "Observed"
                }
                Entry("${row.from} → ${row.to}", "$state · ${row.count}×", if (editing) "Cancel" else "Review", {
                    editing = !editing
                    target = row.to
                }, titleLines = Int.MAX_VALUE)
                if (editing) {
                    if (!row.rejected) {
                        SpellingField("Preferred spelling", target) { target = it }
                        val normalized = TypingJournal.normalize(target)
                        if (TypingJournal.valid(normalized) && normalized != row.from && normalized != row.to)
                            Entry("Save spelling", value = "", action = { journal.edit(row, normalized) })
                    }
                    Entry("Forget this pair", value = "", action = { journal.remove(row) })
                }
            }
        }
        if (limit < rows.size) {
            Rule()
            Entry("Show more", value = "${rows.size - limit} left", action = { limit += 20 })
        }
    }
    Card {
        if (confirm) {
            Entry("Erase all journal pairs?", "Your dictionary and blocked corrections stay intact.", "Erase",
                { journal.clear(); rows = emptyList(); confirm = false }, noteLines = 3, titleLines = 2)
            Rule()
            Entry("Cancel", value = "", action = { confirm = false })
        } else Entry("Clear typing journal", action = { confirm = true })
    }
}

@Composable internal fun GifSettings(typing: TypingPreferences, revision: Int) {
    val app = LocalContext.current.applicationContext
    val enabled = remember(revision) { typing.gifKeyboard }
    Toggle("GIF keyboard", "Open GIFs from emoji or the Hex menu. Search offline, tap to insert or hold to save. Compatible apps only.",
        enabled, noteLines = Int.MAX_VALUE) { typing.gifKeyboard = it }
    if (!enabled) return
    var mine by remember { mutableStateOf<List<Reaction>>(emptyList()) }
    var message by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { mine = withContext(Dispatchers.IO) { GifLibrary.mine(app) } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) scope.launch {
            message = "Importing…"
            val count = withContext(Dispatchers.IO) { files.take(32).count { GifLibrary.add(app, it) } }
            mine = GifLibrary.mine(app)
            message = "Added $count of ${files.size}."
        }
    }
    Rule()
    Entry("My GIFs", "$message Copy up to 32 animated GIFs and their filenames to this phone. Each must be under 6 MB and at most 2048 pixels per side.".trim(),
        "Import", { picker.launch(arrayOf("image/gif")) }, noteLines = Int.MAX_VALUE)
    if (mine.isNotEmpty()) {
        Rule()
        Entry("Manage imported GIFs", value = if (expanded) "Done" else "${mine.size} ›", action = { expanded = !expanded }, titleLines = 2)
        if (expanded) for (item in mine) {
            Rule()
            Entry(item.title, value = "Remove", action = {
                scope.launch {
                    mine = withContext(Dispatchers.IO) {
                        GifLibrary.remove(app, item.id)
                        GifLibrary.mine(app)
                    }
                }
            })
        }
    }
}
