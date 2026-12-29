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

/** Log one event of a drag. [u] and [v] are the contact on the image, from 0 to 1. */
internal fun traceNativeDrag(
    surface: String,
    side: String,
    action: String,
    eventTime: String,
    hasHit: Boolean,
    hasHitPosition: Boolean,
    u: Float?,
    v: Float?,
) {
    Log.i(
        "FloatdeskDrag",
        "native surface=$surface side=$side action=$action event_time=$eventTime hit=$hasHit position=$hasHitPosition uv=$u,$v",
    )
}
