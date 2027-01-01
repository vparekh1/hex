package ly.anoma.hex.keyboard

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class DevPlusClipboardImageTest {
    private val now = 1_800_000_000_000L
    private fun image(at: Long) = ClipboardItem("", at, image = checkNotNull(ClipImage.create("image/png")))

    @Test fun imageFilesHaveOpaqueNamesAndKnownTypesOnly() {
        for (type in listOf("image/png", "image/jpeg", "image/webp", "image/gif", "image/heic", "image/heif", "image/avif")) {
            val image = checkNotNull(ClipImage.create(type))
            assertEquals(image, ClipImage.stored(checkNotNull(image.file)))
            assertFalse(image.screenshot)
        }
        assertNull(ClipImage.create("text/html"))
        assertNull(ClipImage.stored("../" + "a".repeat(32) + ".png"))
        assertNull(ClipImage.stored("a".repeat(32) + ".apk"))
        assertNull(ClipImage.screenshot(45L, "text/plain"))
        assertNull(ClipImage.screenshot(0L, "image/jpeg"))
        assertNull(ClipImage.screenshot(45L, "image/jpeg")?.file)
    }

    @Test fun imageCopyIsBoundedEvenWhenSizeIsUnknown() {
        val output = ByteArrayOutputStream()
        assertTrue(ClipboardImages.copyLimited(ByteArray(40000).inputStream(), output, 40000))
        assertEquals(40000, output.size())
        output.reset()
        assertFalse(ClipboardImages.copyLimited(ByteArray(40001).inputStream(), output, 40000))
        assertTrue(output.size() <= 40000)
        assertFalse(ClipboardImages.copyLimited(byteArrayOf().inputStream(), output))
    }

    @Test fun pinsDeletesAndExpiryAffectOnlyTheirOwnImages() {
        val a = image(now - 2)
        val b = image(now)
        val text = ClipboardItem("hello", now - 1)
        val items = ClipboardRules.pin(listOf(a, text, b), a, true)
        assertEquals(listOf(a.copy(pinned = true), b, text), items)
        assertEquals(listOf(b, text), ClipboardRules.delete(items, a))
        assertEquals(listOf(a.copy(pinned = true)), ClipboardRules.clear(items))
        assertEquals(ClipboardRules.clear(items), ClipboardRules.current(items, now + ClipboardRules.LIFETIME_MS))
        assertEquals(b, JustCopied.fresh(items, now, 0))
        assertNull(JustCopied.fresh(items, now, now))
    }

    @Test fun picturesShareTheHistoryLimitAndNeverBecomeText() {
        val images = (1..25).map { image(now - it) }
        val list = ClipboardRules.add(images, "text", now)
        assertEquals(20, list.size)
        assertEquals(19, list.count { it.image != null })
        assertTrue(list.drop(1).all { it.text.isEmpty() })
        assertEquals("text", JustCopied.fresh(list, now, 0)?.text)
    }

    @Test fun onlyFreshScreenshotsTakenAfterOptInQualify() {
        fun capture(folder: String, name: String = "Screenshot_2026.png", taken: Long = now - 1200,
                    since: Long = now - 1000000) =
            ScreenshotRules.captureTime(folder, name, now - 500, taken, since, now)
        assertEquals(now - 1200, capture("Pictures/Screenshots/"))
        assertEquals(now - 1200, capture("DCIM/ScreenShots", "screen.jpg"))
        assertEquals(now - 500, capture("Pictures", taken = 0))
        assertNull(capture("Pictures", "photo.jpg"))
        assertNull(capture("Download/"))
        assertNull(capture("DCIM/Camera/"))
        assertNull(capture("Pictures/Screenshots/", since = 0))
        assertNull(capture("Pictures/Screenshots/", since = now - 100))
        assertNull(capture("Pictures/Screenshots/", taken = now + 1))
        assertNull(capture("Pictures/Screenshots/", taken = now - JustCopied.FRESH_MS))
    }

    @Test fun privacyFlagsAreAppliedBeforeReadingAnyImage() {
        assertTrue(ClipboardRules.allowed(false, false, false, false))
        assertFalse(ClipboardRules.allowed(true, false, false, false))
        assertFalse(ClipboardRules.allowed(false, true, false, false))
        assertFalse(ClipboardRules.allowed(false, false, true, false))
        assertFalse(ClipboardRules.allowed(false, false, false, true))
    }

    @Test fun separateOptInsAndEditorSupportControlTheChip() {
        val photo = image(now)
        val screenshot = ClipboardItem("", now, image = checkNotNull(ClipImage.screenshot(9, "image/png")))
        fun offer(item: ClipboardItem, history: Boolean = true, images: Boolean = true,
                  screenshots: Boolean = false, secure: Boolean = false, accepts: Boolean = true) =
            JustCopied.offer(false, history, false, false, { secure }, images, screenshots, { accepts }) { item }
        assertEquals(photo, offer(photo))
        assertNull(offer(photo, history = false))
        assertNull(offer(photo, images = false, screenshots = true))
        assertNull(offer(photo, secure = true))
        assertNull(offer(photo, accepts = false))
        assertNull(offer(screenshot))
        assertEquals(screenshot, offer(screenshot, history = false, images = false, screenshots = true))
        assertNull(offer(screenshot, screenshots = true, secure = true))
        assertNull(offer(screenshot, screenshots = true, accepts = false))
        assertNull(offer(ClipboardItem("text", now)))
    }
}
