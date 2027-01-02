package ly.anoma.hex.keyboard

/** Opening DocumentsUI can restart the editor. Only rebind once, on its
 * immediate return, with a stable field ID and an unchanged selection.
 * For ambiguous editors use the existing same-app tap-to-insert offer. */
internal data class RecordingEditor(val app: String, val uid: Int, val id: Int, val type: Int,
                                    val start: Int, val end: Int)

internal class RecordingTarget(val origin: RecordingEditor, session: Int) {
    private var destination: Int? = session
    private var returned = false

    fun returnedTo(editor: RecordingEditor?, session: Int) {
        if (returned) return
        returned = true
        if (destination != session) {
            destination = session.takeIf { origin.id > 0 && origin.start >= 0 && origin.end >= 0 && editor == origin }
        }
    }

    fun accepts(editor: RecordingEditor?, session: Int) = destination == session && editor == origin
}
