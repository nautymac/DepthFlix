package com.nautymac.picostereo

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import android.util.Log

/**
 * The picture the self-test shows, and a way to save a few seconds of it as a video file.
 *
 * The file is for checking the whole path of a real video (file, decoder, screen) on a headset
 * that has nothing else to play. It is written to Movies/PicoStereoTest in the shared storage.
 */
internal object PicoTestClip {
    const val WIDTH = 1920
    const val HEIGHT = 1080
    const val RATE = 30

    private const val LEFT = 0xFF8A1C1C.toInt()
    private const val RIGHT = 0xFF1C2E8A.toInt()
    private const val FLAT = 0xFF1C5A2E.toInt()
    private const val SCENE = 0xFF20262E.toInt()

    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * Draws one frame.
     *
     * @param tinted true paints each eye its own colour, which makes it obvious at a glance
     *   which eye is which. False paints both eyes the same scene with only the depth cues
     *   differing, like a real 3D film: an app that tells 3D from 2D by comparing the two
     *   halves needs that to recognise the picture.
     */
    @Synchronized
    fun draw(canvas: Canvas, width: Int, height: Int, layout: Int, frame: Int, tinted: Boolean) {
        val w = width.toFloat()
        val h = height.toFloat()
        when (layout) {
            PicoScreen.LAYOUT_SBS -> {
                eye(canvas, 0f, 0f, w / 2f, h, "L", if (tinted) LEFT else SCENE, frame, -1, tinted)
                eye(canvas, w / 2f, 0f, w / 2f, h, "R", if (tinted) RIGHT else SCENE, frame, 1, tinted)
            }
            PicoScreen.LAYOUT_TB -> {
                eye(canvas, 0f, 0f, w, h / 2f, "L", if (tinted) LEFT else SCENE, frame, -1, tinted)
                eye(canvas, 0f, h / 2f, w, h / 2f, "R", if (tinted) RIGHT else SCENE, frame, 1, tinted)
            }
            else -> eye(canvas, 0f, 0f, w, h, "2D", if (tinted) FLAT else SCENE, frame, 0, tinted)
        }
    }

    /**
     * Marks the spot the viewer pinched, in every eye's picture, so the mapping from the
     * pinch to the picture can be checked by eye: the ring should sit where one looked.
     *
     * @param x fraction across one eye's picture, negative for no mark
     * @param held true while the pinch is held (filled), false after it was let go (ring)
     */
    @Synchronized
    fun mark(canvas: Canvas, width: Int, height: Int, layout: Int, x: Float, y: Float, held: Boolean) {
        if (x < 0f || y < 0f) return
        val w = width.toFloat()
        val h = height.toFloat()
        when (layout) {
            PicoScreen.LAYOUT_SBS -> {
                ring(canvas, 0f, 0f, w / 2f, h, x, y, held)
                ring(canvas, w / 2f, 0f, w / 2f, h, x, y, held)
            }
            PicoScreen.LAYOUT_TB -> {
                ring(canvas, 0f, 0f, w, h / 2f, x, y, held)
                ring(canvas, 0f, h / 2f, w, h / 2f, x, y, held)
            }
            else -> ring(canvas, 0f, 0f, w, h, x, y, held)
        }
    }

    private fun ring(canvas: Canvas, left: Float, top: Float, w: Float, h: Float, x: Float, y: Float, held: Boolean) {
        val squeeze = (w / h) / (16f / 9f)
        val cx = left + w * x
        val cy = top + h * y
        val radius = h * 0.035f
        fill.color = Color.MAGENTA
        fill.style = if (held) Paint.Style.FILL else Paint.Style.STROKE
        fill.strokeWidth = h * 0.008f
        canvas.drawOval(cx - radius * squeeze, cy - radius, cx + radius * squeeze, cy + radius, fill)
        fill.style = Paint.Style.FILL
    }

    /**
     * One eye's picture: a label, a counter, a bar that moves, and discs that sit a little to
     * one side in each eye so that the pair shows depth.
     */
    private fun eye(
        canvas: Canvas,
        left: Float,
        top: Float,
        w: Float,
        h: Float,
        label: String,
        colour: Int,
        frame: Int,
        side: Int,
        tinted: Boolean,
    ) {
        canvas.save()
        canvas.clipRect(left, top, left + w, top + h)
        canvas.drawColor(colour)
        // An eye that is half as wide (or half as tall) as the picture is stretched back when
        // shown, so shapes and letters are drawn squeezed by the same amount.
        val squeeze = (w / h) / (16f / 9f)

        fill.color = Color.WHITE
        val bar = left + (frame * 6 % w.toInt())
        canvas.drawRect(bar, top, bar + w * 0.02f, top + h, fill)

        // Three discs at three depths: in front of the screen, on it, and behind it.
        val depths = intArrayOf(2, 0, -2)
        val colours = intArrayOf(Color.YELLOW, Color.WHITE, Color.CYAN)
        for (i in depths.indices) {
            fill.color = colours[i]
            val cx = left + w * (0.25f + 0.25f * i) - side * depths[i] * w * 0.008f
            val cy = top + h * 0.74f
            val radius = h * 0.09f
            canvas.drawOval(cx - radius * squeeze, cy - radius, cx + radius * squeeze, cy + radius, fill)
        }

        text.color = Color.WHITE
        text.textScaleX = squeeze
        if (tinted) {
            text.textSize = h * 0.3f
            canvas.drawText(label, left + w / 2f, top + h * 0.42f, text)
        } else {
            // Kept small and in a corner: a large letter that differs between the eyes would
            // make the two halves look like two different pictures.
            text.textSize = h * 0.07f
            canvas.drawText(label, left + w * 0.06f, top + h * 0.1f, text)
        }
        text.textSize = h * 0.08f
        canvas.drawText("frame $frame", left + w / 2f, top + h * 0.56f, text)
        canvas.restore()
    }

    /**
     * Encodes [seconds] of the test picture into Movies/PicoStereoTest/[name]. Blocks until done.
     *
     * @return the file's content uri
     */
    fun record(context: Context, name: String, layout: Int, seconds: Int): Uri {
        val resolver = context.contentResolver
        val values =
            ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/PicoStereoTest")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        val uri =
            resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("the shared storage refused the file")
        try {
            resolver.openFileDescriptor(uri, "rw")!!.use { file ->
                val format =
                    MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
                        setInteger(
                            MediaFormat.KEY_COLOR_FORMAT,
                            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
                        )
                        setInteger(MediaFormat.KEY_BIT_RATE, 6_000_000)
                        setInteger(MediaFormat.KEY_FRAME_RATE, RATE)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    }
                val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val input = encoder.createInputSurface()
                encoder.start()
                val muxer = MediaMuxer(file.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val writer = Writer(encoder, muxer)
                try {
                    val period = 1000L / RATE
                    for (frame in 0 until seconds * RATE) {
                        // The encoder stamps each frame with the time it was posted, so the
                        // frames are drawn at the pace they are to be played at.
                        val started = System.currentTimeMillis()
                        val canvas = input.lockHardwareCanvas()
                        try {
                            draw(canvas, WIDTH, HEIGHT, layout, frame, tinted = false)
                        } finally {
                            input.unlockCanvasAndPost(canvas)
                        }
                        writer.drain(false)
                        val wait = period - (System.currentTimeMillis() - started)
                        if (wait > 0) Thread.sleep(wait)
                    }
                    encoder.signalEndOfInputStream()
                    writer.drain(true)
                } finally {
                    writer.close()
                    input.release()
                    encoder.release()
                }
            }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            Log.i(PicoStereo.TAG, "test clip written: Movies/PicoStereoTest/$name ($uri)")
            return uri
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    /** Moves what the encoder has produced into the file. */
    private class Writer(private val encoder: MediaCodec, private val muxer: MediaMuxer) {
        private val info = MediaCodec.BufferInfo()
        private var track = -1
        private var started = false

        fun drain(untilEnd: Boolean) {
            while (true) {
                val index = encoder.dequeueOutputBuffer(info, if (untilEnd) 10_000L else 0L)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!untilEnd) return
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        started = true
                    }
                    index >= 0 -> {
                        val data = encoder.getOutputBuffer(index)
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (data != null && started && !config && info.size > 0) {
                            muxer.writeSampleData(track, data, info)
                        }
                        encoder.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        fun close() {
            runCatching { encoder.stop() }
            if (started) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }
}
