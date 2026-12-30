package dev.floatdesk.client.surface

import android.util.Log
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.SpatialPointerComponent
import androidx.xr.scenecore.SpatialPointerIcon
import androidx.xr.scenecore.SurfaceEntity
import androidx.xr.scenecore.scene
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.subtract
import java.lang.reflect.Method

/** SceneCore 1.0 omits the surface collider switch from the public wrapper. */
internal object SurfaceInput {
    private val runtimeGetter by lazy { SurfaceEntity::class.java.getMethod("getRtEntity") }
    private val colliderMethods = mutableMapOf<Class<*>, Method>()

    /**
     * Let input pass through [surface]. Returns false if this SDK version does not allow it, and
     * then the surface must stay hidden, because it would block what is behind it.
     */
    fun disableCollider(surface: SurfaceEntity): Boolean = runCatching {
        val runtime = runtimeGetter.invoke(surface) ?: error("Surface runtime unavailable")
        val method =
            colliderMethods.getOrPut(runtime.javaClass) {
                runtime.javaClass.getMethod("setColliderEnabled", Boolean::class.javaPrimitiveType)
            }
        method.invoke(runtime, false)
        true
    }
        .getOrElse {
            Log.w("Floatdesk", "Cannot make the guide surface input-transparent", it)
            false
        }
}

/** SceneCore may omit HitInfo after DOWN. The captured event still carries the ray. */
internal fun surfaceInputRay(
    session: Session,
    root: Entity,
    event: InputEvent,
): Pair<FloatArray, FloatArray> {
    fun point(v: Vector3): FloatArray {
        val p = session.scene.activitySpace.transformPoseTo(Pose(v), root).translation
        return floatArrayOf(p.x, p.y, p.z)
    }
    val origin = point(event.origin)
    return origin to subtract(point(event.origin + event.direction), origin)
}

/** Hide the system pointer on [entity] while the wearer aims by [gaze], and show it otherwise. */
internal fun updateSurfaceAimingIcon(entity: Entity?, gaze: Boolean) {
    val icon = if (gaze) SpatialPointerIcon.NONE else SpatialPointerIcon.DEFAULT
    entity?.getComponentsOfType(SpatialPointerComponent::class.java)?.forEach {
        if (it.spatialPointerIcon != icon) it.spatialPointerIcon = icon
    }
}

/** Whether the event belongs to a sequence that has already begun. */
internal fun pointerEventContinues(action: InputEvent.Action) =
    when (action) {
        InputEvent.Action.MOVE,
        InputEvent.Action.UP,
        InputEvent.Action.CANCEL -> true
        else -> false
    }

/** Describe a presented surface in desk space for [traceNativeHand]. */
internal fun tracedShape(
    position: FloatArray,
    rotation: FloatArray,
    width: Float,
    height: Float,
    mesh: MonitorMesh?,
) =
    "position=${position.contentToString()} rotation=${rotation.contentToString()} size=${width}x$height " +
        "eye=${mesh?.eye?.contentToString()} center=${mesh?.center?.contentToString()}"

/**
 * Log one native event of a hand. [u] and [v] are the contact on the image, from 0 to 1. [ray] is
 * the origin and direction in desk space, and [shape] is the surface it was tested against. With
 * them the log can tell a ray that left the surface from a hit that was lost.
 */
internal fun traceNativeHand(
    surface: String,
    side: String,
    event: InputEvent,
    hit: InputEvent.HitInfo?,
    u: Float?,
    v: Float?,
    ray: Pair<FloatArray, FloatArray>?,
    shape: String,
) {
    Log.i(
        "FloatdeskDrag",
        "native surface=$surface side=$side action=${event.action} event_time=${event.timestamp} " +
            "hit=${hit != null} position=${hit?.hitPosition != null} uv=$u,$v " +
            "origin=${ray?.first?.contentToString()} direction=${ray?.second?.contentToString()} $shape",
    )
}
