// Creates the glTF instances behind all touch layers, and keeps them for the next pane.
package dev.floatdesk.client.surface

import androidx.lifecycle.lifecycleScope
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.GltfModel
import androidx.xr.scenecore.GltfModelEntity
import kotlinx.coroutines.launch

/**
 * The touch layers of one session. Each has a model of its own, because of two crash routes in
 * `docs/xr-crash-routes.md`:
 * - Loading a model waits until the renderer has its material. A second instance of a loaded model
 *   gets a copy of the material, and nothing waits for that. Sometimes the renderer then meets the
 *   new triangles before the copy, and rejects everything from this app from then on.
 * - Closing a model destroys a material that the renderer may still use. So nothing here is closed
 *   or disposed. The layer of a closed pane goes to the next pane instead.
 *
 * SceneCore also destroys native objects when their Java objects are garbage collected, so the pool
 * refers to everything it has made. All calls run on main.
 */
@android.annotation.SuppressLint("RestrictedApi")
internal class TouchLayerPool private constructor() {
    /** Columns and rows of patches. A layer can only take the place of one with the same grid. */
    data class Grid(val columns: Int, val rows: Int)

    private val models = mutableListOf<GltfModel>()
    /** Loaded and never used: the pane that asked for it closed in the meantime. */
    private val unused = mutableMapOf<Grid, ArrayDeque<GltfModel>>()
    private val free = mutableMapOf<Grid, ArrayDeque<GltfModelEntity>>()

    /**
     * A layer under [parent], without components. A used one is still hidden and has the shape of
     * its last pane, so the caller sets both in any case.
     */
    suspend fun take(
        session: Session,
        parent: Entity,
        grid: Grid,
        tag: NativeTag,
    ): GltfModelEntity {
        while (true) {
            // Loading suspends, and the pane may close meanwhile.
            if (parent.isDisposed)
                throw java.util.concurrent.CancellationException("Input owner disposed")
            val kept = free[grid]?.removeFirstOrNull()
            if (kept != null) {
                if (kept.isDisposed) continue
                NativeJournal.native(
                    tag,
                    "parent",
                    "target=collider reused=true entity=${System.identityHashCode(kept)}",
                ) {
                    kept.parent = parent
                }
                return kept
            }
            val model = unused[grid]?.removeFirstOrNull()
            if (model != null) return instance(session, parent, grid, model, tag)
            load(session, grid)
        }
    }

    /** Hide [entity], whose components are removed, and keep it for the next pane. */
    fun giveBack(entity: GltfModelEntity, grid: Grid, tag: NativeTag) {
        if (entity.isDisposed) return
        NativeJournal.noteEnabled(tag, "collider", false)
        entity.setEnabled(false)
        NativeJournal.native(
            tag,
            "unparent",
            "target=collider entity=${System.identityHashCode(entity)}",
        ) {
            entity.parent = null
        }
        free.getOrPut(grid) { ArrayDeque() }.addLast(entity)
    }

    /** The only place that makes an instance of a touch model, and only once for each model. */
    private fun instance(
        session: Session,
        parent: Entity,
        grid: Grid,
        model: GltfModel,
        tag: NativeTag,
    ): GltfModelEntity {
        val size = "grid=${grid.columns}x${grid.rows}"
        val entity =
            NativeJournal.native(tag, "create", "target=collider $size") {
                GltfModelEntity.create(session, model, parent = parent)
            }
        NativeJournal.record(
            tag,
            "created",
            "target=collider entity=${System.identityHashCode(entity)} host=${System.identityHashCode(parent)} model=${System.identityHashCode(model)}",
        )
        return entity
    }

    /** Add a model to [unused]. If the caller is cancelled the load goes on, for the next pane. */
    private suspend fun load(session: Session, grid: Grid) {
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        session.lifecycleOwner.lifecycleScope.launch {
            try {
                val model =
                    NativeJournal.native(
                        NativeTag("input-model"),
                        "gltf-load",
                        "grid=${grid.columns}x${grid.rows}",
                    ) {
                        GltfModel.create(
                            session,
                            interactionGridGlb(pixel, grid.columns, grid.rows),
                            "floatdesk-input-${grid.columns}-${grid.rows}-${System.nanoTime()}",
                        )
                    }
                models.add(model)
                unused.getOrPut(grid) { ArrayDeque() }.addLast(model)
                done.complete(Unit)
            } catch (error: Throwable) {
                done.completeExceptionally(error)
            }
        }
        done.await()
    }

    companion object {
        private val pools = java.util.WeakHashMap<Session, TouchLayerPool>()

        /** One transparent pixel, as PNG. */
        private val pixel =
            java.util.Base64.getDecoder()
                .decode(
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGP4DwQACfsD/fteaysAAAAASUVORK5CYII="
                )

        /** The pool of [session]. It is forgotten once the session has destroyed its objects. */
        fun of(session: Session): TouchLayerPool =
            pools.getOrPut(session) {
                session.lifecycleOwner.lifecycle.addObserver(
                    androidx.lifecycle.LifecycleEventObserver { _, event ->
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY)
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                pools.remove(session)
                            }
                    }
                )
                TouchLayerPool()
            }
    }
}
