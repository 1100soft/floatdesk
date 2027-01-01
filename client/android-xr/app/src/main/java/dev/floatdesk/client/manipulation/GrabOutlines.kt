// Draws the outline of a held screen with points at the hands. Each outline is one native object.
package dev.floatdesk.client.manipulation

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.lifecycleScope
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.GltfModel
import androidx.xr.scenecore.GltfModelEntity
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeNodeState
import dev.floatdesk.client.surface.NativeTag
import dev.floatdesk.client.surface.VideoSurfaceTransactions
import java.nio.file.Paths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Edges of one outline, for flat and curved screens alike. */
private const val EDGES = 24

/** The nodes of the model: the edges, a point at each pinch, then one at each held place. */
private const val PARTS = EDGES + 4

/** The length below which an edge has no direction, and the size of a hidden one. */
private const val NO_LENGTH = 1e-6f

/**
 * The outlines of all guides that are shown at once, which is rarely more than one.
 *
 * The model has a node for each part, and only their transforms change. Each model is used for one
 * outline only, because the renderer has rejected later instances of a model, see
 * `docs/xr-crash-routes.md`. So another outline loads the model again. Call on the main thread.
 */
@android.annotation.SuppressLint("RestrictedApi")
internal class GrabOutlines private constructor(private val session: Session, first: GltfModel) :
    AutoCloseable {
    /** [readyAt] is the uptime in milliseconds from which the outline may be shown. */
    private class Outline(
        val entity: GltfModelEntity,
        val state: NativeNodeState,
        val readyAt: Long,
    ) {
        val poses = arrayOfNulls<Pose>(PARTS)
        val scales = arrayOfNulls<Vector3>(PARTS)
    }

    /** SceneCore destroys a model when nothing refers to it any more, so all of them are kept. */
    private val models = mutableListOf(first)
    private var unused: GltfModel? = first
    private var loading = false
    private var closed = false
    private val outlines = mutableListOf<Outline>()

    val size
        get() = outlines.size

    /**
     * Show an outline for each of [guides] under [parent]. Returns each hand's line from the held
     * place to it, or null while an outline is missing or still settles. Points stay closer to the
     * viewer than [desktopRange].
     */
    fun update(
        parent: Entity,
        guides: List<GrabGuide>,
        desktopRange: Float?,
        submitModel: SurfaceGate,
    ): List<Pair<FloatArray, FloatArray>>? {
        val now = SystemClock.uptimeMillis()
        val lines = mutableListOf<Pair<FloatArray, FloatArray>>()
        var ready = true
        for ((index, guide) in guides.withIndex()) {
            val outline = outlines.getOrNull(index) ?: create(parent, submitModel)
            if (outline == null) {
                ready = false
                continue
            }
            outline.state.parent(parent)
            if (now < outline.readyAt) {
                ready = false
                continue
            }
            lines += place(outline, guide, desktopRange)
            outline.state.enabled(true)
        }
        for (index in guides.size until outlines.size) outlines[index].state.enabled(false)
        return lines.takeIf { ready }
    }

    /** Another outline, hidden, or null while there is no model for it or the gate is closed. */
    private fun create(parent: Entity, submitModel: SurfaceGate): Outline? {
        val model = unused
        if (model == null) {
            loadAnother()
            return null
        }
        var created: GltfModelEntity? = null
        submitModel(Tag, "guide-outline") {
            unused = null
            created =
                NativeJournal.native(Tag, "create", "target=guide-outline parts=$PARTS") {
                    GltfModelEntity.create(session, model, parent = parent)
                }
        }
        val entity = created ?: return null
        check(entity.nodes.size == PARTS) { "The outline has ${entity.nodes.size} parts" }
        val state = NativeNodeState(entity, Tag, "guide-outline-${outlines.size}")
        state.enabled(false)
        val readyAt = SystemClock.uptimeMillis() + VideoSurfaceTransactions.SettleMs
        return Outline(entity, state, readyAt).also(outlines::add)
    }

    /** A load that fails is not repeated, and only the first outlines are shown then. */
    private fun loadAnother() {
        if (loading) return
        loading = true
        session.lifecycleOwner.lifecycleScope.launch {
            try {
                val model = load(session)
                if (closed) release(listOf(model))
                else {
                    models.add(model)
                    unused = model
                    loading = false
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                Log.e("Floatdesk", "Could not load another grab outline", failure)
            }
        }
    }

    private fun place(
        outline: Outline,
        guide: GrabGuide,
        desktopRange: Float?,
    ): List<Pair<FloatArray, FloatArray>> {
        val unit = guide.unitsPerMeter
        val corners = evenOutline(guide.outline)
        for (edge in 0 until EDGES) edge(
            outline,
            edge,
            sceneVector(corners[edge]),
            sceneVector(corners[(edge + 1) % EDGES]),
            .0025f * unit,
        )
        return (0..1).map { hand ->
            val contact =
                foregroundGuidePoint(
                    visibleGrabContact(guide.contacts[hand], guide.eye, unit),
                    guide.eye,
                    unit,
                    desktopRange,
                )
            val pinch = foregroundGuidePoint(guide.pinches[hand], guide.eye, unit, desktopRange)
            point(outline, EDGES + hand, pinch, .004f * unit)
            point(outline, EDGES + 2 + hand, contact, .006f * unit)
            contact to pinch
        }
    }

    /** [outline] with exactly [EDGES] corners, so that flat and curved screens share one model. */
    private fun evenOutline(outline: List<FloatArray>) =
        List(EDGES) { edge ->
            val fraction = edge.toFloat() * outline.size / EDGES
            val from = fraction.toInt()
            val a = outline[from]
            val b = outline[(from + 1) % outline.size]
            FloatArray(3) { axis -> a[axis] + (b[axis] - a[axis]) * (fraction - from) }
        }

    /** Stretch a part between two points. One without a length is too small to be seen. */
    private fun edge(outline: Outline, part: Int, a: Vector3, b: Vector3, width: Float) {
        val delta = b - a
        if (delta.length < NO_LENGTH) {
            move(outline, part, null, Vector3(NO_LENGTH, NO_LENGTH, NO_LENGTH))
            return
        }
        val pose = Pose((a + b) * 0.5f, Quaternion.fromRotation(Vector3.Right, delta))
        move(outline, part, pose, Vector3(delta.length, width, width))
    }

    private fun point(outline: Outline, part: Int, position: FloatArray, radius: Float) =
        move(outline, part, Pose(sceneVector(position)), Vector3(radius, radius, radius))

    /** Submit what has changed. Without a [pose] the part stays where it is. */
    private fun move(outline: Outline, part: Int, pose: Pose?, scale: Vector3) {
        val node = outline.entity.nodes[part]
        if (pose != null && outline.poses[part] != pose) {
            node.localPose = pose
            outline.poses[part] = pose
        }
        if (outline.scales[part] != scale) {
            node.localScale = scale
            outline.scales[part] = scale
        }
    }

    /** The instances go before the models whose materials they use. */
    override fun close() {
        if (closed) return
        closed = true
        for (outline in outlines) if (!outline.entity.isDisposed)
            NativeJournal.native(Tag, "dispose", "target=guide-outline") {
                outline.entity.dispose()
            }
        outlines.clear()
        // A destroyed session has released its models itself.
        if (
            session.lifecycleOwner.lifecycle.currentState !=
                androidx.lifecycle.Lifecycle.State.DESTROYED
        )
            release(models)
    }

    companion object {
        private val Tag = NativeTag("guides")

        suspend fun create(session: Session) = GrabOutlines(session, load(session))

        private suspend fun load(session: Session) =
            NativeJournal.native(Tag, "gltf-load", "asset=grab-outline") {
                GltfModel.create(session, Paths.get("grab-guides/grab-outline.glb"))
            }

        private fun release(models: List<GltfModel>) =
            NativeJournal.native(Tag, "gltf-release", "models=${models.size}") {
                models.forEach { it.close() }
            }
    }
}
