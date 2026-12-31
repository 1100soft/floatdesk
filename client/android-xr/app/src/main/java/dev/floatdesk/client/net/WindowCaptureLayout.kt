package dev.floatdesk.client.net

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.media.VideoCrop
import org.json.JSONArray
import org.json.JSONObject

/** A crop without an area: there is nothing to show yet. */
internal val EmptyWindowCrop = VideoCrop(0f, 0f, 0f, 0f, 1f)

/**
 * Where a captured picture lies on the desktop. [rect] is in normalized desktop coordinates. Only
 * the share [contentWidth] by [contentHeight] of the picture, from its top left corner, belongs
 * there. The rest is padding.
 */
internal data class WindowPatch(
    val rect: FocusRect,
    val contentWidth: Float,
    val contentHeight: Float,
)

/**
 * What one captured frame shows, from the header that the host sends with it. All positions are
 * host pixels, but the frame itself may have been scaled down.
 */
internal class WindowCaptureLayout(
    /** Left edge of the captured area, which covers the window and its popups. */
    private val x: Int,
    private val y: Int,
    private val width: Int,
    private val height: Int,
    /** The captured window. */
    val owner: DesktopWindow,
    /** Its popups and child windows within the area. */
    val regions: List<DesktopWindow>,
    /** Areas where other windows cover the captured one, as arrays of x, y, width and height. */
    private val occluders: JSONArray?,
    /** Share of the frame's width and height that shows the area. The rest is padding. */
    val contentWidth: Float = 1f,
    val contentHeight: Float = 1f,
) {
    /** Width of the area divided by its height. */
    val aspect
        get() = width.toFloat() / height.coerceAtLeast(1)

    /** The part of the frame that shows [region]. */
    fun crop(region: DesktopWindow) =
        VideoCrop(
            (region.x - x).toFloat() / width * contentWidth,
            (region.y - y).toFloat() / height * contentHeight,
            (region.x + region.width - x).toFloat() / width * contentWidth,
            (region.y + region.height - y).toFloat() / height * contentHeight,
            region.width.toFloat() / region.height,
        )

    /**
     * The captured area on the [desktop], which is given as left, top, width and height in host
     * pixels.
     */
    fun onDesktop(desktop: IntArray) =
        WindowPatch(
            FocusRect(
                (x - desktop[0]).toFloat() / desktop[2],
                (y - desktop[1]).toFloat() / desktop[3],
                (x + width - desktop[0]).toFloat() / desktop[2],
                (y + height - desktop[1]).toFloat() / desktop[3],
            ),
            contentWidth,
            contentHeight,
        )

    /** The covered areas like [onDesktop], as left, top, right and bottom of up to 16. */
    fun masks(desktop: IntArray): FloatArray {
        val rows = occluders ?: return floatArrayOf()
        return FloatArray(minOf(MaxMasks, rows.length()) * 4) { i ->
            val r = rows.getJSONArray(i / 4)
            when (i % 4) {
                0 -> (r.getInt(0) - desktop[0]).toFloat() / desktop[2]
                1 -> (r.getInt(1) - desktop[1]).toFloat() / desktop[3]
                2 -> (r.getInt(0) + r.getInt(2) - desktop[0]).toFloat() / desktop[2]
                else -> (r.getInt(1) + r.getInt(3) - desktop[1]).toFloat() / desktop[3]
            }
        }
    }

    companion object {
        /** Length of `windowMasks` in the video shader. */
        private const val MaxMasks = 16

        /**
         * Read the header of a frame of window [id]. An older host does not send every field.
         * Without a captured area it is the whole window as last reported in [window], and without
         * an owner the owner fills the area.
         */
        fun parse(id: Long, window: DesktopWindow, meta: JSONObject): WindowCaptureLayout {
            val x = meta.optInt("sourceX", window.x)
            val y = meta.optInt("sourceY", window.y)
            val width = meta.optInt("sourceWidth", window.width)
            val height = meta.optInt("sourceHeight", window.height)
            val owner =
                DesktopWindow(
                    id,
                    meta.optInt("ownerX", x),
                    meta.optInt("ownerY", y),
                    meta.optInt("ownerWidth", width),
                    meta.optInt("ownerHeight", height),
                )
            val popups = meta.optJSONArray("popups")
            val regions =
                (0 until (popups?.length() ?: 0)).map { i ->
                    val p = popups!!.getJSONObject(i)
                    DesktopWindow(
                        p.getLong("id"),
                        p.getInt("x"),
                        p.getInt("y"),
                        p.getInt("width"),
                        p.getInt("height"),
                        transientFor = p.optLong("transient_for").takeIf { it > 0 },
                        detached = p.optBoolean("detached"),
                    )
                }
            return WindowCaptureLayout(
                x,
                y,
                width,
                height,
                owner,
                regions,
                meta.optJSONArray("occluders"),
                share(meta, "contentWidth", "width"),
                share(meta, "contentHeight", "height"),
            )
        }

        /** The share [part] has of [whole], or all of it if the host does not send both. */
        private fun share(meta: JSONObject, part: String, whole: String): Float {
            val all = meta.optInt(whole)
            val shown = meta.optInt(part)
            return if (all > 0 && shown in 1..all) shown.toFloat() / all else 1f
        }
    }
}
