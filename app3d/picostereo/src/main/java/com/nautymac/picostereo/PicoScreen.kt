package com.nautymac.picostereo

import android.content.Context
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * One use of the stereo screen: a stream or a video, from [PicoStereo.open] to [close].
 *
 * All calls are main-thread unless a method says otherwise.
 */
class PicoScreen internal constructor(
    private val appContext: Context,
    config: Config,
    private val listener: Listener,
) {
    /**
     * What will be drawn into the screen's surface.
     *
     * @param frameWidth width of the frames the app produces, in pixels
     * @param frameHeight height of those frames
     * @param displayAspect width over height of the picture one eye should see. A half-width
     *   side-by-side 1920x1080 frame and a full-width 3840x1080 one are both 16:9 here.
     * @param layout how the two eyes sit in the frame: [LAYOUT_MONO], [LAYOUT_SBS], [LAYOUT_TB]
     * @param convert2d the frames are flat and the headset's own converter should make the pair
     * @param glProducer the app draws with OpenGL (false: a video decoder writes the frames)
     * @param frameRate frames per second the app expects to deliver
     */
    class Config
    @JvmOverloads
    constructor(
        @JvmField val frameWidth: Int,
        @JvmField val frameHeight: Int,
        @JvmField val displayAspect: Float,
        @JvmField val layout: Int,
        @JvmField val convert2d: Boolean = false,
        @JvmField val glProducer: Boolean = false,
        @JvmField val frameRate: Float = 60f,
    ) {
        fun withConvert2d(convert: Boolean) =
            Config(frameWidth, frameHeight, displayAspect, layout, convert, glProducer, frameRate)

        override fun toString() =
            "${frameWidth}x$frameHeight aspect=$displayAspect layout=$layout convert=$convert2d" +
                " gl=$glProducer fps=$frameRate"
    }

    interface Listener {
        /**
         * The surface to decode or draw into. Its frames are [width] by [height]. Called again
         * with a new surface after [onSurfaceLost] if the screen had to be rebuilt.
         */
        fun onSurfaceReady(surface: Surface, width: Int, height: Int)

        /** Stop using the surface now: it is released right after this returns. */
        fun onSurfaceLost()

        /** The viewer closed the screen window. */
        fun onScreenClosed()

        /**
         * The headset's 2D-to-3D converter could not start or stopped answering.
         *
         * @return true if the app can move to a new surface now (the screen then carries on
         *   flat and calls [onSurfaceReady] again), false to leave things as they are
         */
        fun onConverterFailed(reason: String): Boolean

        /**
         * The viewer pinched on the picture (looked at a spot and pinched, or pointed a
         * controller and pulled the trigger).
         *
         * @param action [MotionEvent.ACTION_DOWN], ACTION_MOVE, ACTION_UP or ACTION_CANCEL
         * @param x where on the picture one eye sees, 0 at its left edge and 1 at its right
         * @param y 0 at the top of that picture and 1 at the bottom
         */
        fun onTouch(action: Int, x: Float, y: Float): Boolean

        /** A key pressed while the screen window had the focus. */
        fun onKeyEvent(event: KeyEvent): Boolean

        /** A gamepad, mouse or other non-touch motion while the screen window had the focus. */
        fun onMotionEvent(event: MotionEvent): Boolean
    }

    companion object {
        const val LAYOUT_MONO = 0
        const val LAYOUT_SBS = 1
        const val LAYOUT_TB = 2
    }

    internal var config by mutableStateOf(config)
        private set

    /** Eye layout the viewer has picked; starts as the app's. */
    internal var layout by mutableIntStateOf(config.layout)

    /** False shows the frame as it is, both halves to both eyes. */
    internal var stereoEnabled by mutableStateOf(true)

    /** The converter is running, so the picture on the panel is always side by side. */
    internal var converting by mutableStateOf(false)

    /** A line for the viewer, shown under the picture. */
    internal var note by mutableStateOf<String?>(null)

    /** Bumped to make the window rebuild its texture and hand out a new surface. */
    internal var generation by mutableIntStateOf(0)
        private set

    private var detached = false

    /** Which eye layout the frames have. Ignored while the converter is running. */
    fun setLayout(layout: Int) = PicoStereo.runOnMain { this.layout = layout }

    /** Turns the split between the eyes on or off without touching the surface. */
    fun setStereoEnabled(enabled: Boolean) = PicoStereo.runOnMain { stereoEnabled = enabled }

    /** Shows a short line under the picture, or clears it with null. */
    fun setNote(text: String?) = PicoStereo.runOnMain { note = text }

    /**
     * Changes what the app will draw (size, converter on or off). The current surface is taken
     * away with [Listener.onSurfaceLost] and a new one follows.
     */
    fun reconfigure(config: Config) =
        PicoStereo.runOnMain {
            if (detached) return@runOnMain
            Log.i(PicoStereo.TAG, "reconfigure: $config")
            this.config = config
            // The new frames have their own eye layout; what the viewer picked for the old
            // ones (and any note about them) no longer applies.
            layout = config.layout
            stereoEnabled = true
            note = null
            generation++
        }

    /** Closes the screen window. The surface is taken away first. */
    fun close() {
        PicoStereo.runOnMain { detached = true }
        PicoStereo.close(appContext, this)
    }

    internal val isDetached
        get() = detached

    internal fun deliverSurface(surface: Surface, width: Int, height: Int) {
        if (!detached) listener.onSurfaceReady(surface, width, height)
    }

    internal fun surfaceLost() {
        runCatching { listener.onSurfaceLost() }
            .onFailure { Log.w(PicoStereo.TAG, "onSurfaceLost", it) }
    }

    internal fun converterFailed(reason: String): Boolean =
        runCatching { listener.onConverterFailed(reason) }.getOrDefault(false)

    /** The window is gone, or another owner took it. */
    internal fun detach(notify: Boolean) {
        if (detached) return
        detached = true
        if (notify) {
            runCatching { listener.onScreenClosed() }
                .onFailure { Log.w(PicoStereo.TAG, "onScreenClosed", it) }
        }
    }

    internal fun dispatchTouch(action: Int, x: Float, y: Float): Boolean =
        !detached && runCatching { listener.onTouch(action, x, y) }.getOrDefault(false)

    internal fun dispatchKey(event: KeyEvent): Boolean =
        !detached && runCatching { listener.onKeyEvent(event) }.getOrDefault(false)

    internal fun dispatchMotion(event: MotionEvent): Boolean =
        !detached && runCatching { listener.onMotionEvent(event) }.getOrDefault(false)
}
