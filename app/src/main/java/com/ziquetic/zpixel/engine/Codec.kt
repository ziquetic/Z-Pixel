package com.ziquetic.zpixel.engine

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.ziquetic.zpixel.data.Media
import java.io.Closeable

fun MediaExtractor.selectFirst(prefix: String): MediaFormat? {
    for (i in 0 until trackCount) {
        val format = getTrackFormat(i)
        if (format.getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true) {
            selectTrack(i)
            return format
        }
    }
    return null
}

/** A decoder output that can be sampled as an external texture. Create it with a GL context current. */
class DecodeSurface : Closeable {
    private val thread = HandlerThread("frames").apply { start() }
    private val lock = Object()
    private var available = false
    private val textureId = Gl.externalTexture()
    private val surfaceTexture = SurfaceTexture(textureId)
    val surface = Surface(surfaceTexture)
    val tex = Tex(textureId, true, FloatArray(16))

    init {
        surfaceTexture.setOnFrameAvailableListener({
            synchronized(lock) {
                available = true
                lock.notifyAll()
            }
        }, Handler(thread.looper))
    }

    /** Waits for the frame just released by the codec and latches it. */
    fun await() {
        synchronized(lock) {
            val deadline = System.currentTimeMillis() + 3000
            while (!available) {
                val left = deadline - System.currentTimeMillis()
                check(left > 0) { "Timed out waiting for a video frame" }
                lock.wait(left)
            }
            available = false
        }
        surfaceTexture.updateTexImage()
        surfaceTexture.getTransformMatrix(tex.matrix)
    }

    override fun close() {
        surface.release()
        surfaceTexture.release()
        Gl.delete(textureId)
        thread.quitSafely()
    }
}

/** Decodes one video forwards and keeps the frame for any requested source time on its texture. */
class VideoDecoder(context: Context, uri: String) : Closeable {
    private val extractor = MediaExtractor()
    private val output = DecodeSurface()
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var pending = -1
    private var inputDone = false
    private var outputDone = false
    private var started = false
    private var hasFrame = false

    init {
        extractor.setDataSource(context, Uri.parse(uri), null)
        val format = checkNotNull(extractor.selectFirst("video/")) { "No video track" }
        format.setInteger("rotation-degrees", Media.rotationOf(context, uri))
        codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, output.surface, null, 0)
        codec.start()
    }

    fun frameAt(targetUs: Long): Tex? {
        if (!started) {
            extractor.seekTo(targetUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            started = true
        }
        var idle = 0
        while (true) {
            if (pending >= 0) {
                val pts = info.presentationTimeUs
                if (pts > targetUs && hasFrame) break
                // Frames far behind the target are skipped without rendering.
                val render = !hasFrame || targetUs - pts < 60_000
                codec.releaseOutputBuffer(pending, render)
                pending = -1
                if (render) {
                    output.await()
                    hasFrame = true
                    if (pts >= targetUs) break
                }
                continue
            }
            if (outputDone) break
            if (!inputDone) {
                val index = codec.dequeueInputBuffer(0)
                if (index >= 0) {
                    val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val index = codec.dequeueOutputBuffer(info, 10_000)
            if (index >= 0) {
                idle = 0
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                if (info.size > 0) pending = index else codec.releaseOutputBuffer(index, false)
            } else if (++idle > 600) {
                error("Video decoder stopped responding")
            }
        }
        return if (hasFrame) output.tex else null
    }

    override fun close() {
        runCatching { codec.stop() }
        codec.release()
        extractor.release()
        output.close()
    }
}
