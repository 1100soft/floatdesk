package dev.floatdesk.client.manipulation

import android.annotation.SuppressLint
import android.graphics.PorterDuff
import android.os.SystemClock
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi
import androidx.xr.scenecore.SurfaceEntity
import dev.floatdesk.client.geometry.VideoGeometry
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeNodeState
import dev.floatdesk.client.surface.NativeTag
import dev.floatdesk.client.surface.SurfaceInput
import dev.floatdesk.client.surface.VideoSurfaceTransactions
import dev.floatdesk.client.surface.nativeVideoMesh

/** Shortest time in milliseconds between two beam allocations. */
private const val ALLOCATION_INTERVAL_MS = 90L

/** The hands in the order of their beams. */
private val HANDS = listOf("left", "right")

/** Cyan for the left hand and violet for the right, as ARGB. */
private val COLORS = listOf(0xCC50E8FF.toInt(), 0xCCC386FF.toInt())

/**
 * One beam for each hand. It shows where the hand points, or ties the hand to what it holds.
 *
 * Each beam is created once and then only moved, stretched and faded. It has no collider, so it
 * never catches input. A new one stays without a parent until its material has settled.
 */
@SuppressLint("RestrictedApi")
internal class GuideBeams(private val session: Session) : AutoCloseable {
    private val beams = arrayOfNulls<SurfaceEntity>(HANDS.size)
    private val states = java.util.IdentityHashMap<Entity, NativeNodeState>()

    /** Uptime in milliseconds from which a beam may be shown. */
    private val readyAt = java.util.IdentityHashMap<SurfaceEntity, Long>()
    private val deferred = mutableSetOf<String>()
    private var nextAllocation = 0L

    val size
        get() = beams.count { it != null }

    private fun target(index: Int) = "hand-beam-${HANDS[index]}"

    private fun state(entity: Entity, target: String) =
        states.getOrPut(entity) { NativeNodeState(entity, NativeTag("guides"), target) }

    /** Whether both beams exist and have settled at [now], in uptime milliseconds. */
    fun ready(now: Long) = beams.all { it != null && settled(it, now) }

    private fun settled(beam: SurfaceEntity, now: Long) = now >= (readyAt[beam] ?: 0L)

    /**
     * Create the missing beams ahead of time, so that a two-hand preview never has to allocate a
     * material-backed beam after hiding the ordinary aim rays.
     */
    fun prewarm(submitSurface: SurfaceGate) {
        for (index in beams.indices) {
            if (beams[index] != null) continue
            val created = create(COLORS[index], target(index), submitSurface) ?: continue
            beams[index] = created
            NativeJournal.record(
                NativeTag("guides"),
                "beam-prewarmed",
                "target=${target(index)} entity=${System.identityHashCode(created)}",
            )
        }
    }

    /**
     * Show a beam from the first to the second point of each hand's entry in [rays], [width] wide.
     * Points are desk space, in scene units. A missing or empty ray hides its beam, and entries
     * after the second are not shown. Without [allocate] a beam that does not exist yet is left
     * out.
     */
    fun update(
        parent: Entity,
        rays: List<Pair<FloatArray, FloatArray>?>,
        width: Float,
        alpha: Float,
        submitSurface: SurfaceGate,
        allocate: Boolean = true,
    ) {
        for (index in beams.indices) {
            val target = target(index)
            val ray = rays.getOrNull(index)
            val from = ray?.first?.let(::sceneVector)
            val to = ray?.second?.let(::sceneVector)
            if (from == null || to == null || (to - from).length < .00001f) {
                hide(index)
                continue
            }
            val beam =
                beams[index] ?: (if (allocate) allocate(index, submitSurface) else null) ?: continue
            if (!settled(beam, SystemClock.uptimeMillis())) continue
            if (deferred.remove(target))
                NativeJournal.record(
                    NativeTag("guides"),
                    "beam-allocation-ready",
                    "target=$target entity=${System.identityHashCode(beam)}",
                )
            val delta = to - from
            state(beam, target).apply {
                this.parent(parent)
                pose(Pose((from + to) * .5f, Quaternion.fromRotation(Vector3.Right, delta)))
                scale(Vector3(delta.length, width, width))
                alpha(alpha)
                enabled(true)
            }
        }
    }

    private fun hide(index: Int) {
        val beam = beams[index] ?: return
        if (settled(beam, SystemClock.uptimeMillis())) state(beam, target(index)).enabled(false)
    }

    private fun allocate(index: Int, submitSurface: SurfaceGate): SurfaceEntity? {
        val target = target(index)
        val created = create(COLORS[index], target, submitSurface)
        if (created == null) {
            if (deferred.add(target))
                NativeJournal.record(
                    NativeTag("guides"),
                    "beam-allocation-deferred",
                    "purpose=hand target=$target",
                )
            return null
        }
        beams[index] = created
        NativeJournal.record(
            NativeTag("guides"),
            "beam-allocated",
            "target=$target entity=${System.identityHashCode(created)}",
        )
        return created
    }

    /** Create one beam, unless the last one is too recent or the gate is closed. */
    @OptIn(ExperimentalSurfaceEntityPixelDimensionsApi::class)
    private fun create(
        color: Int,
        target: String,
        submitSurface: SurfaceGate,
    ): SurfaceEntity? {
        val now = SystemClock.uptimeMillis()
        if (now < nextAllocation) return null
        nextAllocation = now + 90L
        var created: SurfaceEntity? = null
        if (
            !submitSurface(NativeTag("guides"), target) {
                val entity =
                    NativeJournal.native(NativeTag("guides"), "create", "target=$target") {
                        SurfaceEntity.create(
                            session,
                            shape = nativeVideoMesh(beamGeometry),
                            parent = null,
                            superSampling = SurfaceEntity.SuperSampling.NONE,
                            mediaBlendingMode = SurfaceEntity.MediaBlendingMode.TRANSPARENT,
                        )
                    }
                if (
                    !NativeJournal.native(
                        NativeTag("guides"),
                        "collider-disable",
                        "target=$target",
                    ) {
                        SurfaceInput.disableCollider(entity)
                    }
                ) {
                    NativeJournal.native(
                        NativeTag("guides"),
                        "dispose",
                        "target=$target failed=true",
                    ) {
                        entity.dispose()
                    }
                    return@submitSurface
                }
                NativeJournal.native(NativeTag("guides"), "texture-size", "target=$target") {
                    entity.setSurfacePixelDimensions(IntSize2d(16, 8))
                }
                val surface = entity.getSurface()
                val canvas = surface.lockCanvas(null)
                try {
                    canvas.drawColor(color, PorterDuff.Mode.SRC)
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                created = entity
            }
        )
            return null
        val entity = created ?: return null
        // Keep a newly-created beam unattached until its material has settled.
        val readyAt = SystemClock.uptimeMillis() + VideoSurfaceTransactions.SettleMs
        this.readyAt[entity] = readyAt
        NativeJournal.record(
            NativeTag("guides"),
            "surface-settle",
            "target=$target ready_at=$readyAt",
        )
        return entity
    }

    override fun close() {
        beams.forEachIndexed { index, beam ->
            if (beam != null && !beam.isDisposed) {
                NativeJournal.native(
                    NativeTag("guides"),
                    "parent",
                    "target=${target(index)} attached=false",
                ) {
                    beam.parent = null
                }
                NativeJournal.native(NativeTag("guides"), "dispose", "target=${target(index)}") {
                    beam.dispose()
                }
            }
        }
        beams.fill(null)
    }
}

/** A box from -.5 to .5 on each axis. A beam stretches it from hand to target along x. */
private val beamGeometry =
    VideoGeometry(
        floatArrayOf(
            -.5f,
            -.5f,
            -.5f,
            -.5f,
            .5f,
            -.5f,
            .5f,
            .5f,
            -.5f,
            .5f,
            -.5f,
            -.5f,
            -.5f,
            -.5f,
            .5f,
            -.5f,
            .5f,
            .5f,
            .5f,
            .5f,
            .5f,
            .5f,
            -.5f,
            .5f,
        ),
        FloatArray(16) { .5f },
        intArrayOf(
            0,
            1,
            2,
            0,
            2,
            3,
            4,
            6,
            5,
            4,
            7,
            6,
            0,
            4,
            5,
            0,
            5,
            1,
            3,
            2,
            6,
            3,
            6,
            7,
            1,
            5,
            6,
            1,
            6,
            2,
            0,
            3,
            7,
            0,
            7,
            4,
        ),
    )
