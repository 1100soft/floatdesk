package dev.floatdesk.client.surface

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.pane.MagnifiedWindow

/** Submitted pane geometry includes the visible aperture in pane coordinates. */
internal data class SubmittedPane(
    val key: String,
    val ownerId: Long,
    val childId: Long?,
    val surfaceGeneration: Int,
    val producerGeneration: Int,
    val geometry: MagnifiedWindow,
    val source: FocusRect? = null,
    val framePts: Long? = null,
    val sourceMapping: ScreenPresentation? = null,
)

/** Scene-thread registry. A native owner publishes only after its producer presents. */
internal class SubmittedSurfaces(private val onGeometryChanged: () -> Unit = {}) {
    private val presented = mutableMapOf<Any, SubmittedPane>()

    private val desktops = mutableMapOf<Int, Pair<Any, SubmittedDesktop>>()

    fun publishDesktop(index: Int, owner: Any, geometry: SubmittedDesktop) {
        desktops[index] = owner to geometry
    }

    fun withdrawDesktop(index: Int, owner: Any) {
        if (desktops[index]?.first === owner) desktops.remove(index)
    }

    fun desktop(index: Int): SubmittedDesktop? = desktops[index]?.second

    fun visibleDesktops(): Map<Int, SubmittedDesktop> = desktops.mapValues { it.value.second }

    fun update(owner: Any, pane: SubmittedPane?, opaqueContentPresented: Boolean) {
        if (pane == null || !opaqueContentPresented) withdraw(owner)
        else {
            val previous = presented.put(owner, pane)
            if (previous?.copy(framePts = pane.framePts) != pane) onGeometryChanged()
        }
    }

    fun withdraw(owner: Any) {
        if (presented.remove(owner) != null) onGeometryChanged()
    }

    fun pane(key: String): SubmittedPane? = presented.values.firstOrNull { it.key == key }

    fun visiblePanes(): List<SubmittedPane> = presented.values.toList()

    fun cutoutGeometry(): List<MagnifiedWindow> = presented.values.map { it.geometry }
}
