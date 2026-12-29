package dev.floatdesk.client.net

/**
 * Joins the pixels of the host's cursor, which may take several datagrams. A cursor that only moves
 * comes without pixels, as `fragCount` 0.
 */
internal class CursorAssembler {
    private var shapeId = 0L
    private var parts = arrayOfNulls<ByteArray>(0)

    fun push(fragment: CursorFragment): CursorView {
        if (fragment.fragCount == 0) {
            return CursorView(fragment, pixels = null)
        }
        if (shapeId != fragment.shapeId || parts.size != fragment.fragCount) {
            shapeId = fragment.shapeId
            parts = arrayOfNulls(fragment.fragCount)
        }
        if (fragment.fragIndex in parts.indices) {
            parts[fragment.fragIndex] = fragment.pixels
        }
        val complete = parts.all { it != null }
        val pixels =
            if (complete) {
                val out = ByteArray(parts.sumOf { it?.size ?: 0 })
                var offset = 0
                for (part in parts) {
                    val bytes = part ?: continue
                    bytes.copyInto(out, offset)
                    offset += bytes.size
                }
                out
            } else {
                null
            }
        return CursorView(fragment, pixels)
    }
}

/** The latest cursor position with its picture. */
internal data class CursorView(
    val fragment: CursorFragment,
    /** Full BGRA bitmap once every fragment has arrived. Null while incomplete or position-only. */
    val pixels: ByteArray?,
)
