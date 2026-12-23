package com.ziquetic.zpixel.model

import java.util.UUID
import kotlin.math.max
import kotlin.math.min

fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(16)

enum class TrackType { MAIN, OVERLAY, TEXT, AUDIO, ADJUST }
enum class ClipKind { VIDEO, IMAGE, AUDIO, TEXT, ADJUST }
enum class TransitionType(val label: String) {
    DISSOLVE("Dissolve"), FADE("Fade black"), SLIDE("Slide"), WIPE("Wipe"), ZOOM("Zoom")
}

/** x and y are offsets from the canvas centre as fractions of canvas width and height. */
data class Transform(
    val x: Float = 0f,
    val y: Float = 0f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val opacity: Float = 1f,
)

/** Insets as fractions of the source frame. */
data class Crop(val l: Float = 0f, val t: Float = 0f, val r: Float = 0f, val b: Float = 0f)

data class Adjust(
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val temperature: Float = 0f,
    val lut: String = "",
    val lutMix: Float = 1f,
)

data class Chroma(
    val color: Int = 0xFF00FF00.toInt(),
    val similarity: Float = 0.35f,
    val smoothness: Float = 0.08f,
)

/** atMs is in source time, so trimming, splitting and speed changes keep keyframes in place. */
data class Keyframe(val atMs: Long, val transform: Transform)

data class Transition(val type: TransitionType, val durationMs: Long = 600)

data class TextSpec(
    val text: String = "Text",
    val color: Int = -1,
    val size: Float = 72f,
    val bold: Boolean = true,
    val background: Int = 0,
    val font: String = "",
)

data class Clip(
    val id: String = newId(),
    val kind: ClipKind,
    val uri: String = "",
    val name: String = "",
    val sourceMs: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val hasAudio: Boolean = false,
    val inMs: Long = 0,
    val outMs: Long = 3000,
    val startMs: Long = 0,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val fadeInMs: Long = 0,
    val fadeOutMs: Long = 0,
    val transform: Transform = Transform(),
    val crop: Crop = Crop(),
    val turns: Int = 0,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val adjust: Adjust = Adjust(),
    val chroma: Chroma? = null,
    val keyframes: List<Keyframe> = emptyList(),
    val transition: Transition? = null,
    val text: TextSpec? = null,
    val proxy: String = "",
    val reversed: Boolean = false,
) {
    /** Video and audio have a fixed source length and a playback speed. */
    val timed: Boolean get() = kind == ClipKind.VIDEO || kind == ClipKind.AUDIO
    val visual: Boolean get() = kind == ClipKind.VIDEO || kind == ClipKind.IMAGE

    val durationMs: Long
        get() = if (timed) ((outMs - inMs) / speed).toLong().coerceAtLeast(1) else (outMs - inMs)

    fun sourceAt(localMs: Long): Long = inMs + if (timed) (localMs * speed.toDouble()).toLong() else localMs

    fun localOf(sourceMs: Long): Long = if (timed) ((sourceMs - inMs) / speed).toLong() else sourceMs - inMs

    fun transformAt(src: Long): Transform {
        if (keyframes.isEmpty()) return transform
        val after = keyframes.indexOfFirst { it.atMs >= src }
        if (after == 0) return keyframes.first().transform
        if (after < 0) return keyframes.last().transform
        val a = keyframes[after - 1]
        val b = keyframes[after]
        var p = (src - a.atMs).toFloat() / max(1L, b.atMs - a.atMs)
        p = p * p * (3 - 2 * p)
        fun mix(u: Float, v: Float) = u + (v - u) * p
        return Transform(
            mix(a.transform.x, b.transform.x),
            mix(a.transform.y, b.transform.y),
            mix(a.transform.scale, b.transform.scale),
            mix(a.transform.rotation, b.transform.rotation),
            mix(a.transform.opacity, b.transform.opacity),
        )
    }

    /** Sets the transform, or writes a keyframe at [src] when the clip is animated. */
    fun withTransform(t: Transform, src: Long): Clip =
        if (keyframes.isEmpty()) copy(transform = t) else withKeyframe(src, t)

    fun withKeyframe(src: Long, t: Transform): Clip = copy(
        keyframes = (keyframes.filter { kotlin.math.abs(it.atMs - src) > 80 } + Keyframe(src, t)).sortedBy { it.atMs },
    )
}

data class Track(
    val id: String = newId(),
    val type: TrackType,
    val clips: List<Clip> = emptyList(),
    val muted: Boolean = false,
)

data class Project(
    val id: String = newId(),
    val name: String = "Project",
    val updatedAt: Long = System.currentTimeMillis(),
    val ratio: String = "original",
    val useProxy: Boolean = true,
    val tracks: List<Track> = listOf(Track(type = TrackType.MAIN)),
)

data class Placed(val track: Track, val clip: Clip, val start: Long) {
    val end: Long get() = start + clip.durationMs
}

val Project.main: Track get() = tracks.first { it.type == TrackType.MAIN }

fun transitionMs(previous: Clip?, clip: Clip): Long {
    val t = clip.transition ?: return 0
    if (previous == null) return 0
    return min(t.durationMs, min(previous.durationMs / 2, clip.durationMs / 2))
}

/** Every clip with its timeline position. The main track is magnetic: clips always touch. */
fun Project.placed(): List<Placed> = tracks.flatMap { track ->
    if (track.type == TrackType.MAIN) {
        var end = 0L
        var previous: Clip? = null
        track.clips.map { clip ->
            val start = end - transitionMs(previous, clip)
            end = start + clip.durationMs
            previous = clip
            Placed(track, clip, start)
        }
    } else {
        track.clips.map { Placed(track, it, it.startMs) }
    }
}

val Project.durationMs: Long get() = placed().maxOfOrNull { it.end } ?: 0L

fun Project.find(id: String?): Placed? = if (id == null) null else placed().firstOrNull { it.clip.id == id }

val ratios = listOf("original", "9:16", "16:9", "1:1", "4:5", "4:3", "21:9")

fun Project.aspect(): Float = when (ratio) {
    "9:16" -> 9f / 16f
    "16:9" -> 16f / 9f
    "1:1" -> 1f
    "4:5" -> 4f / 5f
    "4:3" -> 4f / 3f
    "21:9" -> 21f / 9f
    else -> main.clips.firstOrNull { it.visual && it.width > 0 && it.height > 0 }?.let {
        val odd = it.turns % 2 != 0
        val w = it.width * (1 - it.crop.l - it.crop.r)
        val h = it.height * (1 - it.crop.t - it.crop.b)
        if (odd) h / w else w / h
    } ?: (9f / 16f)
}

/** Output size whose short side is [shortSide], with even dimensions and a long side of at most 4096. */
fun Project.canvasSize(shortSide: Int): Pair<Int, Int> {
    val a = aspect().coerceIn(0.25f, 4f)
    var w = if (a >= 1f) shortSide * a else shortSide.toFloat()
    var h = if (a >= 1f) shortSide.toFloat() else shortSide / a
    val limit = 4096f / max(w, h)
    if (limit < 1f) {
        w *= limit
        h *= limit
    }
    return (Math.round(w / 2f) * 2) to (Math.round(h / 2f) * 2)
}
