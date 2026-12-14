package com.nautymac.picostereo

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.graphics.ImageFormat
import android.hardware.DataSpace
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import dalvik.system.PathClassLoader
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import org.json.JSONObject

/** Why the headset's converter is not in use; [message] is written for the log. */
internal class ConverterUnavailable(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/**
 * The headset's own 2D-to-3D converter: flat frames in, side-by-side pairs out.
 *
 * PICO ships the converter inside its video player (package com.picoxr.videoplayer), not in the
 * Spatial SDK, and publishes no interface for it. This class loads the player's code into this
 * process as it is installed on the headset and calls the converter by name. Nothing of PICO's
 * is bundled, copied or changed, and the player app itself is never started. A player update
 * that renames anything makes [start] throw [ConverterUnavailable]; callers then show the
 * picture flat.
 *
 * The names and the order of the calls were learned from the open-source project
 * wzp21142/Kazumi-for-pico-space-pro, which uses the same converter. No code was taken from it.
 *
 * It only works on frames the app itself decoded or drew. Protected video never reaches it.
 */
internal class PicoConverter(private val app: Context) {

    private val thread = HandlerThread("pico-2d3d").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Any()

    private var managerType: Class<*>? = null
    private var manager: Any? = null
    private var submit: Method? = null
    private var callback: Any? = null // the converter keeps no strong link to it
    private var reader: ImageReader? = null

    /** Frames the converter still holds; their images stay open until it reports them done. */
    private val inFlight = HashMap<Int, Image>()

    @Volatile private var closed = false
    @Volatile private var lastCompleted = -1
    @Volatile private var lastProgressAt = 0L
    private var submitted = 0
    private var dropped = 0
    private var frameRate = 60f
    private var stallReported = false

    /** Called once, on the converter's thread, when it has stopped finishing frames. */
    var onStall: (() -> Unit)? = null

    /**
     * Starts the converter.
     *
     * @param output receives the pairs, `2 * width` by `height`
     * @param glProducer the frames will be drawn with OpenGL rather than written by a decoder
     * @return the surface the flat frames go into
     */
    fun start(
        output: Surface,
        width: Int,
        height: Int,
        glProducer: Boolean,
        frameRate: Float,
    ): Surface {
        this.frameRate = frameRate.coerceIn(1f, MAX_RATE)
        try {
            val player = playerInfo()
            val loader = playerClasses(player)
            val type = Class.forName(MANAGER, true, loader)
            val instance = type.getField("INSTANCE").get(null)
            managerType = type
            manager = instance

            val initialised =
                type.getMethod("initAlgorithm", Context::class.java)
                    .invoke(instance, playerAssets(player)) as Int
            if (initialised != 0) {
                throw ConverterUnavailable("the converter did not initialise ($initialised)")
            }

            // The "frame done" callback is a two-argument Kotlin function, and it has to be the
            // player's own Function2 type, not this app's.
            val function2 = loader.loadClass("kotlin.jvm.functions.Function2")
            val unit = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null)
            val proxy =
                Proxy.newProxyInstance(loader, arrayOf(function2)) { self, method, args ->
                    when (method.name) {
                        "invoke" -> {
                            (args?.getOrNull(0) as? Number)?.let { frameDone(it.toInt()) }
                            unit
                        }
                        "equals" -> self === args?.getOrNull(0)
                        "hashCode" -> System.identityHashCode(self)
                        else -> "PicoStereo frame callback"
                    }
                }
            callback = proxy
            type.getMethod("setProcessCallback", function2).invoke(instance, proxy)

            submit =
                type.getMethod(
                    "runAlgorithmNoOutput",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    HardwareBuffer::class.java,
                    Float::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                    Float::class.javaPrimitiveType,
                    String::class.java,
                )

            val configured =
                type.getMethod(
                        "configureRenderSurface",
                        Surface::class.java,
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                        Boolean::class.javaPrimitiveType,
                    )
                    .invoke(instance, output, width * 2, height, true) as Int
            if (configured != 0) {
                throw ConverterUnavailable("the converter rejected the output surface ($configured)")
            }
        } catch (e: ConverterUnavailable) {
            stop()
            throw e
        } catch (e: Throwable) {
            stop()
            val cause = (e as? InvocationTargetException)?.targetException ?: e
            throw ConverterUnavailable("the converter could not be started: $cause", cause)
        }

        // The opaque format takes whatever the producer writes: a decoder picks its own layout,
        // and OpenGL writes RGBA or RGBX depending on the EGL config it happens to have. A
        // reader fixed to one of those throws on the first frame of the other.
        val frames =
            ImageReader.newInstance(
                width,
                height,
                ImageFormat.PRIVATE,
                MAX_IMAGES,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
            )
        frames.setOnImageAvailableListener(::frameArrived, handler)
        reader = frames
        Log.i(
            PicoStereo.TAG,
            "2D-to-3D converter running: ${width}x$height in, ${width * 2}x$height out," +
                " ${this.frameRate} fps, ${if (glProducer) "GL" else "decoder"} frames",
        )
        return frames.surface
    }

    private fun frameArrived(source: ImageReader) {
        val image =
            try {
                source.acquireNextImage()
            } catch (e: IllegalStateException) {
                null
            } catch (e: UnsupportedOperationException) {
                // The producer's buffers are of a kind the reader cannot take at all.
                if (!stallReported) {
                    stallReported = true
                    Log.w(PicoStereo.TAG, "converter input rejected the frames", e)
                    onStall?.invoke()
                }
                null
            } ?: return
        if (closed) {
            image.close()
            return
        }
        val now = SystemClock.elapsedRealtime()
        var id = 0
        try {
            synchronized(lock) {
                if (inFlight.size >= MAX_IN_FLIGHT) {
                    // The converter is behind: this frame is skipped rather than queued.
                    dropped++
                    image.close()
                    if (
                        !stallReported &&
                            lastProgressAt != 0L &&
                            now - lastProgressAt > STALL_MS
                    ) {
                        stallReported = true
                        Log.w(PicoStereo.TAG, "converter stalled: nothing finished for ${STALL_MS}ms")
                        onStall?.invoke()
                    }
                    return
                }
                id = ++submitted
                inFlight[id] = image
                if (lastProgressAt == 0L) lastProgressAt = now
            }
            val accepted =
                image.hardwareBuffer.use { buffer ->
                    submit!!.invoke(
                        manager,
                        id,
                        image.width,
                        image.height,
                        buffer,
                        STRENGTH,
                        lastCompleted,
                        id == 1,
                        frameRate,
                        describe(image),
                    ) as Int
                }
            if (accepted < 0) release(id)
        } catch (e: Throwable) {
            if (id == 0) image.close() else release(id)
            if (!stallReported) {
                stallReported = true
                Log.w(PicoStereo.TAG, "converter refused a frame", e)
                onStall?.invoke()
            }
        }
    }

    /** From the converter, on a thread of its own: the pair for frame [id] is on the output. */
    private fun frameDone(id: Int) {
        if (lastCompleted < 0) Log.i(PicoStereo.TAG, "converter delivered its first pair (frame $id)")
        lastCompleted = id
        lastProgressAt = SystemClock.elapsedRealtime()
        release(id)
        if (id % 600 == 0) Log.i(PicoStereo.TAG, "converter: $id pairs done, $dropped frames skipped")
    }

    private fun release(id: Int) {
        val image = synchronized(lock) { inFlight.remove(id) }
        runCatching { image?.close() }
    }

    private fun describe(image: Image): String {
        val crop = image.cropRect
        val data =
            JSONObject()
                .put("display_timestamp", image.timestamp)
                .put("source_frame_rate", frameRate.toDouble())
                .put("transform", 0)
                .put(
                    "crop_rect",
                    JSONObject()
                        .put("left", crop.left)
                        .put("top", crop.top)
                        .put("right", crop.right)
                        .put("bottom", crop.bottom),
                )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val space = image.dataSpace
            if (space != DataSpace.DATASPACE_UNKNOWN) {
                val range =
                    when (DataSpace.getTransfer(space)) {
                        DataSpace.TRANSFER_ST2084 -> "HDR10"
                        DataSpace.TRANSFER_HLG -> "HLG"
                        else -> "SDR"
                    }
                data.put("data_space", space).put("hdr", JSONObject().put("type", range))
            }
        }
        return data.toString()
    }

    /** Stops the converter and lets go of everything. Safe to call more than once. */
    fun stop() {
        if (closed) return
        closed = true
        val type = managerType
        val instance = manager
        if (type != null && instance != null) {
            runCatching { type.getMethod("releaseRenderSurface").invoke(instance) }
                .onFailure { Log.w(PicoStereo.TAG, "releasing the converter's surface", it) }
            runCatching {
                    type.getMethod("stopAlgorithm", Boolean::class.javaPrimitiveType)
                        .invoke(instance, true)
                }
                .onFailure { Log.w(PicoStereo.TAG, "stopping the converter", it) }
        }
        val frames = reader
        reader = null
        handler.post {
            synchronized(lock) {
                inFlight.values.forEach { runCatching { it.close() } }
                inFlight.clear()
            }
            runCatching { frames?.close() }
            thread.quitSafely()
        }
        callback = null
        Log.i(PicoStereo.TAG, "converter stopped: $submitted frames in, $dropped skipped")
    }

    private fun playerInfo(): ApplicationInfo =
        try {
            app.packageManager.getApplicationInfo(PLAYER, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            throw ConverterUnavailable("PICO's video player ($PLAYER) is not on this device", e)
        }

    /** A context that reads assets from the player, where the converter keeps its models. */
    private fun playerAssets(player: ApplicationInfo): Context {
        val assets: AssetManager = app.packageManager.getResourcesForApplication(player).assets
        return object : ContextWrapper(app) {
            override fun getAssets(): AssetManager = assets
        }
    }

    companion object {
        private const val PLAYER = "com.picoxr.videoplayer"
        private const val MANAGER =
            "com.ss.android.spatial.videoplayer.mono2stereo.Mono2StereoManager"

        private const val MAX_IMAGES = 8
        private const val MAX_IN_FLIGHT = 4
        private const val MAX_RATE = 60f
        private const val STALL_MS = 5_000L

        /** Fifth argument of runAlgorithmNoOutput. Its meaning is not published; 2 is what works. */
        private const val STRENGTH = 2f

        // One loader for the life of the process: a native library can be loaded only once.
        private var classes: ClassLoader? = null

        /**
         * The player's classes, with the system's as their only parent, so the player finds its
         * own copies of Kotlin and everything else it was built with before it finds this app's.
         */
        @Synchronized
        private fun playerClasses(player: ApplicationInfo): ClassLoader {
            classes?.let {
                return it
            }
            val code = buildList {
                add(player.sourceDir)
                player.splitSourceDirs?.let(::addAll)
            }
            val libraries =
                listOf(player.nativeLibraryDir, "${player.sourceDir}!/lib/arm64-v8a")
                    .joinToString(File.pathSeparator)
            return PathClassLoader(
                    code.joinToString(File.pathSeparator),
                    libraries,
                    Context::class.java.classLoader,
                )
                .also { classes = it }
        }
    }
}
