package com.nautymac.picostereo

import android.content.Context
import android.text.InputType
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.pico.spatial.ui.design.ListItem
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Slider
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.geometry.DpOffset3D
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D
import com.pico.spatial.ui.foundation.geometry.Rotation3D
import com.pico.spatial.ui.foundation.geometry.RotationAxis3D
import com.pico.spatial.ui.foundation.window.Augment
import com.pico.spatial.ui.foundation.window.AugmentContentAlignment
import kotlinx.coroutines.delay
import java.util.Locale

private const val BAR_HIDE_MS = 8_000L
private const val MESSAGE_MS = 4_000L

/** How far the panel is turned towards the viewer, who sits in front of the picture. */
private const val PANEL_TURN_DEGREES = -8f

/**
 * Everything the viewer uses while watching, hung around the edges of the picture: the bar
 * under it, the panel beside it, and short messages over its top edge.
 *
 * None of it is inside the window. The picture is a panel of its own floating just in front of
 * the window, so anything drawn in the window would be behind the picture.
 */
@Composable
internal fun ScreenControls(screen: PicoScreen) {
    val panel = screen.panel
    LaunchedEffect(screen.barShown, screen.barUses, screen.barHeld, panel, screen.barMode) {
        if (screen.barShown && !screen.barHeld && panel == null) {
            delay(BAR_HIDE_MS)
            screen.barShown = false
        }
    }
    when {
        screen.barMode == PicoScreen.BAR_NONE -> Unit
        screen.barShown || panel != null -> Bar(screen)
        screen.barMode == PicoScreen.BAR_HANDLE -> Handle(screen)
    }
    if (panel != null) SidePanel(screen, panel)
    Messages(screen)
    screen.info?.let { Info(it) }
}

@Composable
private fun UnderPicture(content: @Composable RowScope.() -> Unit) {
    Augment(
        anchor = NormalizedPoint3D.BottomFront,
        alignment = AugmentContentAlignment.TopCenter,
        offset = DpOffset3D(0.dp, 20.dp, 0.dp),
        cornerRadius = 36.dp,
        // Pinches still land. The focus stays with the screen window, which is where keys, a
        // gamepad and the on-screen keyboard are passed on from.
        focusable = false,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/** What is left of a folded bar. It stays in sight: nothing else can bring the bar back. */
@Composable
private fun Handle(screen: PicoScreen) {
    UnderPicture {
        BarButton(
            PicoButton(PicoIcons.MENU, stringResource(R.string.picostereo_menu), true, { screen.toggleBar() })
        )
    }
}

@Composable
private fun Bar(screen: PicoScreen) {
    UnderPicture {
        screen.barLeading.forEach { BarButton(it) { screen.barUses++ } }
        val text = screen.timeText
        if (screen.durationMs > 0) {
            Timeline(screen)
        } else if (text != null) {
            Text(
                text = text,
                style = PicoTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        screen.barTrailing.forEach { BarButton(it) { screen.barUses++ } }
    }
}

@Composable
private fun BarButton(button: PicoButton, used: () -> Unit = {}) {
    val foreground =
        if (button.selected) PicoTheme.colorScheme.labelPrimaryLight else PicoTheme.colorScheme.labelPrimary
    val background = if (button.selected) PicoTheme.colorScheme.interaction else Color.Transparent
    val click = {
        used()
        button.onClick.run()
    }
    if (button.showLabel) {
        Button(
            onClick = click,
            size = ButtonDefaults.Regular,
            colors = ButtonDefaults.buttonColors(containerColor = background, contentColor = foreground),
            leadingIcon = {
                Icon(painterResource(button.icon), contentDescription = null, modifier = Modifier.size(24.dp))
            },
        ) {
            Text(button.label)
        }
    } else {
        IconButton(
            onClick = click,
            size = IconButtonDefaults.Regular,
            colors =
                IconButtonDefaults.iconButtonColors(containerColor = background, contentColor = foreground),
        ) {
            Icon(painterResource(button.icon), contentDescription = button.label, modifier = Modifier.size(28.dp))
        }
    }
}

@Composable
private fun Timeline(screen: PicoScreen) {
    // While it is dragged the slider follows the hand, not the playback.
    var dragged by remember { mutableStateOf<Float?>(null) }
    val duration = screen.durationMs.toFloat()
    val shown = (dragged ?: screen.positionMs.toFloat()).coerceIn(0f, duration)
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 8.dp),
    ) {
        Text(
            text = clock(shown.toLong()),
            style = PicoTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = 64.dp),
        )
        Slider(
            value = shown,
            onValueChange = {
                dragged = it
                screen.barUses++
            },
            onValueChangeFinished = {
                dragged?.let { screen.seekListener?.onSeek(it.toLong()) }
                dragged = null
            },
            enabled = screen.seekListener != null,
            valueRange = 0f..duration,
            modifier = Modifier.width(420.dp),
        )
        Text(
            text = clock(screen.durationMs),
            style = PicoTheme.typography.bodyMedium,
            modifier = Modifier.widthIn(min = 64.dp),
        )
    }
}

private fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60)
    else String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
}

/**
 * The panel stands in front of the picture's right edge, partly over it. Fully beside the
 * picture it would be out of sight: the picture already fills most of what one sees without
 * turning the head. What is left uncovered is enough to judge a change to the 3D by.
 */
@Composable
private fun SidePanel(screen: PicoScreen, panel: PicoPanel) {
    Augment(
        anchor = NormalizedPoint3D.RightFront,
        alignment = AugmentContentAlignment.CenterRight,
        // Far enough forward that its turned-back left edge still clears the picture.
        offset = DpOffset3D(70.dp, 0.dp, 100.dp),
        rotation3D = Rotation3D(PANEL_TURN_DEGREES, RotationAxis3D(0f, 1f, 0f), NormalizedPoint3D.Center),
        cornerRadius = 28.dp,
        focusable = false,
    ) {
        Column(modifier = Modifier.width(400.dp).padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                panel.onBack?.let { back ->
                    BarButton(PicoButton(PicoIcons.BACK, stringResource(R.string.picostereo_back), false, back))
                }
                Text(
                    text = panel.title,
                    style = PicoTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                BarButton(
                    PicoButton(PicoIcons.CLOSE, stringResource(R.string.picostereo_close), false, {
                        screen.closePanel()
                    })
                )
            }
            // A new page starts at its top; the same page keeps its place when a value changes.
            key(panel.title) {
                Column(
                    modifier =
                        Modifier.fillMaxWidth()
                            .heightIn(max = 600.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    panel.rows.forEach { PanelRow(it) }
                }
            }
        }
    }
}

@Composable
private fun PanelRow(row: PicoRow) {
    when (row.kind) {
        PicoRow.HEADER ->
            Text(
                text = row.label,
                style = PicoTheme.typography.labelLarge,
                color = PicoTheme.colorScheme.labelSecondary,
                modifier = Modifier.padding(start = 16.dp, top = 12.dp),
            )
        PicoRow.TEXT ->
            Text(
                text = row.label,
                style = PicoTheme.typography.bodyMediumMultiline,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        PicoRow.STEPPER -> Stepper(row)
        else ->
            ListItem(
                modifier = Modifier.fillMaxWidth().clickable { row.first?.run() },
                headlineContent = { Text(row.label) },
                supportingContent = if (row.value.isEmpty()) null else ({ Text(row.value) }),
                trailingContent = {
                    when {
                        // The whole line is the target, so the switch only shows the state.
                        row.kind == PicoRow.TOGGLE ->
                            Switch(checked = row.on, onCheckedChange = { row.first?.run() })
                        row.kind == PicoRow.OPTION && row.on ->
                            Icon(
                                painterResource(R.drawable.picostereo_check),
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                            )
                    }
                },
            )
    }
}

@Composable
private fun Stepper(row: PicoRow) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(row.label, style = PicoTheme.typography.bodyMedium)
            Text(
                text = row.value,
                style = PicoTheme.typography.bodyMedium,
                color = PicoTheme.colorScheme.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        StepButton(R.drawable.picostereo_less, stringResource(R.string.picostereo_less), row.first)
        StepButton(R.drawable.picostereo_more, stringResource(R.string.picostereo_more), row.second)
    }
}

@Composable
private fun StepButton(icon: Int, label: String, action: Runnable?) {
    IconButton(onClick = { action?.run() }, size = IconButtonDefaults.Regular) {
        Icon(painterResource(icon), contentDescription = label, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun Messages(screen: PicoScreen) {
    val message = screen.message
    LaunchedEffect(screen.messageCount) {
        if (screen.message != null) {
            delay(MESSAGE_MS)
            screen.clearMessage()
        }
    }
    val text = message ?: screen.status ?: return
    // Over the top of the picture: subtitles and a PC's taskbar are at the bottom. The depth
    // brings it clear of the picture, which itself floats a little in front of the window.
    Augment(
        anchor = NormalizedPoint3D.TopFront,
        alignment = AugmentContentAlignment.TopCenter,
        offset = DpOffset3D(0.dp, 24.dp, 60.dp),
        cornerRadius = 24.dp,
        focusable = false,
    ) {
        Text(
            text = text,
            style = PicoTheme.typography.bodyMediumMultiline,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 720.dp).padding(horizontal = 24.dp, vertical = 14.dp),
        )
    }
}

@Composable
private fun Info(text: String) {
    Augment(
        anchor = NormalizedPoint3D.TopFront,
        alignment = AugmentContentAlignment.BottomCenter,
        offset = DpOffset3D(0.dp, (-12).dp, 0.dp),
        cornerRadius = 16.dp,
        focusable = false,
    ) {
        Text(
            text = text,
            style = PicoTheme.typography.bodySmall,
            modifier = Modifier.widthIn(max = 1000.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/** An invisible view in the screen window for the on-screen keyboard to type into. */
@Composable
internal fun KeyboardTarget(screen: PicoScreen) {
    AndroidView(
        factory = { context -> KeyboardView(context, screen) },
        modifier = Modifier.size(1.dp),
    )
}

private class KeyboardView(context: Context, private val screen: PicoScreen) : View(context) {
    init {
        isFocusable = true
        isFocusableInTouchMode = true
        screen.keyboardView = java.lang.ref.WeakReference(this)
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int) =
                screen.dispatchText(text) || super.commitText(text, newCursorPosition)

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
                screen.dispatchDeleteText(beforeLength) ||
                    super.deleteSurroundingText(beforeLength, afterLength)
        }
    }
}
