package com.ziquetic.zpixel.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.Closeable
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max

/** Decodes an audio track to stereo PCM and serves samples at increasing source times. */
class PcmStream(context: Context, uri: String, startUs: Long) : Closeable {
    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private val info = MediaCodec.BufferInfo()
    private var rate = 44100
    private var channels = 2
    private var originUs = -1L
    private var data = FloatArray(1 shl 15)
    private var base = 0L
    private var count = 0
    private var inputDone = false
    private var finished = false

    init {
        extractor.setDataSource(context, Uri.parse(uri), null)
        val format = extractor.selectFirst("audio/")
        if (format == null) {
            finished = true
        } else {
            rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply {
                configure(format, null, null, 0)
                start()
            }
        }
    }

    private fun decode() {
        val decoder = codec ?: return
        if (!inputDone) {
            val index = decoder.dequeueInputBuffer(5_000)
            if (index >= 0) {
                val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                if (size < 0) {
                    decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
        }
        val index = decoder.dequeueOutputBuffer(info, 5_000)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            rate = decoder.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            channels = decoder.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else if (index >= 0) {
            if (info.size > 0) {
                if (originUs < 0) originUs = max(0L, info.presentationTimeUs)
                val buffer = decoder.getOutputBuffer(index)!!
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                val shorts = buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
                val frames = shorts.remaining() / channels
                if ((count + frames) * 2 > data.size) data = data.copyOf(max(data.size * 2, (count + frames) * 2))
                for (i in 0 until frames) {
                    val left = shorts.get(i * channels) / 32768f
                    data[(count + i) * 2] = left
                    data[(count + i) * 2 + 1] = if (channels > 1) shorts.get(i * channels + 1) / 32768f else left
                }
                count += frames
            }
            decoder.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) finished = true
        }
    }

    private fun drop(frames: Int) {
        if (frames <= 0) return
        System.arraycopy(data, frames * 2, data, 0, (count - frames) * 2)
        base += frames
        count -= frames
    }

    /** Adds the sample at [timeUs], scaled by [gain], to mix[offset] and mix[offset + 1]. */
    fun mix(timeUs: Double, gain: Float, mix: FloatArray, offset: Int) {
        var idle = 0
        while (originUs < 0 && !finished && idle++ < 1000) decode()
        if (originUs < 0) return
        val position = (timeUs - originUs) * rate / 1_000_000.0
        if (position < 0) return
        val index = position.toLong()
        idle = 0
        while (base + count <= index + 1 && !finished && idle++ < 1000) {
            drop(minOf((index - base).coerceAtLeast(0).toInt(), count))
            decode()
        }
        if (index < base || index + 1 >= base + count) return
        val i = (index - base).toInt() * 2
        val f = (position - index).toFloat()
        mix[offset] += (data[i] + (data[i + 2] - data[i]) * f) * gain
        mix[offset + 1] += (data[i + 1] + (data[i + 3] - data[i + 1]) * f) * gain
        if (index - base > 16384) drop((index - base).toInt())
    }

    override fun close() {
        codec?.let {
            runCatching { it.stop() }
            it.release()
        }
        extractor.release()
    }
}

/** Peak level every [stepMs] for drawing a waveform. */
fun waveform(context: Context, uri: String, durationMs: Long, stepMs: Int = 100): FloatArray {
    val result = FloatArray((durationMs / stepMs).toInt().coerceIn(1, 20_000))
    runCatching {
        PcmStream(context, uri, 0).use { stream ->
            val sample = FloatArray(2)
            for (i in result.indices) {
                var peak = 0f
                for (k in 0 until 40) {
                    sample[0] = 0f
                    sample[1] = 0f
                    stream.mix((i * stepMs + k * stepMs / 40.0) * 1000, 1f, sample, 0)
                    peak = max(peak, abs(sample[0]))
                }
                result[i] = peak
            }
        }
    }
    return result
}

class EncodedSample(val data: ByteArray, val timeUs: Long, val flags: Int)
class EncodedAudio(val format: MediaFormat, val samples: List<EncodedSample>)

private const val RATE = 44100
private const val BLOCK = 1024

/** Mixes every segment and encodes the result as AAC. */
fun mixAudio(context: Context, segments: List<AudioSegment>, durationMs: Long, cancelled: () -> Boolean): EncodedAudio? {
    if (segments.isEmpty() || segments.all { it.clip.volume <= 0f }) return null
    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, BLOCK * 4)
    }
    val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    encoder.start()

    val streams = HashMap<String, PcmStream>()
    val samples = ArrayList<EncodedSample>()
    var outputFormat: MediaFormat? = null
    val info = MediaCodec.BufferInfo()
    val mix = FloatArray(BLOCK * 2)
    val total = durationMs * RATE / 1000
    var frame = 0L
    var inputDone = false
    var outputDone = false
    var idle = 0
    try {
        while (!outputDone) {
            check(!cancelled()) { "Cancelled" }
            if (!inputDone) {
                val index = encoder.dequeueInputBuffer(5_000)
                if (index >= 0) {
                    val timeUs = frame * 1_000_000 / RATE
                    if (frame >= total) {
                        encoder.queueInputBuffer(index, 0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        mix.fill(0f)
                        val blockStart = frame * 1000.0 / RATE
                        val blockEnd = (frame + BLOCK) * 1000.0 / RATE
                        for (segment in segments) {
                            if (segment.endMs <= blockStart || segment.startMs >= blockEnd) continue
                            val clip = segment.clip
                            val stream = streams.getOrPut(clip.id) { PcmStream(context, clip.uri, clip.inMs * 1000) }
                            for (i in 0 until BLOCK) {
                                val t = (frame + i) * 1000.0 / RATE
                                if (t < segment.startMs || t >= segment.endMs) continue
                                val sourceUs = (clip.inMs + (t - segment.startMs) * clip.speed) * 1000
                                stream.mix(sourceUs, segment.gain(t), mix, i * 2)
                            }
                        }
                        streams.keys.toList().forEach { id ->
                            if (segments.none { it.clip.id == id && it.endMs > blockStart }) streams.remove(id)?.close()
                        }
                        val buffer = encoder.getInputBuffer(index)!!
                        buffer.clear()
                        val shorts = buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
                        for (v in mix) shorts.put((v.coerceIn(-1f, 1f) * 32767).toInt().toShort())
                        encoder.queueInputBuffer(index, 0, BLOCK * 4, timeUs, 0)
                        frame += BLOCK
                    }
                }
            }
            val index = encoder.dequeueOutputBuffer(info, 5_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                outputFormat = encoder.outputFormat
            } else if (index >= 0) {
                idle = 0
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val buffer = encoder.getOutputBuffer(index)!!
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    val bytes = ByteArray(info.size).also { buffer.get(it) }
                    samples.add(EncodedSample(bytes, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME))
                }
                encoder.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
            } else if (inputDone && ++idle > 1000) {
                error("Audio encoder stopped responding")
            }
        }
    } finally {
        streams.values.forEach { it.close() }
        runCatching { encoder.stop() }
        encoder.release()
    }
    return outputFormat?.let { EncodedAudio(it, samples) }
}
