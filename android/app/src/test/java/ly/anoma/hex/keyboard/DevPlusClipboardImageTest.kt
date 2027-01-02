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

    @Test fun mixedHistorySharesOneLimitAndPinsOnlyTheSelectedImage() {
        val images = (1..25).map { image(now - it) }
        val history = ClipboardRules.add(images, "text", now)
        assertEquals(20, history.size)
        assertEquals(images.take(19), history.filter { it.image != null })
        assertTrue(history.drop(1).all { it.text.isEmpty() })
        assertEquals("text", JustCopied.fresh(history, now, 0)?.text)

        val a = images[1]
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

    @Test fun separateOptInsAndEditorSupportControlTheChip() {
        val photo = image(now)
        val screenshot = ClipboardItem("", now, image = checkNotNull(ClipImage.screenshot(9, "image/png")))
        fun offer(item: ClipboardItem, history: Boolean = true, images: Boolean = true,
                  screenshots: Boolean = false, secure: Boolean = false, accepts: Boolean = true) =
            JustCopied.offer(false, history, false, false, { secure }, images, screenshots, { accepts }) { item }
        assertEquals(photo, offer(photo))
        assertNull(offer(photo, history = false))
        assertNull(offer(photo, images = false, screenshots = true))
        assertNull(offer(screenshot))
        assertEquals(screenshot, offer(screenshot, history = false, images = false, screenshots = true))
        for (item in listOf(photo, screenshot)) {
            val capture = item == screenshot
            assertNull("secure, screenshot=$capture", offer(item, screenshots = capture, secure = true))
            assertNull("unsupported, screenshot=$capture", offer(item, screenshots = capture, accepts = false))
        }
        assertNull(offer(ClipboardItem("text", now)))
    }
}
