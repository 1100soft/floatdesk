// The invisible triangles that receive hands and pointers on a curved pane or desktop.
package dev.floatdesk.client.surface

import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Component
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.GltfModelEntity
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.SpatialPointerComponent
import androidx.xr.scenecore.SpatialPointerIcon
import dev.floatdesk.client.geometry.InteractionPatch
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.interactionAreaPatches
import dev.floatdesk.client.geometry.interactionPatches

/**
 * Transparent triangles from [TouchLayerPool]. A new shape only changes the transforms of their
 * nodes, and the native model and material stay.
 */
internal class CurvedMonitorInput
private constructor(
    var mesh: MonitorMesh?,
    private var width: Float,
    private var height: Float,
    val entity: GltfModelEntity,
    private val component: InteractableComponent,
    private val pointer: SpatialPointerComponent,
    private val grid: TouchLayerPool.Grid,
    private val pool: TouchLayerPool,
    private val tag: NativeTag,
) : AutoCloseable {
    private var closed = false

    /** Follow a new mesh. The entity and its material stay. */
    fun update(next: MonitorMesh) = updateGeometry(next, next.width, next.height)

    /**
     * Follow a new shape: [next], or a flat surface of [width] by [height] scene units if it is
     * null.
     */
    fun updateGeometry(next: MonitorMesh?, width: Float, height: Float) {
        if (closed || mesh === next && this.width == width && this.height == height) return
        updateMeshPatches(entity, next, grid.columns, grid.rows, width, height)
        mesh = next
        this.width = width
        this.height = height
    }

    /** Cover only [areas] of [next], as in [interactionAreaPatches]. At least one is needed. */
    fun updateAreas(next: MonitorMesh, areas: List<FloatArray>) {
        if (closed) return
        applyPatches(entity, interactionAreaPatches(areas, next, grid.columns * grid.rows * 2))
        // The next whole shape differs from this one in any case.
        mesh = null
        width = 0f
        height = 0f
    }

    override fun close() = detach()

    /** Stop receiving input. The entity and its material go to the next pane, see [pool]. */
    @android.annotation.SuppressLint("RestrictedApi")
    fun detach() {
        if (closed) return
        closed = true
        if (entity.isDisposed) return
        NativeJournal.native(
            tag,
            "collider-detach",
            "target=collider retained=true entity=${System.identityHashCode(entity)}",
        ) {
            entity.removeComponent(pointer)
            entity.removeComponent(component)
        }
        pool.giveBack(entity, grid, tag)
    }

    companion object {
        @android.annotation.SuppressLint("RestrictedApi")
        suspend fun create(
            session: Session,
            parent: Entity,
            mesh: MonitorMesh?,
            columns: Int = 12,
            rows: Int = 8,
            width: Float = requireNotNull(mesh).width,
            height: Float = requireNotNull(mesh).height,
            tag: NativeTag = NativeTag("input"),
            listener: (InputEvent) -> Unit,
        ): CurvedMonitorInput {
            val pool = TouchLayerPool.of(session)
            val grid = TouchLayerPool.Grid(columns, rows)
            val created = pool.take(session, parent, grid, tag)
            val attached = mutableListOf<Component>()
            try {
                updateMeshPatches(created, mesh, columns, rows, width, height)
                val component = NativeMonitorInput.create(session, listener)
                NativeJournal.native(tag, "collider-attach", "target=collider") {
                    check(created.addComponent(component)) {
                        "Could not attach curved monitor interaction"
                    }
                }
                attached.add(component)
                val pointer = SpatialPointerComponent.create(session)
                NativeJournal.native(tag, "pointer-attach", "target=collider") {
                    check(created.addComponent(pointer)) { "Could not set curved monitor pointer" }
                }
                pointer.spatialPointerIcon = SpatialPointerIcon.NONE
                return CurvedMonitorInput(
                    mesh,
                    width,
                    height,
                    created,
                    component,
                    pointer,
                    grid,
                    pool,
                    tag,
                )
            } catch (failure: Throwable) {
                if (!created.isDisposed) attached.forEach(created::removeComponent)
                pool.giveBack(created, grid, tag)
                throw failure
            }
        }
    }
}

/**
 * Lay the triangles of [entity] onto [mesh], or onto a flat surface if it is null. Each patch is a
 * parent node with a child: two rotations and a scale between them can form any triangle, and only
 * transforms change, not native geometry. [columns] and [rows] must be those of the loaded grid.
 */
internal fun updateMeshPatches(
    entity: GltfModelEntity,
    mesh: MonitorMesh?,
    columns: Int = 12,
    rows: Int = 8,
    width: Float = requireNotNull(mesh).width,
    height: Float = requireNotNull(mesh).height,
) {
    applyPatches(entity, interactionPatches(width, height, mesh, columns, rows))
}

private fun applyPatches(entity: GltfModelEntity, patches: List<InteractionPatch>) {
    check(entity.nodes.size == patches.size * 2)
    patches.forEachIndexed { i, p ->
        val q = p.rotation
        val child = p.childRotation
        entity.nodes[i * 2].localPose =
            Pose(Vector3(p.center[0], p.center[1], p.center[2]), Quaternion(q[0], q[1], q[2], q[3]))
        entity.nodes[i * 2].localScale = Vector3(p.scale[0], p.scale[1], 1f)
        entity.nodes[i * 2 + 1].localPose =
            Pose(Vector3(0f, 0f, 0f), Quaternion(child[0], child[1], child[2], child[3]))
    }
}
