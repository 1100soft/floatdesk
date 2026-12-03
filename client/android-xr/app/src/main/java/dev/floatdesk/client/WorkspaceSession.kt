package dev.floatdesk.client

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.xr.runtime.Session
import androidx.xr.scenecore.SpatialCapability
import androidx.xr.scenecore.scene
import java.util.function.Consumer

internal data class WorkspaceSessionState(val resumed:Boolean,val spatialUiAvailable:Boolean)

/** Observe the XR session independently of activity and device wake state. */
@Composable
internal fun observeWorkspaceSession(
    session:Session?,
    onSession:(Session?)->Unit,
    onPauseOrStop:()->Unit,
):WorkspaceSessionState {
    val executor=LocalContext.current.mainExecutor
    val save by rememberUpdatedState(onPauseOrStop)
    var resumed by remember(session){mutableStateOf(false)}
    var spatialUiAvailable by remember(session){mutableStateOf(false)}
    val required=remember{setOf(SpatialCapability.SPATIAL_UI,SpatialCapability.SPATIAL_3D_CONTENT)}
    DisposableEffect(session){
        onSession(session)
        val lifecycle=session?.lifecycleOwner?.lifecycle
        resumed=lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED)==true
        spatialUiAvailable=session?.scene?.spatialCapabilities?.containsAll(required)==true
        val observer=LifecycleEventObserver { _,event ->
            if(event==Lifecycle.Event.ON_PAUSE || event==Lifecycle.Event.ON_STOP)save()
            resumed=lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED)==true
        }
        val capabilities=Consumer<Set<SpatialCapability>>{spatialUiAvailable=it.containsAll(required)}
        lifecycle?.addObserver(observer)
        session?.scene?.addSpatialCapabilitiesChangedListener(executor,capabilities)
        onDispose {
            lifecycle?.removeObserver(observer)
            session?.scene?.removeSpatialCapabilitiesChangedListener(capabilities)
            onSession(null)
        }
    }
    return WorkspaceSessionState(resumed,spatialUiAvailable)
}
