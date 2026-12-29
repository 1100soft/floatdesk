package dev.floatdesk.client.tracking

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.xr.arcore.Eye
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Config
import androidx.xr.runtime.EyeTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.scenecore.Entity
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.surface.deskPose
import dev.floatdesk.client.surface.toArray

/** Owns the eye handles and SDK reconfiguration for one XR session loop. */
internal class WorkspaceEyeTracking(private val current: Session, private val context: Context) {
    private val eyeLifecycle = EyeTrackingLifecycle()
    private var gazeEyes = emptyList<Eye>()
    private var eyeRequestAt = SystemClock.uptimeMillis()
    private var eyeNoticeShown = false

    val count
        get() = gazeEyes.size

    val tracked
        get() = gazeEyes.count { it.state.value.trackingState == TrackingState.TRACKING }

    val open
        get() = gazeEyes.count { it.state.value.isOpen }

    fun update(wantEyes: Boolean, resumed: Boolean) {
        val eyeAction =
            eyeLifecycle.update(
                SystemClock.uptimeMillis(),
                resumed,
                wantEyes,
                current.config.eyeTracking == EyeTrackingMode.FINE_TRACKING,
                gazeEyes.size == 2,
                wantEyes &&
                    resumed &&
                    gazeEyes.any { it.state.value.trackingState == TrackingState.TRACKING },
            )
        if (eyeAction.clearResources) {
            gazeEyes = emptyList()
            eyeNoticeShown = false
            eyeRequestAt = SystemClock.uptimeMillis()
        }
        eyeAction.configureFine?.let { fine ->
            val result = trackingResult {
                current.configure(
                    Config.Builder(current.config)
                        .setEyeTracking(
                            if (fine) EyeTrackingMode.FINE_TRACKING else EyeTrackingMode.DISABLED
                        )
                        .build()
                )
            }
            Log.i("Floatdesk", "eye tracking configured enabled=$fine result=$result")
        }
        if (eyeAction.refreshResources) {
            gazeEyes =
                listOfNotNull(
                    trackingResult { Eye.left(current) }.getOrNull(),
                    trackingResult { Eye.right(current) }.getOrNull(),
                )
            Log.i("Floatdesk", "eye resources refreshed count=${gazeEyes.size}")
        }
        if (
            wantEyes &&
                resumed &&
                gazeEyes.isEmpty() &&
                SystemClock.uptimeMillis() - eyeRequestAt >= 1500 &&
                !eyeNoticeShown
        ) {
            eyeNoticeShown = true
            Toast.makeText(
                    context,
                    "Eye tracking is unavailable. Hand pointing remains available.",
                    Toast.LENGTH_LONG,
                )
                .show()
        }
    }

    fun rays(root: Entity, devicePose: Pose?): List<Pair<FloatArray, FloatArray>> {
        devicePose ?: return emptyList()
        return gazeEyes.mapNotNull { eye ->
            val state = eye.state.value
            if (!state.isOpen || state.trackingState != TrackingState.TRACKING) null
            else {
                val gaze = frameConversion {
                    deskPose(current, root, devicePose.compose(state.pose))
                }
                val q = gaze.rotation
                gaze.translation.toArray() to
                    rotateVector(floatArrayOf(q.x, q.y, q.z, q.w), 0f, 0f, -1f)
            }
        }
    }
}
