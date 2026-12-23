package com.ziquetic.zpixel.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.view.Surface
import com.ziquetic.zpixel.data.Media
import com.ziquetic.zpixel.model.Clip
import com.ziquetic.zpixel.model.ClipKind
import com.ziquetic.zpixel.model.Keyframe
import com.ziquetic.zpixel.model.Project
import com.ziquetic.zpixel.model.Track
import com.ziquetic.zpixel.model.TrackType
import com.ziquetic.zpixel.model.placed
import java.io.File
import java.nio.ByteBuffer

private const val AVC = MediaFormat.MIMETYPE_VIDEO_AVC

fun canEncode(width: Int, height: Int): Boolean =
    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec ->
        codec.isEncoder && codec.supportedTypes.any { it.equals(AVC, true) } &&
            runCatching { codec.getCapabilitiesForType(AVC).videoCapabilities.isSizeSupported(width, height) }.getOrDefault(false)
    }

fun bitrateFor(width: Int, height: Int, fps: Int): Int =
    (width.toLong() * height * fps * 0.22).toLong().coerceIn(4_000_000, 60_000_000).toInt()

/** H.264 encoder fed through GL, muxed to MP4 together with pre-encoded audio. */
private class VideoWriter(
    out: File,
    width: Int,
    height: Int,
    fps: Int,
    bitrate: Int,
    keyInterval: Int,
    private val audio: EncodedAudio?,
) {
    private val encoder = MediaCodec.createEncoderByType(AVC)
    private val surface: Surface
    val egl: EglCore
    private val muxer: MediaMuxer
    private val info = MediaCodec.BufferInfo()
    private var videoTrack = -1
    private var audioTrack = -1
    private var audioIndex = 0
    private var frames = 0L
    private val frameUs = 1_000_000L / fps

    init {
        val format = MediaFormat.createVideoFormat(AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, keyInterval)
        }
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = encoder.createInputSurface()
        encoder.start()
        egl = EglCore(surface)
        muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    private fun writeAudio(untilUs: Long) {
        val samples = audio?.samples ?: return
        val meta = MediaCodec.BufferInfo()
        while (audioIndex < samples.size && samples[audioIndex].timeUs <= untilUs) {
            val s = samples[audioIndex++]
            meta.set(0, s.data.size, s.timeUs, s.flags)
            muxer.writeSampleData(audioTrack, ByteBuffer.wrap(s.data), meta)
        }
    }

    fun drain(end: Boolean) {
        if (end) encoder.signalEndOfInputStream()
        var idle = 0
        while (true) {
            val index = encoder.dequeueOutputBuffer(info, if (end) 10_000 else 0)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!end) return
                if (++idle > 1000) error("Video encoder stopped responding")
            } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                videoTrack = muxer.addTrack(encoder.outputFormat)
                if (audio != null) audioTrack = muxer.addTrack(audio.format)
                muxer.start()
            } else if (index >= 0) {
                idle = 0
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    muxer.writeSampleData(videoTrack, encoder.getOutputBuffer(index)!!, info)
                    writeAudio(info.presentationTimeUs)
                }
                encoder.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        }
    }

    /** Call after drawing a frame with [egl] current. */
    fun submit() {
        egl.swap(frames * frameUs * 1000)
        frames++
        drain(false)
    }

    fun finish() {
        drain(true)
        writeAudio(frames * frameUs)
        muxer.stop()
    }

    fun release() {
        runCatching { muxer.release() }
        egl.release()
        runCatching { encoder.stop() }
        encoder.release()
        surface.release()
    }
}

class ExportSettings(val width: Int, val height: Int, val fps: Int, val bitrate: Int, val keyInterval: Int = 1)

/** Renders a project to an MP4 file. Blocking, so call it from a background thread. */
fun exportVideo(
    context: Context,
    project: Project,
    settings: ExportSettings,
    out: File,
    cancelled: () -> Boolean = { false },
    progress: (Float) -> Unit = {},
) {
    val placed = project.placed()
    val duration = placed.maxOfOrNull { it.end } ?: 0L
    check(duration > 0) { "Timeline is empty" }
    val audio = mixAudio(context, audioSegments(placed), duration, cancelled)
    progress(0.05f)

    val writer = VideoWriter(out, settings.width, settings.height, settings.fps, settings.bitrate, settings.keyInterval, audio)
    val decoders = HashMap<String, VideoDecoder>()
    val bitmaps = HashMap<String, Tex?>()
    val luts = HashMap<String, Pair<Int, Int>?>()
    var success = false
    try {
        val renderer = Renderer()
        val shortSide = minOf(settings.width, settings.height)
        val total = maxOf(1L, duration * settings.fps / 1000)
        for (n in 0 until total) {
            check(!cancelled()) { "Cancelled" }
            val t = n * 1000 / settings.fps
            val frame = frameAt(placed, t)
            val needed = (frame.layers + frame.texts).map { it.clip.id }.toSet()
            decoders.keys.toList().filter { it !in needed }.forEach { decoders.remove(it)?.close() }

            renderer.draw(frame, settings.width, settings.height, { v ->
                val clip = v.clip
                when (clip.kind) {
                    ClipKind.VIDEO -> decoders.getOrPut(clip.id) { VideoDecoder(context, clip.uri) }.frameAt(v.sourceMs * 1000)
                    ClipKind.IMAGE -> bitmaps.getOrPut(clip.id) {
                        Media.loadBitmap(context, clip.uri, maxOf(settings.width, settings.height).coerceAtMost(4096))?.let(Gl::bitmapTexture)
                    }
                    ClipKind.TEXT -> bitmaps.getOrPut(clip.id) {
                        clip.text?.let { Gl.bitmapTexture(Media.renderText(it, shortSide)) }
                    }
                    else -> null
                }
            }, { uri -> luts.getOrPut(uri) { Media.loadLut(context, uri)?.let(Gl::lutTexture) } })

            writer.submit()
            if (n % 5 == 0L) progress(0.05f + 0.95f * n / total)
        }
        writer.finish()
        success = true
        progress(1f)
    } finally {
        decoders.values.forEach { it.close() }
        writer.release()
        if (!success) out.delete()
    }
}

private fun evenSize(width: Int, height: Int, maxShort: Int): Pair<Int, Int> {
    val k = minOf(1f, maxShort.toFloat() / minOf(width, height))
    return (Math.round(width * k / 2) * 2) to (Math.round(height * k / 2) * 2)
}

/** A one-clip project with all effects removed, used to transcode the source itself. */
private fun plain(clip: Clip) = Project(
    tracks = listOf(
        Track(
            type = TrackType.MAIN,
            clips = listOf(
                Clip(
                    kind = ClipKind.VIDEO, uri = clip.uri, sourceMs = clip.sourceMs, width = clip.width,
                    height = clip.height, hasAudio = clip.hasAudio, inMs = clip.inMs, outMs = clip.outMs,
                ),
            ),
        ),
    ),
)

/** A small, all-keyframe copy of the source that scrubs smoothly. The export still uses the original. */
fun makeProxy(context: Context, clip: Clip, out: File, cancelled: () -> Boolean, progress: (Float) -> Unit) {
    val (w, h) = evenSize(clip.width, clip.height, 540)
    val full = clip.copy(inMs = 0, outMs = clip.sourceMs)
    exportVideo(context, plain(full), ExportSettings(w, h, 30, bitrateFor(w, h, 30), 0), out, cancelled, progress)
}

/**
 * Writes the trimmed part of [clip] backwards and returns the clip pointing at it. The range is first
 * copied with every frame a keyframe, which lets the second pass decode frames in any order.
 */
fun reverseClip(context: Context, clip: Clip, out: File, cancelled: () -> Boolean, progress: (Float) -> Unit): Clip {
    val (w, h) = evenSize(clip.width, clip.height, 1080)
    val bitrate = bitrateFor(w, h, 30)
    val forward = File(context.cacheDir, "reverse-${clip.id}.mp4")
    try {
        exportVideo(context, plain(clip), ExportSettings(w, h, 30, bitrate, 0), forward, cancelled) { progress(it * 0.5f) }
        writeBackwards(context, forward, out, w, h, bitrate, cancelled) { progress(0.5f + it * 0.5f) }
    } finally {
        forward.delete()
    }
    val r = MediaMetadataRetriever()
    val duration = try {
        r.setDataSource(out.absolutePath)
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: (clip.outMs - clip.inMs)
    } finally {
        r.release()
    }
    return clip.copy(
        uri = Uri.fromFile(out).toString(), sourceMs = duration, inMs = 0, outMs = duration,
        width = w, height = h, hasAudio = false, proxy = "", reversed = !clip.reversed,
        keyframes = clip.keyframes.map { Keyframe((clip.outMs - it.atMs).coerceAtLeast(0), it.transform) }.sortedBy { it.atMs },
    )
}

private fun writeBackwards(
    context: Context,
    source: File,
    out: File,
    width: Int,
    height: Int,
    bitrate: Int,
    cancelled: () -> Boolean,
    progress: (Float) -> Unit,
) {
    val extractor = MediaExtractor()
    extractor.setDataSource(source.absolutePath)
    val format = checkNotNull(extractor.selectFirst("video/"))
    val times = ArrayList<Long>()
    while (extractor.sampleTime >= 0) {
        times.add(extractor.sampleTime)
        extractor.advance()
    }
    times.sort()
    check(times.isNotEmpty()) { "Nothing to reverse" }

    val writer = VideoWriter(out, width, height, 30, bitrate, 1, null)
    var surface: DecodeSurface? = null
    var decoder: MediaCodec? = null
    var success = false
    try {
        val renderer = Renderer()
        val output = DecodeSurface().also { surface = it }
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { decoder = it }
        codec.configure(format, output.surface, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var next = times.lastIndex
        var inputDone = false
        var done = false
        var written = 0
        var idle = 0
        while (!done) {
            check(!cancelled()) { "Cancelled" }
            if (!inputDone) {
                val index = codec.dequeueInputBuffer(5_000)
                if (index >= 0) {
                    if (next < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        extractor.seekTo(times[next], MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                        codec.queueInputBuffer(index, 0, maxOf(0, size), times.last() - times[next], 0)
                        next--
                    }
                }
            }
            val index = codec.dequeueOutputBuffer(info, 5_000)
            if (index >= 0) {
                idle = 0
                val render = info.size > 0
                codec.releaseOutputBuffer(index, render)
                if (render) {
                    output.await()
                    renderer.blit(output.tex, width, height)
                    writer.submit()
                    written++
                    progress(written.toFloat() / times.size)
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
            } else if (++idle > 1000) {
                error("Video decoder stopped responding")
            }
        }
        writer.finish()
        success = true
    } finally {
        decoder?.let {
            runCatching { it.stop() }
            it.release()
        }
        surface?.close()
        writer.release()
        extractor.release()
        if (!success) out.delete()
    }
}
