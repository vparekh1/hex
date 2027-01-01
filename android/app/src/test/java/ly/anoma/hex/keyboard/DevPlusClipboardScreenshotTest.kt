package ly.anoma.hex.keyboard

import org.junit.Assert.*
import org.junit.Test

class DevPlusClipboardScreenshotTest {
    private val now = 1_800_000_000_000L
    private fun row(id: Long, time: Long) = ClipboardItem("", time, image = ClipImage.screenshot(id, "image/png"))
    private fun saved(time: Long, captured: Boolean = true, digest: String = "same") =
        ClipboardItem("", time, image = ClipImage.create("image/png", digest), captured = captured)

    @Test fun missingTextNotificationIsRecoveredOnceAlongsideScreenshots() {
        val saved = saved(now - 100)
        val copied = now - 10
        val at = checkNotNull(ClipboardRules.copyTime(copied, now, now - 500, 0, true))
        val both = ClipboardRules.add(listOf(saved), "new text", at)
        assertEquals(listOf(ClipboardItem("new text", copied), saved), both)
        assertEquals("new text", JustCopied.fresh(both, now, 0)?.text)
        assertNull(ClipboardRules.copyTime(copied, now + 1, at, 0, true))
        assertNull(ClipboardRules.copyTime(copied, now + 1, 0, copied, true))
        assertNull(ClipboardRules.copyTime(copied, now + 1, 0, Long.MAX_VALUE, false))
    }

    @Test fun recoverySkipsUndatedStaleAndFutureClips() {
        fun recover(at: Long) = ClipboardRules.copyTime(at, now, 0, 0, true)
        assertNull(recover(0))
        assertNull(recover(now + 1))
        assertNull(recover(now - ClipboardRules.LIFETIME_MS))
        assertEquals(now, ClipboardRules.copyTime(0, now, 0, 0, false))
    }

    @Test fun payloadWithoutTimestampRequiresStablePlainText() {
        assertTrue(ClipboardRules.matches(now, now, false) { error("unneeded") })
        assertTrue(ClipboardRules.matches(now, 0, true) { true })
        assertFalse(ClipboardRules.matches(now, 0, true) { false })
        assertFalse(ClipboardRules.matches(now, 0, false) { true })
        assertFalse(ClipboardRules.matches(now, now + 1, true) { true })
    }

    @Test fun recoveryUsesTheSameHistoryOptInAsCopyNotifications() {
        val reads = mutableListOf<Boolean>()
        var enabled = true
        val keeper = ClipboardKeeper({ enabled }, {}, { reads.add(it) }, {})
        keeper.sync()
        keeper.copied()
        keeper.copied(recovering = true)
        enabled = false
        keeper.copied(recovering = true)
        keeper.stop()
        assertEquals(listOf(false, true), reads)
    }

    @Test fun catchingUpUsesCaptureTimeAndStartsOnlyAfterOptIn() {
        val optIn = now - 2 * ClipboardRules.LIFETIME_MS
        fun capture(at: Long, since: Long = optIn) = ScreenshotRules.captureTime("Pictures/Screenshots/",
            "Screenshot.png", now, at, since, now, ClipboardRules.LIFETIME_MS)
        assertEquals(now - 300000, capture(now - 300000))
        assertNull(capture(now - ClipboardRules.LIFETIME_MS))
        assertNull(capture(now - 300000, now - 10000))
        assertNull(capture(now - 300000, 0))
        assertNull(capture(now + 1))
    }

    @Test fun scansIncludeEveryNewCaptureOnceAndResolveSameSecondTies() {
        val rows = listOf(row(2, now), row(1, now - 1), row(2, now), row(3, now))
        val first = ScreenshotCursor().select(rows)
        assertEquals(listOf(3L, 2L, 1L), first.map { it.image?.screenshotId })
        val cursor = ScreenshotCursor.after(first.first())
        assertTrue(cursor.select(rows).isEmpty())
        assertEquals(listOf(row(4, now)), cursor.select(rows + row(4, now)))
        assertTrue(ScreenshotCursor(now, Long.MAX_VALUE).select(rows + row(4, now)).isEmpty())
    }

    @Test fun onlyTheMostRecentTwentyAreImportedOnRestart() {
        val all = (1L..40L).map { row(it, now - it) }
        assertEquals(all.take(20), ScreenshotCursor().select(all.reversed()))
    }

    @Test fun copyAndAutoCaptureOfSameImageShareAFileAndKeepItsPinInEitherOrder() {
        val original = saved(now - 500).copy(pinned = true)
        val copied = saved(now, captured = false)
        val kept = ClipboardRules.addImage(listOf(original), copied).single()
        assertTrue(kept.pinned)
        assertEquals(original.image, kept.image)
        assertFalse(kept.captured)
        assertEquals(now, kept.copiedAt)
        assertEquals(listOf(copied), ClipboardRules.addImage(listOf(copied), original))
    }

    @Test fun savedCopiesUseNormalHistoryExpiryAndPins() {
        val a = saved(now)
        val b = saved(now - 1, digest = "different")
        val both = ClipboardRules.addImage(listOf(a), b)
        assertEquals(2, both.size)
        val pinned = ClipboardRules.pin(both, b, true)
        assertEquals(listOf(b.copy(pinned = true)), ClipboardRules.current(pinned, now + ClipboardRules.LIFETIME_MS))
        assertEquals(listOf(a), ClipboardRules.delete(pinned, b))
    }
}
