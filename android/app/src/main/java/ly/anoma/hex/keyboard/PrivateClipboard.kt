package ly.anoma.hex.keyboard

import android.content.Context
import android.text.format.DateFormat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.Date
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import ly.anoma.hex.typing.RejectedCorrections

/** The history tile, strip, accessibility and data-class string representation
 * only see the preview. The original is used for paste, deduplication and storage. */
internal class PrivateText(val value: String) {
    override fun toString() = "[masked]"
}

internal fun ClipboardItem.accessibleLabel(context: Context, secure: Boolean = false) =
    if (!sensitive && !secure) text else "Sensitive text copied at " +
        DateFormat.getTimeFormat(context).format(Date(copiedAt))

/** One authenticated envelope for the sensitive rows, including their timestamps
 * and pin state. Keep private text out of the ordinary JSON entries entirely. */
internal object PrivateClipboard {
    private const val DOMAIN = "hex.clipboard.private.v1"

    fun encode(items: List<ClipboardItem>, key: SecretKey = RejectedCorrections.deviceKey()): String {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeInt(items.size)
            for (item in items) {
                out.writeLong(item.copiedAt)
                out.writeBoolean(item.pinned)
                val bytes = checkNotNull(item.privateText).value.encodeToByteArray()
                out.writeInt(bytes.size)
                out.write(bytes)
            }
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(DOMAIN.encodeToByteArray())
        check(cipher.iv.size == 12)
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(buffer.toByteArray()))
    }

    fun decode(encoded: String, key: SecretKey = RejectedCorrections.deviceKey()): List<ClipboardItem> {
        val bytes = Base64.getDecoder().decode(encoded)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(DOMAIN.encodeToByteArray())
        val data = cipher.doFinal(bytes, 12, bytes.size - 12)
        return DataInputStream(ByteArrayInputStream(data)).use { input ->
            val count = input.readInt()
            require(count in 0..(ClipboardRules.PINNED + ClipboardRules.RECENT))
            List(count) {
                val time = input.readLong()
                val pinned = input.readBoolean()
                val size = input.readInt()
                require(size in 1..(4 * ClipboardRules.MAX_LENGTH))
                val text = ByteArray(size).also { input.readFully(it) }.decodeToString()
                ClipboardItem.masked(text, time, pinned)
            }
        }
    }
}
