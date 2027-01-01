package dev.floatdesk.client

import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.xr.scenecore.scene
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.workspace.WorkspaceStore
import java.io.File

/**
 * The only activity. It owns the saved workspace and the XR session handle, and keeps the native
 * journal; everything visible is in [FloatdeskApp].
 */
class MainActivity : ComponentActivity() {
    private lateinit var store: WorkspaceStore
    private var activeSession: androidx.xr.runtime.Session? = null
    private val activityResumed = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WakeTrace.install(filesDir)
        val awake = getSystemService(PowerManager::class.java).isInteractive
        WakeTrace.record("activity create awake=$awake")
        // An activity created while the headset sleeps is never given the spatial capabilities, not
        // even after waking, and shows a gray scene until its task is removed. Leave no such task
        // behind. The next start is then an ordinary one.
        if (!awake) {
            finishAndRemoveTask()
            return
        }
        NativeJournal.install(android.os.Process.myPid(), android.os.SystemClock::uptimeMillis) {
            android.util.Log.i(NativeJournal.Tag, it)
        }
        // A root XR task should pause on Back, just as on Home. Keeping its
        // session avoids the reproducible native SDK final-teardown fault;
        // existing lifecycle gates stop video/input work while backgrounded.
        onBackPressedDispatcher.addCallback(this) { moveTaskToBack(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        store = WorkspaceStore(File(filesDir, "workspace.json"))
        val permissions =
            arrayOf(
                    "android.permission.HAND_TRACKING",
                    "android.permission.HEAD_TRACKING",
                )
                .filter {
                    checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
                }
        if (permissions.isNotEmpty()) {
            requestPermissions(permissions.toTypedArray(), 7)
        }
        val dump =
            if (intent.getBooleanExtra("floatdesk_dump", false)) {
                File(getExternalFilesDir(null), "frame.jpg")
            } else {
                null
            }
        setContent {
            FloatdeskApp(
                store = store,
                dumpFile = dump,
                activityResumed = activityResumed.value,
                onSession = { activeSession = it },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed.value = true
        WakeTrace.record("activity resume session=${activeSession!=null}")
        // The Activity can resume before the XR lifecycle. Do not wait for XR
        // frame callbacks to request the full-space state that restarts them.
        activeSession?.let { session ->
            runCatching { session.scene.requestFullSpace() }
                .onFailure {
                    WakeTrace.record(
                        "activity Full Space request failed: ${it.javaClass.simpleName}"
                    )
                }
        }
    }

    override fun onPause() {
        activityResumed.value = false
        WakeTrace.record("activity pause")
        super.onPause()
    }

    override fun onStop() {
        WakeTrace.record("activity stop finishing=$isFinishing")
        // SceneCore tears down native resources before Activity.onDestroy. Dispose
        // our Compose scene while the XR session is still alive, stopping producers
        // and releasing child entities before that native teardown starts.
        if (isFinishing || isChangingConfigurations) {
            val content = findViewById<android.view.ViewGroup>(android.R.id.content)
            for (i in 0 until content.childCount) (content.getChildAt(i)
                    as? androidx.compose.ui.platform.ComposeView)
                ?.disposeComposition()
        }
        super.onStop()
    }
}
