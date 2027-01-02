package ly.anoma.hex.keyboard

import org.junit.Assert.*
import org.junit.Test

class DevPlusClipboardScreenshotTest {
    private val now = 1_800_000_000_000L
    private fun row(id: Long, time: Long) = ClipboardItem("", time, image = ClipImage.screenshot(id, "image/png"))
    private fun saved(time: Long, captured: Boolean = true, digest: String = "same") =
        ClipboardItem("", time, image = ClipImage.create("image/png", digest), captured = captured)

    @Test fun recoveryRespectsConsentAndAddsOnlyNewDatedTextAlongsideScreenshots() {
        val saved = saved(now - 100)
        val copied = now - 10
        val reads = mutableListOf<Boolean>()
        var enabled = true
        var history = listOf(saved)
        val keeper = ClipboardKeeper({ enabled }, {}, { recovering ->
            reads.add(recovering)
            val at = checkNotNull(ClipboardRules.copyTime(if (recovering) copied else 0, now, now - 500, 0, recovering))
            if (recovering) history = ClipboardRules.add(history, "new text", at)
            else assertEquals("undated live copy", now, at)
        }, {})
        keeper.sync()
        keeper.copied()
        keeper.copied(recovering = true)
        enabled = false
        keeper.copied(recovering = true)
        keeper.stop()
        assertEquals(listOf(false, true), reads)
        assertEquals(listOf(ClipboardItem("new text", copied), saved), history)
        assertEquals("new text", JustCopied.fresh(history, now, 0)?.text)
        assertNull("already seen", ClipboardRules.copyTime(copied, now + 1, copied, 0, true))
        assertNull("before resume", ClipboardRules.copyTime(copied, now + 1, 0, copied, true))
        assertNull("suspended", ClipboardRules.copyTime(copied, now + 1, 0, Long.MAX_VALUE, false))
        for (at in listOf(0L, now + 1, now - ClipboardRules.LIFETIME_MS))
            assertNull("invalid recovery timestamp $at", ClipboardRules.copyTime(at, now, 0, 0, true))

        // Verify the recovered clip is still the one the listener observed.
        assertTrue(ClipboardRules.matches(copied, copied, false) { error("unneeded") })
        assertTrue(ClipboardRules.matches(copied, 0, true) { true })
        assertFalse(ClipboardRules.matches(copied, 0, true) { false })
        assertFalse(ClipboardRules.matches(copied, 0, false) { true })
        assertFalse(ClipboardRules.matches(copied, now, true) { true })
    }

    @Test fun screenshotLocationsAndCaptureTimeRespectBothConsentWindows() {
        fun capture(folder: String = "Pictures/Screenshots/", name: String = "Screenshot_2026.png",
                    taken: Long = now - 1200, since: Long = now - 1000000, lifetime: Long = JustCopied.FRESH_MS) =
            ScreenshotRules.captureTime(folder, name, now - 500, taken, since, now, lifetime)
        assertEquals(now - 1200, capture())
        assertEquals(now - 1200, capture("DCIM/ScreenShots", "screen.jpg"))
        assertEquals(now - 500, capture("Pictures", taken = 0))
        assertNull(capture("Pictures", "photo.jpg"))
        assertNull(capture("Download/"))
        assertNull(capture("DCIM/Camera/"))
        for (window in listOf(JustCopied.FRESH_MS, ClipboardRules.LIFETIME_MS)) {
            val time = if (window == JustCopied.FRESH_MS) now - 1200 else now - 300000
            fun eligible(at: Long, since: Long = now - 2 * ClipboardRules.LIFETIME_MS) =
                capture(taken = at, since = since, lifetime = window)
            assertEquals("fresh in $window", time, eligible(time))
            assertNull("opted out, $window", eligible(time, 0))
            assertNull("pre-consent, $window", eligible(time, now - 100))
            assertNull("future, $window", eligible(now + 1))
            assertNull("expired, $window", eligible(now - window))
        }
    }

    @Test fun scansIncludeEveryNewCaptureOnceAndResolveSameSecondTies() {
        val rows = listOf(row(2, now), row(1, now - 1), row(2, now), row(3, now))
        val initial = ScreenshotCursor()
        val all = (1L..40L).map { row(it, now - it) }
        assertEquals("restart limit", all.take(20), initial.select(all.reversed()))
        val first = initial.select(rows)
        assertEquals(listOf(3L, 2L, 1L), first.map { it.image?.screenshotId })
        val cursor = ScreenshotCursor.after(first.first())
        assertTrue(cursor.select(rows).isEmpty())
        assertEquals(listOf(row(4, now)), cursor.select(rows + row(4, now)))
        assertTrue(ScreenshotCursor(now, Long.MAX_VALUE).select(rows + row(4, now)).isEmpty())
    }

    @Test fun savedImagesDeduplicateByDigestAndKeepIndependentPinsAndExpiry() {
        val original = saved(now - 500).copy(pinned = true)
        val copied = saved(now, captured = false)
        val kept = ClipboardRules.addImage(listOf(original), copied).single()
        assertTrue(kept.pinned)
        assertEquals(original.image, kept.image)
        assertFalse(kept.captured)
        assertEquals(now, kept.copiedAt)
        assertEquals(listOf(copied), ClipboardRules.addImage(listOf(copied), original))

        val a = saved(now)
        val b = saved(now - 1, digest = "different")
        val both = ClipboardRules.addImage(listOf(a), b)
        assertEquals(2, both.size)
        val pinned = ClipboardRules.pin(both, b, true)
        assertEquals(listOf(b.copy(pinned = true)), ClipboardRules.current(pinned, now + ClipboardRules.LIFETIME_MS))
        assertEquals(listOf(a), ClipboardRules.delete(pinned, b))
    }
}
