package com.ziquetic.zpixel.engine

import com.ziquetic.zpixel.model.Adjust
import com.ziquetic.zpixel.model.Clip
import com.ziquetic.zpixel.model.Placed
import com.ziquetic.zpixel.model.Project
import com.ziquetic.zpixel.model.TrackType
import com.ziquetic.zpixel.model.Transform
import com.ziquetic.zpixel.model.TransitionType
import com.ziquetic.zpixel.model.placed
import com.ziquetic.zpixel.model.transitionMs
import kotlin.math.max

/** One thing to draw: a clip with its animated state at a given moment. */
class Visual(
    val clip: Clip,
    val sourceMs: Long,
    val transform: Transform,
    val alpha: Float = 1f,
    val shiftX: Float = 0f,
    val zoom: Float = 1f,
    val wipe: Float = 1f,
)

/** Draw order: layers, then adjustment layers over all of them, then text. */
class Frame(val layers: List<Visual>, val adjustments: List<Adjust>, val texts: List<Visual>)

/** The same description drives the preview and the export, so they always match. */
fun frameAt(all: List<Placed>, t: Long): Frame {
    fun visual(p: Placed): Visual {
        val src = p.clip.sourceAt((t - p.start).coerceIn(0, p.clip.durationMs))
        return Visual(p.clip, src, p.clip.transformAt(src))
    }
    fun active(type: TrackType) = all.filter { it.track.type == type && t >= it.start && t < it.end }

    val mainAll = all.filter { it.track.type == TrackType.MAIN }
    val main = ArrayList<Visual>()
    val index = mainAll.indexOfLast { t >= it.start && t < it.end }
    if (index >= 0) {
        val current = mainAll[index]
        val previous = mainAll.getOrNull(index - 1)
        val length = transitionMs(previous?.clip, current.clip)
        val into = t - current.start
        if (previous != null && length > 0 && into < length) {
            val p = into.toFloat() / length
            val type = current.clip.transition!!.type
            val out = visual(previous)
            val inc = visual(current)
            fun Visual.with(alpha: Float = 1f, shift: Float = 0f, zoom: Float = 1f, wipe: Float = 1f) =
                Visual(clip, sourceMs, transform, alpha, shift, zoom, wipe)
            when (type) {
                TransitionType.DISSOLVE -> { main += out; main += inc.with(alpha = p) }
                TransitionType.FADE -> {
                    main += out.with(alpha = max(0f, 1 - 2 * p))
                    main += inc.with(alpha = max(0f, 2 * p - 1))
                }
                TransitionType.SLIDE -> { main += out.with(shift = -p); main += inc.with(shift = 1 - p) }
                TransitionType.WIPE -> { main += out; main += inc.with(wipe = p) }
                TransitionType.ZOOM -> { main += out; main += inc.with(alpha = p, zoom = 1.6f - 0.6f * p) }
            }
        } else {
            main += visual(current)
        }
    }
    return Frame(
        layers = main + active(TrackType.OVERLAY).map(::visual),
        adjustments = active(TrackType.ADJUST).map { it.clip.adjust },
        texts = active(TrackType.TEXT).map(::visual),
    )
}

fun frameAt(project: Project, t: Long): Frame = frameAt(project.placed(), t)

/** A stretch of sound on the timeline. */
class AudioSegment(
    val clip: Clip,
    val startMs: Long,
    val endMs: Long,
    val fadeInMs: Long,
    val fadeOutMs: Long,
) {
    /** Volume at timeline time [t], including fades. */
    fun gain(t: Double): Float {
        var g = clip.volume
        if (fadeInMs > 0 && t - startMs < fadeInMs) g *= ((t - startMs) / fadeInMs).toFloat().coerceIn(0f, 1f)
        if (fadeOutMs > 0 && endMs - t < fadeOutMs) g *= ((endMs - t) / fadeOutMs).toFloat().coerceIn(0f, 1f)
        return g
    }
}

/** Sound from video and audio clips. Transitions on the main track cross-fade. */
fun audioSegments(all: List<Placed>): List<AudioSegment> {
    val main = all.filter { it.track.type == TrackType.MAIN }
    return all.filter { it.clip.timed && it.clip.hasAudio && !it.track.muted }.map { p ->
        var fadeIn = p.clip.fadeInMs
        var fadeOut = p.clip.fadeOutMs
        if (p.track.type == TrackType.MAIN) {
            val i = main.indexOfFirst { it.clip.id == p.clip.id }
            fadeIn = max(fadeIn, transitionMs(main.getOrNull(i - 1)?.clip, p.clip))
            main.getOrNull(i + 1)?.let { next -> fadeOut = max(fadeOut, transitionMs(p.clip, next.clip)) }
        }
        AudioSegment(p.clip, p.start, p.end, fadeIn, fadeOut)
    }
}
