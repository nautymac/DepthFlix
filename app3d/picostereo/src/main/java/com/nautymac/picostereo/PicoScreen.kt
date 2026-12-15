package com.nautymac.picostereo

import android.content.Context
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.lang.ref.WeakReference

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

        /** Text from the on-screen keyboard that [showKeyboard] brought up. */
        fun onText(text: CharSequence): Boolean

        /** The on-screen keyboard took back [before] characters. */
        fun onDeleteText(before: Int): Boolean
    }

    /** Receives the time the viewer dragged the timeline to. */
    fun interface SeekListener {
        fun onSeek(positionMs: Long)
    }

    companion object {
        const val LAYOUT_MONO = 0
        const val LAYOUT_SBS = 1
        const val LAYOUT_TB = 2

        /** Nothing under the picture. */
        const val BAR_NONE = 0

        /** The bar goes away by itself while the picture plays; [toggleBar] brings it back. */
        const val BAR_AUTO_HIDE = 1

        /**
         * The bar folds into one small button under the picture. For a picture whose pinches
         * already mean something else (a click on the PC), so they cannot open the bar.
         */
        const val BAR_HANDLE = 2
    }

    internal var config by mutableStateOf(config)
        private set

    /** Eye layout the viewer has picked; starts as the app's. */
    internal var layout by mutableIntStateOf(config.layout)

    /** False shows the frame as it is, both halves to both eyes. */
    internal var stereoEnabled by mutableStateOf(true)

    /** The converter is running, so the picture on the panel is always side by side. */
    internal var converting by mutableStateOf(false)

    /** A line shown over the top of the picture for a few seconds. */
    internal var message by mutableStateOf<String?>(null)
        private set

    internal var messageCount by mutableIntStateOf(0)
        private set

    /** A line shown over the top of the picture until it is taken away. */
    internal var status by mutableStateOf<String?>(null)
        private set

    /** Small text above the picture, such as the figures of a stream. */
    internal var info by mutableStateOf<String?>(null)
        private set

    internal var barMode by mutableIntStateOf(BAR_NONE)
        private set

    internal var barLeading by mutableStateOf<List<PicoButton>>(emptyList())
        private set

    internal var barTrailing by mutableStateOf<List<PicoButton>>(emptyList())
        private set

    internal var barShown by mutableStateOf(true)

    /** Bumped whenever the bar is used, so that it does not leave under the viewer's hand. */
    internal var barUses by mutableIntStateOf(0)

    /** Keeps the bar from hiding, for a paused picture. */
    internal var barHeld by mutableStateOf(false)
        private set

    internal var positionMs by mutableLongStateOf(0L)
        private set

    internal var durationMs by mutableLongStateOf(0L)
        private set

    internal var timeText by mutableStateOf<String?>(null)
        private set

    internal var seekListener: SeekListener? = null
        private set

    internal var panel by mutableStateOf<PicoPanel?>(null)
        private set

    /** The view inside the screen window that the on-screen keyboard types into. */
    internal var keyboardView = WeakReference<View>(null)

    /** Bumped to make the window rebuild its texture and hand out a new surface. */
    internal var generation by mutableIntStateOf(0)
        private set

    private var detached = false

    /** Which eye layout the frames have. Ignored while the converter is running. */
    fun setLayout(layout: Int) = PicoStereo.runOnMain { this.layout = layout }

    /** Turns the split between the eyes on or off without touching the surface. */
    fun setStereoEnabled(enabled: Boolean) = PicoStereo.runOnMain { stereoEnabled = enabled }

    /** Shows a line over the top of the picture for a few seconds. */
    fun showMessage(text: String) =
        PicoStereo.runOnMain {
            message = text
            messageCount++
        }

    internal fun clearMessage() {
        message = null
    }

    /** Shows a line over the top of the picture until it is changed or cleared with null. */
    fun showStatus(text: String?) = PicoStereo.runOnMain { status = text }

    /** Keeps a small text above the picture, out of its way. Null takes it away. */
    fun showInfo(text: String?) = PicoStereo.runOnMain { info = text }

    /**
     * What the bar under the picture holds: buttons, the timeline if [setTimeline] was called,
     * then more buttons. Calling it again with new buttons does not bring a hidden bar back.
     *
     * @param mode [BAR_NONE], [BAR_AUTO_HIDE] or [BAR_HANDLE]
     */
    fun setBar(mode: Int, leading: List<PicoButton>, trailing: List<PicoButton>) =
        PicoStereo.runOnMain {
            if (barMode != mode) barShown = mode == BAR_AUTO_HIDE
            barMode = mode
            barLeading = leading
            barTrailing = trailing
        }

    /** Keeps the bar in view for as long as [held] is true. */
    fun holdBar(held: Boolean) =
        PicoStereo.runOnMain {
            if (barHeld == held) return@runOnMain
            barHeld = held
            if (held) barShown = true else barUses++
        }

    /** Shows or hides the bar. */
    fun toggleBar() =
        PicoStereo.runOnMain {
            barShown = !barShown
            barUses++
        }

    /** The timeline in the bar. [seek] null makes it one that cannot be dragged. */
    fun setTimeline(positionMs: Long, durationMs: Long, seek: SeekListener?) =
        PicoStereo.runOnMain {
            this.positionMs = positionMs
            this.durationMs = durationMs
            seekListener = seek
        }

    /** A short text in the place of the timeline, such as "3 / 20". Null for none. */
    fun showTimeText(text: String?) = PicoStereo.runOnMain { timeText = text }

    /**
     * Opens the panel beside the picture, or replaces what it shows.
     *
     * @param onBack leads back to the page before; null on a first page
     */
    fun showPanel(title: String, rows: List<PicoRow>, onBack: Runnable?) =
        PicoStereo.runOnMain {
            panel = PicoPanel(title, rows, onBack)
            barUses++
        }

    fun closePanel() =
        PicoStereo.runOnMain {
            panel = null
            barUses++
        }

    val isPanelOpen: Boolean
        get() = panel != null

    /** Shows the on-screen keyboard over the screen window, or puts it away. Main thread. */
    fun toggleKeyboard() {
        val view = keyboardView.get() ?: return
        val input = view.context.getSystemService(InputMethodManager::class.java) ?: return
        if (view.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true) {
            input.hideSoftInputFromWindow(view.windowToken, 0)
        } else {
            view.requestFocus()
            input.showSoftInput(view, 0)
        }
    }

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
            // ones no longer applies.
            layout = config.layout
            stereoEnabled = true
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

    internal fun dispatchText(text: CharSequence): Boolean =
        !detached && runCatching { listener.onText(text) }.getOrDefault(false)

    internal fun dispatchDeleteText(before: Int): Boolean =
        !detached && runCatching { listener.onDeleteText(before) }.getOrDefault(false)
}
