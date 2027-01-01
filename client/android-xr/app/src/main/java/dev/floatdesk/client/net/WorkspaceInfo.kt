package dev.floatdesk.client.net

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.input.FocusHover
import dev.floatdesk.client.input.FocusTarget

/**
 * A window on the host, in pixels of the host desktop.
 *
 * [transientFor] is the window that owns it. A [panel] belongs to the desktop shell. A [detached]
 * window lies far from its owner, so the host captures it on its own.
 */
internal data class DesktopWindow(
    val id: Long,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val panel: Boolean = false,
    val transientFor: Long? = null,
    val modal: Boolean = false,
    val detached: Boolean = false,
) {
    /**
     * The host can report a window before it has an extent. A pane or mesh cannot be built for it.
     */
    val drawable: Boolean
        get() = width > 0 && height > 0

    /**
     * Whether [other] is the same window in the same place. The frame of a capture describes its
     * window by this only, so the other fields can differ from those in a catalogue.
     */
    fun sameBounds(other: DesktopWindow) =
        id == other.id &&
            x == other.x &&
            y == other.y &&
            width == other.width &&
            height == other.height
}

/**
 * A child separated from its parent by more than this share of the parent's extent opens at the
 * magnifier center. Must equal `FAR_CHILD_GAP` in the host's `windows.rs`, which captures such a
 * child on its own.
 */
internal const val FarChildGap = .1f

internal fun DesktopWindow.farFrom(parent: DesktopWindow): Boolean {
    val gapX = maxOf(parent.x.toLong() - x - width, x.toLong() - parent.x - parent.width, 0L)
    val gapY = maxOf(parent.y.toLong() - y - height, y.toLong() - parent.y - parent.height, 0L)
    return gapX > parent.width * FarChildGap || gapY > parent.height * FarChildGap
}

/**
 * A screen of the host. Position and size are in pixels of the host desktop. [managed] marks a
 * virtual screen, which can be resized and removed.
 */
internal data class DesktopOutput(
    val name: String,
    val width: Int,
    val height: Int,
    val x: Int,
    val y: Int,
    val managed: Boolean,
    val primary: Boolean,
    val role: Int,
    val modes: List<Pair<Int, Int>>,
    val refreshHz: Double = 0.0,
)

/**
 * The state of the host as it last reported it.
 *
 * [available] is how many virtual screens can still be added. [limits] is the largest desktop in
 * pixels. [windows] is the catalogue of application windows and [systemWindows] that of the desktop
 * shell. [activeWindow] has the focus of the host, and is null if an older host does not say.
 * [windowFocus], [gazeFocus] and [windowMagnify] tell what the host supports.
 */
internal data class WorkspaceInfo(
    val screens: List<DesktopOutput>,
    val available: Int,
    val modes: List<Pair<Int, Int>>,
    val cpuThreads: Int,
    val recommendedPixels: Long,
    val fps: Int,
    val estimate: String,
    val setupRequired: Boolean,
    val limits: Pair<Int, Int> = 32767 to 32767,
    val windowFocus: Boolean = false,
    val windows: List<DesktopWindow> = emptyList(),
    val gazeFocus: Boolean = false,
    val windowMagnify: Boolean = false,
    val systemWindows: List<DesktopWindow> = emptyList(),
    val virtualScreensDisabled: Boolean = false,
    val activeWindow: Long? = null,
) {
    /** Follow explicit ownership only. A separate top-level window is its own content. */
    fun magnificationOwner(id: Long): Long {
        var current = id
        val visited = mutableSetOf<Long>()
        while (visited.add(current)) {
            val parent = windows.firstOrNull { it.id == current }?.transientFor ?: return current
            if (windows.none { it.id == parent }) return current
            current = parent
        }
        return id
    }

    /** Left, top, width and height of all screens together, in host pixels. */
    fun bounds(): IntArray? {
        if (screens.isEmpty()) return null
        val x = screens.minOf { it.x }
        val y = screens.minOf { it.y }
        return intArrayOf(
            x,
            y,
            screens.maxOf { it.x + it.width } - x,
            screens.maxOf { it.y + it.height } - y,
        )
    }

    /**
     * [captured] maps a capture owner to its child regions; uncatalogued menus there resolve to
     * that owner.
     */
    fun hover(
        u: Float,
        v: Float,
        captured: Map<Long, List<DesktopWindow>> = emptyMap(),
    ): FocusHover? {
        val b = bounds() ?: return null
        val x = b[0] + u * b[2]
        val y = b[1] + v * b[3]
        val screen =
            screens.firstOrNull {
                x >= it.x && x <= it.x + it.width && y >= it.y && y <= it.y + it.height
            } ?: return null
        fun rect(x: Int, y: Int, w: Int, h: Int) =
            FocusRect(
                (x - b[0]).toFloat() / b[2],
                (y - b[1]).toFloat() / b[3],
                (x + w - b[0]).toFloat() / b[2],
                (y + h - b[1]).toFloat() / b[3],
            )
        val display =
            FocusTarget(
                rect(screen.x, screen.y, screen.width, screen.height),
                screen.name,
                contactU = u,
                contactV = v,
            )
        fun DesktopWindow.contains() =
            x >= this.x && x <= this.x + width && y >= this.y && y <= this.y + height
        val menuOwner =
            captured.entries
                .firstOrNull { (_, rows) ->
                    rows.any { row -> row.contains() && windows.none { it.id == row.id } }
                }
                ?.key
        val window =
            if (windowFocus)
                menuOwner?.let { id -> windows.firstOrNull { it.id == id } }
                    ?: windows.firstOrNull { it.contains() }
            else null
        return FocusHover(
            display,
            window?.let {
                FocusTarget(rect(it.x, it.y, it.width, it.height), screen.name, it.id, u, v)
            },
        )
    }
}
