package com.nautymac.picostereo

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.VideoComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.SurfaceRenderTexture
import com.pico.spatial.core.ecs.resource.VideoMaterial
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.SegmentControl
import com.pico.spatial.ui.design.SegmentControlDefaults
import com.pico.spatial.ui.design.SegmentItem
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.containerCornerRadius
import com.pico.spatial.ui.design.itemContentPadding
import com.pico.spatial.ui.design.textStyle
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter

private const val FRONT_OFFSET_METERS = 0.02f

/** How long a released surface is kept alive so a decoder that is still stopping does not hit it. */
private const val RELEASE_DELAY_MS = 400L

private fun dimensionMode(screen: PicoScreen): VideoDimensionMode =
    when {
        screen.converting -> VideoDimensionMode.SIDE_BY_SIDE
        !screen.stereoEnabled -> VideoDimensionMode.MONO
        screen.layout == PicoScreen.LAYOUT_SBS -> VideoDimensionMode.SIDE_BY_SIDE
        screen.layout == PicoScreen.LAYOUT_TB -> VideoDimensionMode.TOP_AND_DOWN
        else -> VideoDimensionMode.MONO
    }

/** The whole content of the screen window: the picture, and one row of controls under it. */
@Composable
internal fun ScreenRoot() {
    val screen = ScreenHub.current
    PicoTheme {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth().picturePointer(screen)) {
                // Black surround for pictures that are not the window's shape; the panel floats
                // just in front of it.
                Box(modifier = Modifier.fillMaxSize().background(Color.Black))
                if (screen != null) {
                    key(screen, screen.generation) { StereoPanel(screen, Modifier.fillMaxSize()) }
                }
            }
            ScreenBar(screen)
        }
    }
}

/**
 * Reports pinches on the picture to the screen's owner, as fractions of the picture.
 *
 * PICO OS turns "look at a spot and pinch" (or a controller ray and its trigger) into an
 * ordinary pointer on the window, so this is plain pointer handling. Events are read on the
 * way down to the children, because the panel's view sits on top of this area.
 */
private fun Modifier.picturePointer(screen: PicoScreen?): Modifier {
    if (screen == null) return this
    return pointerInput(screen, screen.generation) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val aspect = if (screen.config.displayAspect > 0f) screen.config.displayAspect else 16f / 9f
            // The picture is the largest rectangle of its shape that fits, centred.
            val pictureWidth = minOf(size.width.toFloat(), size.height * aspect)
            val pictureHeight = pictureWidth / aspect
            val left = (size.width - pictureWidth) / 2f
            val top = (size.height - pictureHeight) / 2f
            fun fractionX(x: Float) = ((x - left) / pictureWidth).coerceIn(0f, 1f)
            fun fractionY(y: Float) = ((y - top) / pictureHeight).coerceIn(0f, 1f)

            val start = down.position
            val inside =
                start.x in left..(left + pictureWidth) && start.y in top..(top + pictureHeight)
            if (!inside) return@awaitEachGesture
            screen.dispatchTouch(MotionEvent.ACTION_DOWN, fractionX(start.x), fractionY(start.y))
            var last = start
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null) {
                    screen.dispatchTouch(MotionEvent.ACTION_CANCEL, fractionX(last.x), fractionY(last.y))
                    break
                }
                last = change.position
                if (!change.pressed) {
                    screen.dispatchTouch(MotionEvent.ACTION_UP, fractionX(last.x), fractionY(last.y))
                    break
                }
                screen.dispatchTouch(MotionEvent.ACTION_MOVE, fractionX(last.x), fractionY(last.y))
            }
        }
    }
}

@Composable
private fun ScreenBar(screen: PicoScreen?) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val note = screen?.note
        val text =
            when {
                screen == null -> stringResource(R.string.picostereo_idle)
                note != null -> note
                screen.converting -> stringResource(R.string.picostereo_converting)
                else -> ""
            }
        Text(
            text = text,
            style = PicoTheme.typography.bodyMedium,
            color = PicoTheme.colorScheme.labelSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        // While the converter runs the picture is always a side-by-side pair, so there is
        // nothing to choose.
        if (screen != null && !screen.converting) {
            val size = SegmentControlDefaults.Regular
            SegmentControl(
                modifier = Modifier.width(420.dp).height(size.height),
                cornerRadius = size.containerCornerRadius(),
            ) {
                LAYOUT_CHOICES.forEach { (layout, label) ->
                    SegmentItem(
                        selected = screen.stereoEnabled && screen.layout == layout ||
                            !screen.stereoEnabled && layout == PicoScreen.LAYOUT_MONO,
                        onClick = {
                            screen.layout = layout
                            screen.stereoEnabled = true
                        },
                        title = { Text(stringResource(label)) },
                        contentPadding = size.itemContentPadding(),
                        textStyle = size.textStyle(),
                    )
                }
            }
        }
    }
}

private val LAYOUT_CHOICES =
    listOf(
        PicoScreen.LAYOUT_MONO to R.string.picostereo_layout_mono,
        PicoScreen.LAYOUT_SBS to R.string.picostereo_layout_sbs,
        PicoScreen.LAYOUT_TB to R.string.picostereo_layout_tb,
    )

/**
 * Everything one picture owns: the texture the app draws into, the panel that shows it, and the
 * converter when flat frames are to become pairs. Built once per [PicoScreen.generation].
 */
private class ScreenPipeline(private val context: Context, private val screen: PicoScreen) {
    private val config = screen.config
    val entity = Entity()
    private val transform = TransformComponent()
    private val material =
        VideoMaterial(
            BlendingMode.OPAQUE,
            VideoDimensionMode.MONO,
            MaterialCullingMode.BACK,
            Color4.BLACK,
        )
    private var texture: SurfaceRenderTexture? = null
    private var panelSurface: Surface? = null
    private var converter: PicoConverter? = null
    private var widthMeters = 1.0f
    private var planeZ = 0.0f
    private var started = false

    init {
        val aspect = if (config.displayAspect > 0f) config.displayAspect else 16f / 9f
        entity.components[TransformComponent::class.java] = transform
        entity.components[VideoComponent::class.java] =
            VideoComponent(MeshResource.createPlane(1.0f, 1.0f / aspect, 0.0f), material)
    }

    /** Makes the texture and hands the app its surface. */
    fun start() {
        if (started) return
        started = true
        var input: Surface? = null
        if (config.convert2d) {
            // The converter writes both eyes side by side, so its texture is twice as wide.
            val out = createTexture(config.frameWidth * 2, config.frameHeight)
            if (out != null) {
                val candidate = PicoConverter(context)
                try {
                    input =
                        candidate.start(
                            out,
                            config.frameWidth,
                            config.frameHeight,
                            config.glProducer,
                            config.frameRate,
                        )
                    candidate.onStall = { PicoStereo.runOnMain(::converterStalled) }
                    converter = candidate
                    screen.converting = true
                } catch (e: ConverterUnavailable) {
                    Log.w(PicoStereo.TAG, "2D-to-3D conversion unavailable: ${e.message}", e.cause)
                    screen.note = context.getString(R.string.picostereo_converter_unavailable)
                    screen.converterFailed(e.message ?: "unavailable")
                    releaseTexture(immediately = true)
                }
            }
        }
        if (input == null) {
            screen.converting = false
            input = createTexture(config.frameWidth, config.frameHeight)
        }
        applyMode()
        if (input == null) {
            screen.note = context.getString(R.string.picostereo_no_texture)
            return
        }
        Log.i(PicoStereo.TAG, "surface ready: ${config.frameWidth}x${config.frameHeight}" +
            " converting=${screen.converting}")
        screen.deliverSurface(input, config.frameWidth, config.frameHeight)
    }

    private fun createTexture(width: Int, height: Int): Surface? {
        val created = SurfaceRenderTexture(width, height, 3)
        created.toGlobal()
        material.bindSurfaceRenderTexture(created)
        texture = created
        val surface = if (created.valid) created.acquireSurface() else null
        panelSurface = surface
        if (surface == null) Log.w(PicoStereo.TAG, "no surface from a ${width}x$height texture")
        return surface
    }

    private fun converterStalled() {
        if (!started || converter == null) return
        screen.note = context.getString(R.string.picostereo_converter_stalled)
        if (screen.converterFailed("stalled")) {
            screen.reconfigure(config.withConvert2d(false))
        }
    }

    fun applyMode() {
        runCatching { material.setDimensionMode(dimensionMode(screen)) }
            .onFailure { Log.w(PicoStereo.TAG, "setDimensionMode", it) }
    }

    fun setWidth(meters: Float) {
        widthMeters = meters
        applyTransform()
    }

    /**
     * Puts the panel just in front of the window's own surface. A SpatialView places its content
     * in the middle of the window's depth, which would float the panel well in front of it.
     */
    fun placeOnWindowSurface() {
        planeZ = 0.0f
        applyTransform()
        val global = entity.convertPositionTo(Vector3.ZERO, null)
        planeZ = -global.z + FRONT_OFFSET_METERS
        applyTransform()
    }

    private fun applyTransform() {
        transform.setPosition(Vector3(0f, 0f, planeZ))
        transform.setScaleVector(Vector3(widthMeters, widthMeters, 1.0f))
    }

    /** Takes the surface back from the app and lets everything go. */
    fun stop() {
        if (!started) return
        started = false
        screen.surfaceLost()
        screen.converting = false
        val stopping = converter
        converter = null
        runCatching { stopping?.stop() }
        runCatching { entity.destroy() }
        releaseTexture(immediately = false)
    }

    private fun releaseTexture(immediately: Boolean) {
        val surface = panelSurface
        val old = texture
        panelSurface = null
        texture = null
        val release = {
            runCatching { surface?.release() }
            runCatching { old?.close() }
            Unit
        }
        if (immediately) release() else Handler(Looper.getMainLooper()).postDelayed(release, RELEASE_DELAY_MS)
    }
}

@Composable
private fun StereoPanel(screen: PicoScreen, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val converter = LocalPhysicalLengthConverter.current
    BoxWithConstraints(modifier = modifier) {
        val aspect = if (screen.config.displayAspect > 0f) screen.config.displayAspect else 16f / 9f
        val areaWidth = converter.dpToLength(maxWidth, LengthUnit.Meters)
        val areaHeight = converter.dpToLength(maxHeight, LengthUnit.Meters)
        // Largest panel of the picture's shape that fits the area.
        val panelWidth = minOf(areaWidth, areaHeight * aspect)

        val pipeline = remember { ScreenPipeline(context, screen) }
        DisposableEffect(pipeline) {
            pipeline.start()
            onDispose { pipeline.stop() }
        }
        LaunchedEffect(pipeline, screen.layout, screen.stereoEnabled, screen.converting) {
            pipeline.applyMode()
        }
        LaunchedEffect(pipeline, panelWidth) { pipeline.setWidth(panelWidth) }

        SpatialView(
            modifier = Modifier.fillMaxSize(),
            initial = { content, _ ->
                content.addEntity(pipeline.entity)
                pipeline.placeOnWindowSurface()
            },
        )
    }
}
