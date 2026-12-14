package com.nautymac.picostereo

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.Placement
import com.pico.spatial.ui.foundation.dsl.PlacementContext
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.foundation.dsl.launch
import com.pico.spatial.ui.platform.containers.closeWindowContainer
import com.pico.spatial.ui.platform.containers.openWindowContainer

/**
 * The stereo screen of a PICO headset, for an app that is otherwise an ordinary Android app.
 *
 * The app keeps its own activities, which PICO OS shows as flat windows. What it gains here is
 * one more window, the screen: a panel that takes a video [android.view.Surface] and shows the
 * left and right halves of each frame to the matching eye. The app decodes or draws into that
 * surface exactly as it would into a SurfaceView. Nothing is captured from the display.
 *
 * Call [install] once from Application.onCreate, then [open] when there is something to show.
 */
object PicoStereo {
    internal const val TAG = "PicoStereo"
    internal const val CONTAINER_ID = "PicoStereoScreen"
    private const val CONTAINER_TAG = "screen"

    private val main = Handler(Looper.getMainLooper())

    /** Registers the screen window with PICO OS. It opens only when [open] is called. */
    @JvmStatic
    fun install(app: Application) {
        app.launch(::picoStereoApp)
        Log.i(TAG, "stereo screen registered")
    }

    /**
     * Opens the screen (or takes over the one already open) for one stream or one video.
     * Main thread. The surface arrives through [PicoScreen.Listener.onSurfaceReady].
     */
    @JvmStatic
    fun open(context: Context, config: PicoScreen.Config, listener: PicoScreen.Listener): PicoScreen {
        check(Looper.myLooper() == Looper.getMainLooper()) { "PicoStereo.open: main thread only" }
        val screen = PicoScreen(context.applicationContext, config, listener)
        ScreenHub.current?.let { previous ->
            Log.i(TAG, "replacing the screen's previous owner")
            previous.detach(notify = true)
        }
        ScreenHub.current = screen
        Log.i(TAG, "opening the stereo screen: $config")
        context.openWindowContainer(CONTAINER_ID, CONTAINER_TAG, null)
        return screen
    }

    /** Closes the screen if [screen] still owns it. Safe from any thread and more than once. */
    internal fun close(context: Context, screen: PicoScreen) {
        main.post {
            if (ScreenHub.current !== screen) return@post
            ScreenHub.current = null
            runCatching { context.closeWindowContainer(CONTAINER_ID, CONTAINER_TAG) }
                .onFailure { Log.w(TAG, "closing the stereo screen", it) }
        }
    }

    internal fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }
}

/** Which [PicoScreen] the screen window is showing. Read by the window's content. */
internal object ScreenHub {
    var current by mutableStateOf<PicoScreen?>(null)
}

private fun picoStereoApp(scope: SpatialAppScope) =
    with(scope) {
        WindowContainer(
            id = PicoStereo.CONTAINER_ID,
            form = Form.Planar,
            defaultSize = WindowContainerSize(width = 1600.dp, height = 980.dp),
            enableMaterialBackground = true,
            placement = ::screenPlacement,
            targetActivity = PicoScreenActivity::class.java,
        ) {
            ScreenRoot()
        }
    }

/**
 * Where the screen opens: above the app's own window when PICO OS lists one, so the picture
 * does not land on top of the window the viewer is controlling it from.
 */
private fun screenPlacement(context: PlacementContext): Placement {
    val others = context.containers.filter { it.id != PicoStereo.CONTAINER_ID }
    Log.i(
        PicoStereo.TAG,
        "placing the screen; app windows: " + context.containers.joinToString { "${it.id}/${it.tag}" },
    )
    val anchor = others.lastOrNull() ?: return Placement.none()
    return Placement.top(anchor)
}
