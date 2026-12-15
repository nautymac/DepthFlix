package com.nautymac.picostereo

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A self-test for the stereo screen that needs no PC and no video file.
 *
 * It draws a moving test picture into the screen's surface, either as a pair (the left eye
 * should see only "L" on red, the right eye only "R" on blue) or as a flat picture handed to
 * the headset's own 2D-to-3D converter. It can also save a few seconds of the picture as a
 * video file, for checking a player end to end.
 *
 * Started from the app, or with
 * adb shell am start -n <package>/com.nautymac.picostereo.PicoStereoTestActivity --es mode sbs
 * (mode: sbs, tb, mono, convert; or --es make sbs / --es make mono to write a clip).
 */
class PicoStereoTestActivity : Activity() {

    private var screen: PicoScreen? = null
    private var painter: HandlerThread? = null
    private var status: TextView? = null
    @Volatile private var drawing = false

    // For the controls (--es bar handle: the bar a PC stream has).
    private var handleBar = false
    private var playing = true
    private var depth = 3
    private var swapped = false

    // Where the viewer last pinched on the picture, as fractions of it; negative when nowhere.
    @Volatile private var pinchX = -1f
    @Volatile private var pinchY = -1f
    @Volatile private var pinching = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.BLACK)
                setPadding(48, 48, 48, 48)
            }
        status =
            TextView(this).apply {
                setTextColor(Color.WHITE)
                textSize = 18f
                gravity = Gravity.CENTER
                setText(R.string.picostereo_test_intro)
            }
        column.addView(status)
        for ((mode, label) in MODES) {
            column.addView(button(label) { start(mode) })
        }
        column.addView(button(R.string.picostereo_test_make_sbs) { makeClip("sbs") })
        column.addView(button(R.string.picostereo_test_make_mono) { makeClip("mono") })
        column.addView(button(R.string.picostereo_test_close) { finish() })
        setContentView(column)
        handleBar = intent.getStringExtra("bar") == "handle"
        intent.getStringExtra("mode")?.let { start(it) }
        intent.getStringExtra("make")?.let { makeClip(it) }
    }

    private fun button(label: Int, action: () -> Unit) =
        Button(this).apply {
            setText(label)
            setOnClickListener { action() }
        }

    private fun start(mode: String) {
        stop()
        val convert = mode == "convert"
        val layout =
            when (mode) {
                "sbs" -> PicoScreen.LAYOUT_SBS
                "tb" -> PicoScreen.LAYOUT_TB
                else -> PicoScreen.LAYOUT_MONO
            }
        val config =
            PicoScreen.Config(
                PicoTestClip.WIDTH,
                PicoTestClip.HEIGHT,
                PicoTestClip.WIDTH.toFloat() / PicoTestClip.HEIGHT,
                layout,
                convert,
                true,
                PicoTestClip.RATE.toFloat(),
            )
        Log.i(PicoStereo.TAG, "self-test: $mode")
        status?.text = getString(R.string.picostereo_test_running, mode)
        screen =
            PicoStereo.open(
                this,
                config,
                object : PicoScreen.Listener {
                    override fun onSurfaceReady(surface: Surface, width: Int, height: Int) {
                        paint(surface, width, height, layout)
                    }

                    override fun onSurfaceLost() {
                        stopPainting()
                    }

                    override fun onScreenClosed() {
                        stopPainting()
                        screen = null
                        status?.setText(R.string.picostereo_test_intro)
                    }

                    override fun onConverterFailed(reason: String): Boolean {
                        Log.w(PicoStereo.TAG, "self-test: converter failed: $reason")
                        runOnUiThread {
                            status?.text = getString(R.string.picostereo_test_no_converter, reason)
                        }
                        return true
                    }

                    override fun onTouch(action: Int, x: Float, y: Float): Boolean {
                        pinchX = x
                        pinchY = y
                        pinching = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE
                        if (action == MotionEvent.ACTION_UP && !handleBar) screen?.toggleBar()
                        if (action != MotionEvent.ACTION_MOVE) {
                            Log.i(PicoStereo.TAG, "self-test: pinch action=$action at %.3f, %.3f".format(x, y))
                        }
                        return true
                    }

                    override fun onKeyEvent(event: KeyEvent) = false

                    override fun onMotionEvent(event: MotionEvent) = false

                    override fun onText(text: CharSequence): Boolean {
                        Log.i(PicoStereo.TAG, "self-test: typed \"$text\"")
                        screen?.showMessage(text.toString())
                        return true
                    }

                    override fun onDeleteText(before: Int) = true
                },
            )
        showControls()
    }

    /** Every kind of control the screen has, with nothing real behind it. */
    private fun showControls() {
        val screen = screen ?: return
        val play =
            PicoButton(
                if (playing) PicoIcons.PAUSE else PicoIcons.PLAY,
                "Play",
                false,
                {
                    playing = !playing
                    screen.holdBar(!playing)
                    showControls()
                },
            )
        val keyboard = PicoButton(PicoIcons.KEYBOARD, "Keyboard", handleBar, { screen.toggleKeyboard() })
        val settings = PicoButton(PicoIcons.SETTINGS, "Settings", true, { showPanel() })
        screen.setBar(
            if (handleBar) PicoScreen.BAR_HANDLE else PicoScreen.BAR_AUTO_HIDE,
            listOf(PicoButton(PicoIcons.BACK, "Back", true, { finish() }), play),
            listOf(keyboard, settings),
        )
        if (!handleBar) {
            screen.setTimeline(754_000, 4_800_000) { screen.setTimeline(it, 4_800_000, null) }
        }
    }

    private fun showPanel() {
        val screen = screen ?: return
        screen.showPanel(
            "Settings",
            listOf(
                PicoRow.header("3D"),
                PicoRow.action("Source", "Side by side", {
                    screen.showPanel(
                        "Source",
                        listOf("2D", "Side by side", "Top and bottom").map {
                            PicoRow.option(it, it == "Side by side", { showPanel() })
                        },
                        { showPanel() },
                    )
                }),
                PicoRow.stepper("Depth", depth.toString(), { depth--; showPanel() }, { depth++; showPanel() }),
                PicoRow.toggle("Swap eyes", swapped, { swapped = !swapped; showPanel() }),
                PicoRow.text("A line of text that explains something and needs two lines to do it."),
            ),
            null,
        )
    }

    /** Draws the test picture on a thread of its own until told to stop. */
    private fun paint(surface: Surface, width: Int, height: Int, layout: Int) {
        stopPainting()
        val thread = HandlerThread("pico-test-paint").apply { start() }
        painter = thread
        drawing = true
        val handler = Handler(thread.looper)
        var frame = 0
        val period = 1000L / PicoTestClip.RATE
        handler.post(
            object : Runnable {
                override fun run() {
                    if (!drawing || !surface.isValid) return
                    try {
                        val canvas = surface.lockHardwareCanvas()
                        try {
                            PicoTestClip.draw(canvas, width, height, layout, frame, tinted = true)
                            PicoTestClip.mark(canvas, width, height, layout, pinchX, pinchY, pinching)
                        } finally {
                            surface.unlockCanvasAndPost(canvas)
                        }
                        frame++
                        if (frame == 1 || frame % 300 == 0) {
                            Log.i(PicoStereo.TAG, "self-test: $frame frames drawn")
                        }
                    } catch (e: Throwable) {
                        Log.w(PicoStereo.TAG, "self-test: drawing stopped", e)
                        drawing = false
                        return
                    }
                    handler.postDelayed(this, period)
                }
            }
        )
    }

    /** Saves a few seconds of the test picture as Movies/PicoStereoTest/pico-test_*.mp4. */
    private fun makeClip(kind: String) {
        val sbs = kind == "sbs"
        // The "_sbs" in the name is the tag players look for to recognise a side-by-side film.
        val name = if (sbs) "pico-test_sbs.mp4" else "pico-test-2d.mp4"
        val layout = if (sbs) PicoScreen.LAYOUT_SBS else PicoScreen.LAYOUT_MONO
        status?.text = getString(R.string.picostereo_test_making, name)
        Thread(
                {
                    val result =
                        runCatching { PicoTestClip.record(applicationContext, name, layout, CLIP_SECONDS) }
                    result.exceptionOrNull()?.let { Log.w(PicoStereo.TAG, "self-test: clip failed", it) }
                    runOnUiThread {
                        status?.text =
                            if (result.isSuccess) getString(R.string.picostereo_test_made, name)
                            else getString(R.string.picostereo_test_make_failed, result.exceptionOrNull().toString())
                    }
                },
                "pico-test-clip",
            )
            .start()
    }

    private fun stopPainting() {
        drawing = false
        painter?.quitSafely()
        painter = null
    }

    private fun stop() {
        stopPainting()
        screen?.close()
        screen = null
    }

    override fun onDestroy() {
        stop()
        super.onDestroy()
    }

    private companion object {
        const val CLIP_SECONDS = 6

        val MODES =
            listOf(
                "sbs" to R.string.picostereo_test_sbs,
                "tb" to R.string.picostereo_test_tb,
                "mono" to R.string.picostereo_test_mono,
                "convert" to R.string.picostereo_test_convert,
            )
    }
}
