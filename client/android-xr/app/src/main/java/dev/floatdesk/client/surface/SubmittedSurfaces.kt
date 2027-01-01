package dev.floatdesk.client.surface

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.pane.MagnifiedWindow

/**
 * Submitted pane geometry includes the visible aperture in pane coordinates.
 *
 * [attached] is set for a pane that was brought in front of others: the same picture at the depth
 * of the pane it belongs to. Only the mouse map uses it. Drawing and input use [geometry].
 *
 * [continues] is the key of the pane whose picture a menu on a popup sheet extends. The mouse map
 * then takes the menu's place from that pane.
 */
internal data class SubmittedPane(
    val key: String,
    val ownerId: Long,
    val childId: Long?,
    val surfaceGeneration: Int,
    val geometry: MagnifiedWindow,
    val source: FocusRect? = null,
    val framePts: Long? = null,
    val sourceMapping: ScreenPresentation? = null,
    val attached: MagnifiedWindow? = null,
    val continues: String? = null,
)

/**
 * Scene-thread registry. A native owner publishes only after its producer presents, and stays
 * published for as long as its picture can be seen, also when that picture no longer changes.
 */
internal class SubmittedSurfaces(private val onGeometryChanged: () -> Unit = {}) {
    private val presented = mutableMapOf<Any, List<SubmittedPane>>()

    private val desktops = mutableMapOf<Int, Pair<Any, SubmittedDesktop>>()

    /** [owner] presents the desktop at [index] with this geometry. */
    fun publishDesktop(index: Int, owner: Any, geometry: SubmittedDesktop) {
        desktops[index] = owner to geometry
    }

    /** The desktop is no longer visible. Does nothing if another owner has published it since. */
    fun withdrawDesktop(index: Int, owner: Any) {
        if (desktops[index]?.first === owner) desktops.remove(index)
    }

    /** The presented geometry of one desktop, or null while it is not visible. */
    fun desktop(index: Int): SubmittedDesktop? = desktops[index]?.second

    /** The presented desktops, by index. */
    fun visibleDesktops(): Map<Int, SubmittedDesktop> = desktops.mapValues { it.value.second }

    /** Publish the [pane] of [owner], or withdraw it while it has no visible opaque frame. */
    fun update(owner: Any, pane: SubmittedPane?, opaqueContentPresented: Boolean) {
        update(owner, listOfNotNull(pane.takeIf { opaqueContentPresented }))
    }

    /** Publish all [panes] that one surface shows, or withdraw it while there are none. */
    fun update(owner: Any, panes: List<SubmittedPane>) {
        if (panes.isEmpty()) {
            withdraw(owner)
            return
        }
        fun withoutFrames(shown: List<SubmittedPane>?) = shown?.map { it.copy(framePts = null) }
        if (withoutFrames(presented.put(owner, panes)) != withoutFrames(panes)) onGeometryChanged()
    }

    /**
     * The producer of [owner] has ended. If its last picture stays on the surface, so does the
     * pane. Otherwise the mouse could not reach a pane that the wearer sees.
     */
    fun producerEnded(owner: Any, pictureStays: Boolean) {
        if (!pictureStays) withdraw(owner)
    }

    /** The last picture of [owner] was moved. It still shows the same window and source. */
    fun movePicture(owner: Any, geometry: MagnifiedWindow, attached: MagnifiedWindow?) {
        val panes = presented[owner] ?: return
        update(owner, panes.map { it.copy(geometry = geometry, attached = attached) })
    }

    /** The pane of [owner] is no longer visible. */
    fun withdraw(owner: Any) {
        if (presented.remove(owner) != null) onGeometryChanged()
    }

    /** The visible pane with this slot key. */
    fun pane(key: String): SubmittedPane? =
        presented.values.firstNotNullOfOrNull { panes -> panes.firstOrNull { it.key == key } }

    /** All visible panes, in the order in which they appeared. */
    fun visiblePanes(): List<SubmittedPane> = presented.values.flatten()

    /** The geometry of all visible panes, for cutting them out of a curved desktop. */
    fun cutoutGeometry(): List<MagnifiedWindow> = visiblePanes().map { it.geometry }
}
