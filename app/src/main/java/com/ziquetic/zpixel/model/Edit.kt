package com.ziquetic.zpixel.model

import kotlin.math.max

/** Pure editing operations. Each returns a new project, which is what makes undo and redo simple. */
object Edit {
    const val MIN_MS = 100L

    private fun Project.withTrack(id: String, f: (Track) -> Track) =
        copy(tracks = tracks.map { if (it.id == id) f(it) else it })

    private fun Project.prune() = copy(tracks = tracks.filter { it.type == TrackType.MAIN || it.clips.isNotEmpty() })

    fun update(p: Project, id: String, f: (Clip) -> Clip): Project =
        p.copy(tracks = p.tracks.map { t -> t.copy(clips = t.clips.map { if (it.id == id) f(it) else it }) })

    fun remove(p: Project, id: String): Project =
        p.copy(tracks = p.tracks.map { t -> t.copy(clips = t.clips.filter { it.id != id }) }).prune()

    /** Adds to the first track of [type] that is free at the clip's position, or to a new track. */
    fun add(p: Project, type: TrackType, clip: Clip): Project {
        if (type == TrackType.MAIN) return p.withTrack(p.main.id) { it.copy(clips = it.clips + clip) }
        val end = clip.startMs + clip.durationMs
        val free = p.tracks.firstOrNull { t ->
            t.type == type && t.clips.none { clip.startMs < it.startMs + it.durationMs && end > it.startMs }
        }
        return if (free != null) {
            p.withTrack(free.id) { it.copy(clips = (it.clips + clip).sortedBy { c -> c.startMs }) }
        } else {
            p.copy(tracks = p.tracks + Track(type = type, clips = listOf(clip)))
        }
    }

    fun insertMain(p: Project, index: Int, clip: Clip): Project = p.withTrack(p.main.id) { t ->
        t.copy(clips = t.clips.toMutableList().apply { add(index.coerceIn(0, size), clip) })
    }

    fun split(p: Project, id: String, atMs: Long): Project {
        val placed = p.find(id) ?: return p
        val c = placed.clip
        val local = atMs - placed.start
        if (local < MIN_MS || local > c.durationMs - MIN_MS) return p
        val cut = c.sourceAt(local)
        val first = c.copy(outMs = cut, fadeOutMs = 0)
        val second = c.copy(id = newId(), inMs = cut, startMs = c.startMs + local, transition = null, fadeInMs = 0)
        return p.withTrack(placed.track.id) { t ->
            t.copy(clips = t.clips.flatMap { if (it.id == id) listOf(first, second) else listOf(it) })
        }
    }

    fun duplicate(p: Project, id: String): Project {
        val placed = p.find(id) ?: return p
        val copy = placed.clip.copy(id = newId(), transition = null)
        return if (placed.track.type == TrackType.MAIN) {
            insertMain(p, placed.track.clips.indexOfFirst { it.id == id } + 1, copy)
        } else {
            add(p, placed.track.type, copy.copy(startMs = placed.end))
        }
    }

    /** Moves one edge of a clip by [deltaMs] of timeline time. */
    fun trim(p: Project, id: String, left: Boolean, deltaMs: Long): Project {
        val placed = p.find(id) ?: return p
        val c = placed.clip
        val speed = if (c.timed) c.speed else 1f
        val minSource = (MIN_MS * speed).toLong().coerceAtLeast(1)
        val isMain = placed.track.type == TrackType.MAIN
        return update(p, id) {
            if (left) {
                var newIn = c.inMs + (deltaMs * speed.toDouble()).toLong()
                if (c.timed) newIn = max(0L, newIn)
                if (!isMain) newIn = max(newIn, c.inMs - (c.startMs * speed.toDouble()).toLong())
                newIn = newIn.coerceAtMost(c.outMs - minSource)
                val shift = ((newIn - c.inMs) / speed).toLong()
                c.copy(inMs = newIn, startMs = if (isMain) c.startMs else max(0L, c.startMs + shift))
            } else {
                var newOut = c.outMs + (deltaMs * speed.toDouble()).toLong()
                if (c.timed) newOut = newOut.coerceAtMost(c.sourceMs)
                c.copy(outMs = max(newOut, c.inMs + minSource))
            }
        }
    }

    /** Moves a free clip to [startMs], opening a new track if it would overlap. */
    fun moveTo(p: Project, id: String, startMs: Long): Project {
        val placed = p.find(id) ?: return p
        if (placed.track.type == TrackType.MAIN) return p
        val moved = placed.clip.copy(startMs = max(0L, startMs))
        val without = p.withTrack(placed.track.id) { t -> t.copy(clips = t.clips.filter { it.id != id }) }
        val end = moved.startMs + moved.durationMs
        val same = without.tracks.first { it.id == placed.track.id }
        val fits = same.clips.none { moved.startMs < it.startMs + it.durationMs && end > it.startMs }
        val result = if (fits) {
            without.withTrack(same.id) { it.copy(clips = (it.clips + moved).sortedBy { c -> c.startMs }) }
        } else {
            add(without, placed.track.type, moved)
        }
        return result.prune()
    }

    fun reorderMain(p: Project, id: String, newIndex: Int): Project = p.withTrack(p.main.id) { t ->
        val list = t.clips.toMutableList()
        val from = list.indexOfFirst { it.id == id }
        if (from < 0) return@withTrack t
        val clip = list.removeAt(from)
        list.add(newIndex.coerceIn(0, list.size), clip)
        t.copy(clips = list)
    }

    /** Splits a video at [atMs] and holds [image] there for [holdMs]. */
    fun freeze(p: Project, id: String, atMs: Long, image: Clip, holdMs: Long = 2000): Project {
        val placed = p.find(id) ?: return p
        val local = (atMs - placed.start).coerceIn(0, placed.clip.durationMs)
        val c = placed.clip
        val still = image.copy(
            inMs = 0, outMs = holdMs, transform = c.transformAt(c.sourceAt(local)), crop = c.crop,
            turns = c.turns, flipH = c.flipH, flipV = c.flipV, adjust = c.adjust, chroma = c.chroma,
        )
        val split = split(p, id, atMs)
        if (placed.track.type != TrackType.MAIN) return add(split, TrackType.OVERLAY, still.copy(startMs = placed.start + local))
        val index = split.main.clips.indexOfFirst { it.id == id }
        val at = if (local < MIN_MS) index else index + 1
        return insertMain(split, at, still)
    }
}
