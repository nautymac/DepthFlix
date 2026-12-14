package com.nautymac.picostereo

import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import com.pico.spatial.ui.platform.stub.SpatialStubActivity

/**
 * The activity behind the stereo screen window.
 *
 * Looking at the screen gives this window the focus, so keys and gamepad input arrive here
 * rather than at the app's own window. They are passed straight on to whoever owns the screen.
 */
class PicoScreenActivity : SpatialStubActivity() {

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (ScreenHub.current?.dispatchKey(event) == true) return true
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (ScreenHub.current?.dispatchMotion(event) == true) return true
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onDestroy() {
        if (isFinishing) {
            // Tell the owner before the window's content is torn down, so it can stop drawing
            // while the surface is still there.
            ScreenHub.current?.let { screen ->
                Log.i(PicoStereo.TAG, "stereo screen closed by the viewer")
                ScreenHub.current = null
                screen.detach(notify = true)
            }
        }
        super.onDestroy()
    }
}
