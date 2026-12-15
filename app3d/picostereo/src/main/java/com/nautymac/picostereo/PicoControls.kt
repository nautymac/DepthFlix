package com.nautymac.picostereo

/**
 * A button on the bar under the picture.
 *
 * @param icon a drawable; see [PicoIcons] for the ones that come with this module
 * @param label what it does. Always read out; drawn next to the icon only if [showLabel]
 * @param selected drawn as switched on
 */
class PicoButton
@JvmOverloads
constructor(
    @JvmField val icon: Int,
    @JvmField val label: String,
    @JvmField val showLabel: Boolean,
    @JvmField val onClick: Runnable,
    @JvmField val selected: Boolean = false,
)

/** One line of the panel beside the picture. */
class PicoRow
private constructor(
    internal val kind: Int,
    internal val label: String,
    internal val value: String,
    internal val on: Boolean,
    internal val first: Runnable?,
    internal val second: Runnable?,
) {
    companion object {
        internal const val HEADER = 0
        internal const val ACTION = 1
        internal const val OPTION = 2
        internal const val TOGGLE = 3
        internal const val STEPPER = 4
        internal const val TEXT = 5

        /** A heading over the lines that follow. */
        @JvmStatic fun header(label: String) = PicoRow(HEADER, label, "", false, null, null)

        /** Plain text, for a question or an explanation. */
        @JvmStatic fun text(text: String) = PicoRow(TEXT, text, "", false, null, null)

        /** Does something, or leads to another page. [value] is shown under the label. */
        @JvmStatic
        fun action(label: String, value: String, onClick: Runnable) =
            PicoRow(ACTION, label, value, false, onClick, null)

        /** One of several choices. */
        @JvmStatic
        fun option(label: String, selected: Boolean, onClick: Runnable) =
            PicoRow(OPTION, label, "", selected, onClick, null)

        /** On or off. [onClick] flips it. */
        @JvmStatic
        fun toggle(label: String, on: Boolean, onClick: Runnable) =
            PicoRow(TOGGLE, label, "", on, onClick, null)

        /**
         * A value with a button on each side. A pinch is far easier to aim at two buttons than
         * at a thin slider, and each press is one step that can be judged by eye.
         */
        @JvmStatic
        fun stepper(label: String, value: String, onLess: Runnable, onMore: Runnable) =
            PicoRow(STEPPER, label, value, false, onLess, onMore)
    }
}

/** What the panel beside the picture is showing. */
internal class PicoPanel(val title: String, val rows: List<PicoRow>, val onBack: Runnable?)

/** The icons that come with this module (Material icons, Apache 2.0, and two of our own). */
object PicoIcons {
    @JvmField val BACK = R.drawable.picostereo_back
    @JvmField val CLOSE = R.drawable.picostereo_close
    @JvmField val MENU = R.drawable.picostereo_menu
    @JvmField val LIST = R.drawable.picostereo_list
    @JvmField val PLAY = R.drawable.picostereo_play
    @JvmField val PAUSE = R.drawable.picostereo_pause
    @JvmField val REWIND = R.drawable.picostereo_rewind
    @JvmField val FORWARD = R.drawable.picostereo_forward
    @JvmField val PREVIOUS = R.drawable.picostereo_previous
    @JvmField val NEXT = R.drawable.picostereo_next
    @JvmField val SETTINGS = R.drawable.picostereo_settings
    @JvmField val STEREO = R.drawable.picostereo_stereo
    @JvmField val SUBTITLES = R.drawable.picostereo_subtitles
    @JvmField val KEYBOARD = R.drawable.picostereo_keyboard
    @JvmField val RIGHT_CLICK = R.drawable.picostereo_right_click
}
