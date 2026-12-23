package com.ziquetic.zpixel.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.ziquetic.zpixel.data.Media
import com.ziquetic.zpixel.model.ClipKind
import com.ziquetic.zpixel.model.Placed
import com.ziquetic.zpixel.model.Project
import com.ziquetic.zpixel.model.placed
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.max

/**
 * Real-time playback. One ExoPlayer per visible clip decodes into a texture and the same
 * [Renderer] used for export composites them.
 */
class Preview(private val context: Context) : GLSurfaceView.Renderer {
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(false)
        private set

    private class Source(val clipId: String, val uri: String, val video: Boolean, val player: ExoPlayer) {
        @Volatile var texture = 0
        var surfaceTexture: SurfaceTexture? = null
        var surface: Surface? = null
        val dirty = AtomicBoolean()
        var hasFrame = false
        val matrix = FloatArray(16)
        var speed = 1f
        var seek = -1L
        var exact = true
        var generation = 0
    }

    private class State(val placed: List<Placed>, val time: Long)

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val sources = ConcurrentHashMap<String, Source>()
    private var view: GLSurfaceView? = null

    @Volatile private var state = State(emptyList(), 0)
    private var placed: List<Placed> = emptyList()
    private var segments: Map<String, AudioSegment> = emptyMap()
    private var useProxy = true
    private var scrubbing = false
    private var clock = 0.0
    private var lastNanos = 0L
    @Volatile private var generation = 0

    // Owned by the GL thread.
    private var renderer: Renderer? = null
    private var width = 1
    private var height = 1
    private val textures = HashMap<String, Tex>()
    private val luts = HashMap<String, Pair<Int, Int>?>()
    private val loading = ConcurrentHashMap<String, Boolean>()
    private val loaded = ConcurrentHashMap<String, Bitmap>()

    fun createView(viewContext: Context): GLSurfaceView = GLSurfaceView(viewContext).also {
        it.setEGLContextClientVersion(2)
        it.setRenderer(this)
        it.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        view = it
        sync()
    }

    val glView: GLSurfaceView? get() = view

    fun detach() {
        pause()
        releaseSources()
        view = null
    }

    fun setProject(project: Project) {
        placed = project.placed()
        segments = audioSegments(placed).associateBy { it.clip.id }
        useProxy = project.useProxy
        durationMs = placed.maxOfOrNull { it.end } ?: 0L
        if (positionMs > durationMs) positionMs = durationMs
        clock = positionMs.toDouble()
        sync()
        publish()
    }

    /** [scrub] trades accuracy for speed while the user is dragging the timeline. */
    fun seek(ms: Long, scrub: Boolean = false) {
        positionMs = ms.coerceIn(0, durationMs)
        clock = positionMs.toDouble()
        scrubbing = scrub
        sync()
        publish()
    }

    fun toggle() = if (playing) pause() else play()

    fun play() {
        if (durationMs <= 0 || playing) return
        if (positionMs >= durationMs - 50) positionMs = 0
        clock = positionMs.toDouble()
        lastNanos = 0
        playing = true
        scrubbing = false
        Choreographer.getInstance().postFrameCallback(tick)
    }

    fun pause() {
        if (!playing) return
        playing = false
        Choreographer.getInstance().removeFrameCallback(tick)
        sync()
        publish()
    }

    private val tick = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!playing) return
            // Hold the clock while a player is still buffering so the layers stay in step.
            val waiting = sources.values.any { it.player.playWhenReady && it.player.playbackState == Player.STATE_BUFFERING }
            if (lastNanos != 0L && !waiting) clock += (frameTimeNanos - lastNanos) / 1_000_000.0
            lastNanos = frameTimeNanos
            if (clock >= durationMs) {
                positionMs = durationMs
                pause()
                return
            }
            positionMs = clock.toLong()
            sync()
            publish()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val shownTime: Long get() = minOf(positionMs, max(0, durationMs - 1))

    private fun publish() {
        state = State(placed, shownTime)
        view?.requestRender()
    }

    private fun sync() {
        if (view == null) return
        val t = shownTime
        val wanted = placed.filter { it.clip.timed && t >= it.start - 1500 && t < it.end }.sortedBy { if (t >= it.start) 0 else 1 }
        // Hardware decoders are limited, so the number of live players is capped.
        val keep = wanted.filter { it.clip.kind == ClipKind.VIDEO }.take(4) + wanted.filter { it.clip.kind == ClipKind.AUDIO }.take(4)
        val ids = keep.map { it.clip.id }.toSet()
        sources.keys.toList().filter { it !in ids }.forEach(::release)

        for (p in keep) {
            val clip = p.clip
            val uri = if (useProxy && clip.proxy.isNotEmpty()) clip.proxy else clip.uri
            if (sources[clip.id]?.uri?.let { it != uri } == true) release(clip.id)
            val source = sources.getOrPut(clip.id) {
                val player = ExoPlayer.Builder(context).build()
                player.setMediaItem(MediaItem.fromUri(Uri.parse(uri)))
                player.prepare()
                Source(clip.id, uri, clip.kind == ClipKind.VIDEO, player)
            }
            drive(source, p, t)
        }
    }

    private fun drive(source: Source, p: Placed, t: Long) {
        val clip = p.clip
        val player = source.player
        val active = t >= p.start && t < p.end
        val expected = if (active) clip.sourceAt(t - p.start) else clip.inMs
        if (source.speed != clip.speed) {
            player.playbackParameters = PlaybackParameters(clip.speed, clip.speed)
            source.speed = clip.speed
        }
        val segment = segments[clip.id]
        player.volume = if (active && segment != null) segment.gain(t.toDouble()).coerceIn(0f, 1f) else 0f

        fun jump(exact: Boolean) {
            player.setSeekParameters(if (exact) SeekParameters.EXACT else SeekParameters.CLOSEST_SYNC)
            player.seekTo(expected)
            source.seek = expected
            source.exact = exact
        }
        if (playing && active) {
            if (!player.playWhenReady) {
                if (abs(player.currentPosition - expected) > 80) jump(true)
                player.playWhenReady = true
            } else if (player.playbackState == Player.STATE_READY &&
                abs(player.currentPosition - expected) > 400 * max(1f, clip.speed)
            ) {
                jump(true)
            }
            source.seek = -1
        } else {
            player.playWhenReady = false
            if (source.seek != expected || (!scrubbing && !source.exact)) jump(!scrubbing)
        }
    }

    private fun release(id: String) {
        val source = sources.remove(id) ?: return
        source.player.release()
        source.surface?.release()
        val surfaceTexture = source.surfaceTexture
        // Ids from an earlier GL context must not be deleted in the current one.
        val texture = if (source.generation == generation) source.texture else 0
        view?.queueEvent {
            surfaceTexture?.release()
            if (texture != 0) Gl.delete(texture)
        }
    }

    private fun releaseSources() = sources.keys.toList().forEach(::release)

    /** Frees the decoders, for example before an export needs them. */
    fun suspendPlayback() {
        pause()
        releaseSources()
    }

    fun resumePlayback() {
        sync()
        publish()
    }

    fun close() {
        detach()
        io.shutdown()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        generation++
        renderer = Renderer()
        textures.clear()
        luts.clear()
        // Textures from a previous context are gone, so the players are rebuilt.
        if (sources.values.any { it.texture != 0 }) {
            main.post {
                releaseSources()
                resumePlayback()
            }
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        this.width = width
        this.height = height
    }

    override fun onDrawFrame(gl: GL10?) {
        val renderer = renderer ?: return
        val now = state
        for (source in sources.values) {
            if (!source.video) continue
            if (source.texture == 0) {
                attach(source)
            } else if (source.dirty.getAndSet(false)) {
                runCatching {
                    source.surfaceTexture?.updateTexImage()
                    source.surfaceTexture?.getTransformMatrix(source.matrix)
                    source.hasFrame = true
                }
            }
        }
        renderer.draw(frameAt(now.placed, now.time), width, height, ::texture, ::lut)
    }

    private fun attach(source: Source) {
        val id = Gl.externalTexture()
        val surfaceTexture = SurfaceTexture(id)
        surfaceTexture.setOnFrameAvailableListener {
            source.dirty.set(true)
            view?.requestRender()
        }
        source.surfaceTexture = surfaceTexture
        source.texture = id
        source.generation = generation
        main.post {
            if (sources[source.clipId] === source) {
                val surface = Surface(surfaceTexture)
                source.surface = surface
                source.player.setVideoSurface(surface)
            }
        }
    }

    private fun texture(v: Visual): Tex? {
        val clip = v.clip
        return when (clip.kind) {
            ClipKind.VIDEO -> sources[clip.id]?.takeIf { it.hasFrame }?.let { Tex(it.texture, true, it.matrix) }
            ClipKind.IMAGE -> textures[clip.uri] ?: image(clip.uri)
            ClipKind.TEXT -> clip.text?.let { spec ->
                val short = minOf(width, height)
                val key = "$spec|$short"
                textures[key] ?: run {
                    if (textures.size > 80) {
                        textures.values.forEach { Gl.delete(it.id) }
                        textures.clear()
                    }
                    Gl.bitmapTexture(Media.renderText(spec, short)).also { textures[key] = it }
                }
            }
            else -> null
        }
    }

    private fun image(uri: String): Tex? {
        val bitmap = loaded[uri]
        if (bitmap != null) return Gl.bitmapTexture(bitmap).also { textures[uri] = it }
        if (loading.putIfAbsent(uri, true) == null) {
            io.execute {
                Media.loadBitmap(context, uri, 2048)?.let {
                    loaded[uri] = it
                    view?.requestRender()
                }
            }
        }
        return null
    }

    private fun lut(uri: String): Pair<Int, Int>? {
        if (!luts.containsKey(uri)) luts[uri] = Media.loadLut(context, uri)?.let(Gl::lutTexture)
        return luts[uri]
    }
}
