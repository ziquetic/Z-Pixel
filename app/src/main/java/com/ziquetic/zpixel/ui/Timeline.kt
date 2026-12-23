package com.ziquetic.zpixel.ui

import android.content.Context
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.ziquetic.zpixel.data.Media
import com.ziquetic.zpixel.engine.waveform
import com.ziquetic.zpixel.model.Clip
import com.ziquetic.zpixel.model.ClipKind
import com.ziquetic.zpixel.model.Edit
import com.ziquetic.zpixel.model.Placed
import com.ziquetic.zpixel.model.Project
import com.ziquetic.zpixel.model.TrackType
import com.ziquetic.zpixel.model.find
import com.ziquetic.zpixel.model.main
import com.ziquetic.zpixel.model.placed
import com.ziquetic.zpixel.model.transitionMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Loads filmstrip frames and waveforms in the background and caches them. */
private class Thumbs(private val context: Context, private val scope: CoroutineScope) {
    var version by mutableIntStateOf(0)
        private set
    private val frames = LruCache<String, ImageBitmap>(240)
    private val waves = HashMap<String, FloatArray>()
    private val pending = HashSet<String>()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val io = Dispatchers.IO.limitedParallelism(2)

    fun frame(clip: Clip, second: Long, height: Int): ImageBitmap? {
        val key = "${clip.uri}|$second|$height"
        frames.get(key)?.let { return it }
        if (pending.add(key)) scope.launch {
            val bitmap = withContext(io) { Media.thumbnail(context, clip, second * 1000, height) }
            if (bitmap != null) {
                frames.put(key, bitmap.asImageBitmap())
                pending.remove(key)
                version++
            }
        }
        return null
    }

    fun wave(clip: Clip): FloatArray? {
        waves[clip.uri]?.let { return it }
        if (pending.add("wave|${clip.uri}")) scope.launch {
            waves[clip.uri] = withContext(io) { waveform(context, clip.uri, clip.sourceMs) }
            version++
        }
        return null
    }
}

private class Lane(val trackId: String, val type: TrackType, val top: Float, val height: Float)
private class Box2(val placed: Placed, val rect: Rect)

/** Positions of everything on screen, shared by drawing and hit testing. */
private class Layout(
    val project: Project,
    density: Density,
    val width: Float,
    position: Long,
    dpPerSecond: Float,
    scrollY: Float,
) {
    val unit = with(density) { 1.dp.toPx() }
    val pxPerMs = dpPerSecond * unit / 1000f
    val ruler = 24 * unit
    val origin = width / 2f - position * pxPerMs
    fun x(ms: Long) = origin + ms * pxPerMs

    val lanes: List<Lane>
    val boxes: List<Box2>
    val contentHeight: Float

    init {
        val order = project.tracks.filter { it.type == TrackType.ADJUST } +
            project.tracks.filter { it.type == TrackType.TEXT }.reversed() +
            project.tracks.filter { it.type == TrackType.OVERLAY }.reversed() +
            project.tracks.filter { it.type == TrackType.MAIN } +
            project.tracks.filter { it.type == TrackType.AUDIO }
        var y = ruler + 6 * unit - scrollY
        lanes = order.map { track ->
            val h = unit * when (track.type) {
                TrackType.MAIN -> 56
                TrackType.OVERLAY -> 40
                TrackType.AUDIO -> 36
                TrackType.TEXT -> 30
                TrackType.ADJUST -> 26
            }
            Lane(track.id, track.type, y, h).also { y += h + 5 * unit }
        }
        contentHeight = y + scrollY + 44 * unit
        val byId = lanes.associateBy { it.trackId }
        boxes = project.placed().map { p ->
            val lane = byId.getValue(p.track.id)
            Box2(p, Rect(x(p.start), lane.top, x(p.end), lane.top + lane.height))
        }
    }

    val mainLane = lanes.first { it.type == TrackType.MAIN }
    private val mainEnd = boxes.filter { it.placed.track.type == TrackType.MAIN }.maxOfOrNull { it.rect.right } ?: x(0)
    val addButton = Rect(Offset(mainEnd + 6 * unit, mainLane.top + 10 * unit), Size(36 * unit, 36 * unit))
    val audioHint: Rect? = if (project.tracks.any { it.type == TrackType.AUDIO }) null else {
        val top = lanes.last().let { it.top + it.height } + 5 * unit
        Rect(x(0), top, max(mainEnd, x(0) + 160 * unit), top + 30 * unit)
    }

    /** Buttons between touching main clips, keyed by the clip that follows. */
    fun transitions(): List<Pair<Placed, Offset>> {
        val main = boxes.filter { it.placed.track.type == TrackType.MAIN }
        return main.drop(1).mapIndexed { i, box ->
            val overlap = transitionMs(main[i].placed.clip, box.placed.clip)
            box.placed to Offset(box.rect.left + overlap * pxPerMs / 2, mainLane.top + mainLane.height / 2)
        }
    }
}

private sealed interface Hit {
    data class Handle(val placed: Placed, val left: Boolean) : Hit
    data class Body(val placed: Placed) : Hit
    data class Transition(val placed: Placed) : Hit
    data object Add : Hit
    data object AddAudio : Hit
    data object Empty : Hit
}

private fun Layout.hit(at: Offset, selected: String?): Hit {
    if (at.y < ruler) return Hit.Empty
    boxes.firstOrNull { it.placed.clip.id == selected }?.let {
        val r = it.rect
        if (at.y in r.top..r.bottom) {
            val inner = min(14 * unit, r.width / 4)
            if (at.x in (r.left - 24 * unit)..(r.left + inner)) return Hit.Handle(it.placed, true)
            if (at.x in (r.right - inner)..(r.right + 24 * unit)) return Hit.Handle(it.placed, false)
        }
    }
    transitions().firstOrNull { (at - it.second).getDistance() < 14 * unit }?.let { return Hit.Transition(it.first) }
    boxes.lastOrNull { it.rect.contains(at) }?.let { return Hit.Body(it.placed) }
    if (addButton.inflate(6 * unit).contains(at)) return Hit.Add
    if (audioHint?.contains(at) == true) return Hit.AddAudio
    return Hit.Empty
}

private enum class Drag { SCRUB, SCROLL, TRIM, MOVE, ZOOM }

@Composable
fun Timeline(model: EditorModel, modifier: Modifier, onAddMedia: () -> Unit, onAddAudio: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val thumbs = remember { Thumbs(context.applicationContext, scope) }
    var zoom by remember { mutableFloatStateOf(56f) }
    var scrollY by remember { mutableFloatStateOf(0f) }
    var lifted by remember { mutableStateOf<Pair<String, Float>?>(null) }
    val addMedia by rememberUpdatedState(onAddMedia)
    val addAudio by rememberUpdatedState(onAddAudio)
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val fling = remember { arrayOf<Job?>(null) }

    Canvas(
        modifier.pointerInput(Unit) {
            fun layout() = Layout(model.project, this, size.width.toFloat(), model.preview.positionMs, zoom, scrollY)

            awaitEachGesture {
                val down = awaitFirstDown()
                fling[0]?.cancel()
                val start = layout()
                val hit = start.hit(down.position, model.selectedId)
                val base = model.project
                val startPosition = model.preview.positionMs
                val velocity = VelocityTracker()
                var scrubTo = startPosition.toDouble()
                var total = Offset.Zero
                var drag: Drag? = null
                var moveStart = 0L

                while (true) {
                    val waiting = drag == null && hit is Hit.Body
                    val event = if (waiting) {
                        val left = viewConfiguration.longPressTimeoutMillis - (currentEvent.changes.first().uptimeMillis - down.uptimeMillis)
                        withTimeoutOrNull(max(1L, left)) { awaitPointerEvent() }
                    } else {
                        awaitPointerEvent()
                    }
                    if (event == null) {
                        // Long press lifts the clip so it can be moved.
                        val placed = (hit as Hit.Body).placed
                        drag = Drag.MOVE
                        moveStart = placed.start
                        model.preview.pause()
                        model.selectedId = placed.clip.id
                        model.panel = null
                        if (placed.track.type != TrackType.MAIN) model.begin()
                        lifted = placed.clip.id to 0f
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        continue
                    }
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    if (pressed.size >= 2) {
                        if (drag == null || drag == Drag.SCRUB) drag = Drag.ZOOM
                        if (drag == Drag.ZOOM) zoom = (zoom * event.calculateZoom()).coerceIn(6f, 400f)
                        pressed.forEach { it.consume() }
                        continue
                    }
                    if (drag == Drag.ZOOM) continue
                    val change = pressed.first()
                    val delta = change.positionChange()
                    total += delta
                    velocity.addPosition(change.uptimeMillis, change.position)

                    if (drag == null && total.getDistance() > viewConfiguration.touchSlop) {
                        drag = when {
                            hit is Hit.Handle && abs(total.x) >= abs(total.y) -> Drag.TRIM
                            abs(total.x) >= abs(total.y) -> Drag.SCRUB
                            else -> Drag.SCROLL
                        }
                        model.preview.pause()
                        if (drag == Drag.TRIM) model.begin()
                    }
                    when (drag) {
                        Drag.SCRUB -> {
                            scrubTo = (scrubTo - delta.x / start.pxPerMs).coerceIn(0.0, model.preview.durationMs.toDouble())
                            model.preview.seek(scrubTo.toLong(), true)
                        }
                        Drag.SCROLL -> {
                            val limit = max(0f, layout().contentHeight - size.height)
                            scrollY = (scrollY - delta.y).coerceIn(0f, limit)
                        }
                        Drag.TRIM -> {
                            val handle = hit as Hit.Handle
                            val id = handle.placed.clip.id
                            val next = Edit.trim(base, id, handle.left, (total.x / start.pxPerMs).toLong())
                            model.live(next)
                            // On the magnetic track, move the playhead so the left handle follows the finger.
                            if (handle.left && handle.placed.track.type == TrackType.MAIN) {
                                val shrunk = handle.placed.clip.durationMs - (next.find(id)?.clip?.durationMs ?: 0L)
                                model.preview.seek(startPosition - shrunk, true)
                            }
                        }
                        Drag.MOVE -> {
                            val placed = (hit as Hit.Body).placed
                            val id = placed.clip.id
                            if (placed.track.type == TrackType.MAIN) {
                                lifted = id to total.x
                            } else {
                                var target = moveStart + (total.x / start.pxPerMs).toLong()
                                val length = placed.clip.durationMs
                                val edges = base.placed().filter { it.clip.id != id }.flatMap { listOf(it.start, it.end) } +
                                    listOf(0L, startPosition)
                                val near = (8 * start.unit / start.pxPerMs).toLong()
                                edges.firstOrNull { abs(it - target) < near }?.let { target = it }
                                    ?: edges.firstOrNull { abs(it - target - length) < near }?.let { target = it - length }
                                model.live(Edit.moveTo(base, id, target))
                            }
                        }
                        else -> Unit
                    }
                    if (drag != null) change.consume()
                }

                when (drag) {
                    null -> when (hit) {
                        is Hit.Body -> {
                            if (model.selectedId != hit.placed.clip.id) model.panel = null
                            model.selectedId = hit.placed.clip.id
                        }
                        is Hit.Handle -> Unit
                        is Hit.Transition -> {
                            model.selectedId = hit.placed.clip.id
                            model.panel = Panel.TRANSITION
                        }
                        Hit.Add -> addMedia()
                        Hit.AddAudio -> addAudio()
                        Hit.Empty -> {
                            model.selectedId = null
                            model.panel = null
                        }
                    }
                    Drag.TRIM -> {
                        model.end()
                        model.preview.seek(model.preview.positionMs)
                    }
                    Drag.MOVE -> {
                        val placed = (hit as Hit.Body).placed
                        if (placed.track.type == TrackType.MAIN) {
                            val centre = placed.start + placed.clip.durationMs / 2 + (total.x / start.pxPerMs).toLong()
                            val index = base.placed().count {
                                it.track.type == TrackType.MAIN && it.clip.id != placed.clip.id && (it.start + it.end) / 2 < centre
                            }
                            model.commit(Edit.reorderMain(base, placed.clip.id, index))
                        } else {
                            model.end()
                        }
                        lifted = null
                    }
                    Drag.SCRUB -> {
                        val speed = -velocity.calculateVelocity().x / start.pxPerMs
                        fling[0] = scope.launch {
                            AnimationState(scrubTo.toFloat(), speed).animateDecay(exponentialDecay(frictionMultiplier = 1.6f)) {
                                model.preview.seek(value.toLong(), true)
                                if (value <= 0f || value >= model.preview.durationMs) cancelAnimation()
                            }
                            model.preview.seek(model.preview.positionMs)
                        }
                    }
                    else -> Unit
                }
            }
        },
    ) {
        thumbs.version
        val l = Layout(model.project, this, size.width, model.preview.positionMs, zoom, scrollY)
        drawRuler(l, paint)
        clipRect(top = l.ruler) {
            val selected = model.selectedId
            val up = lifted
            for (box in l.boxes.sortedBy { if (it.placed.clip.id == up?.first) 1 else 0 }) {
                val shift = if (box.placed.clip.id == up?.first) up.second else 0f
                val rect = box.rect.translate(shift, 0f)
                if (rect.right < 0 || rect.left > size.width || rect.bottom < 0 || rect.top > size.height) continue
                drawClip(l, box.placed, rect, thumbs, paint, box.placed.clip.id == selected)
            }
            for ((placed, at) in l.transitions()) {
                if (placed.clip.id == selected) continue
                val s = 9 * l.unit
                val active = placed.clip.transition != null
                drawRoundRect(if (active) Accent else Color.White, at - Offset(s, s), Size(s * 2, s * 2), CornerRadius(4 * l.unit))
                val ink = if (active) Color.White else Color.Black
                drawLine(ink, at - Offset(s / 2, 0f), at + Offset(s / 2, 0f), 2 * l.unit)
                if (!active) drawLine(ink, at - Offset(0f, s / 2), at + Offset(0f, s / 2), 2 * l.unit)
            }
            val add = l.addButton
            drawRoundRect(Color.White, add.topLeft, add.size, CornerRadius(8 * l.unit))
            drawLine(Color.Black, add.center - Offset(8 * l.unit, 0f), add.center + Offset(8 * l.unit, 0f), 2.5f * l.unit)
            drawLine(Color.Black, add.center - Offset(0f, 8 * l.unit), add.center + Offset(0f, 8 * l.unit), 2.5f * l.unit)
            l.audioHint?.let {
                drawRoundRect(Surface2, it.topLeft, it.size, CornerRadius(7 * l.unit))
                label("♪  Add audio", it.left + 10 * l.unit, it.center.y, paint, 12 * l.unit, 0xFF9A96AB.toInt())
            }
        }
        val c = size.width / 2
        drawLine(Color.White, Offset(c, 4 * l.unit), Offset(c, size.height), 2 * l.unit)
        drawCircle(Color.White, 4 * l.unit, Offset(c, 6 * l.unit))
    }
}

private fun DrawScope.label(text: String, x: Float, centreY: Float, paint: Paint, size: Float, color: Int) {
    paint.textSize = size
    paint.color = color
    drawIntoCanvas { it.nativeCanvas.drawText(text, x, centreY + size * 0.35f, paint) }
}

private fun DrawScope.drawRuler(l: Layout, paint: Paint) {
    val step = longArrayOf(100, 200, 500, 1000, 2000, 5000, 10000, 30000, 60000, 300000)
        .firstOrNull { it * l.pxPerMs >= 62 * l.unit } ?: 600000L
    var t = max(0L, (-l.origin / l.pxPerMs).toLong() / step * step)
    while (l.x(t) < size.width) {
        val x = l.x(t)
        val text = if (step < 1000) String.format(Locale.US, "%.1fs", t / 1000f) else formatTime(t, false)
        label(text, x - 12 * l.unit, 12 * l.unit, paint, 10 * l.unit, 0xFF9A96AB.toInt())
        drawCircle(Color(0x559A96AB), 1.5f * l.unit, Offset(x + step * l.pxPerMs / 2, 12 * l.unit))
        t += step
    }
}

private fun DrawScope.drawClip(l: Layout, p: Placed, rect: Rect, thumbs: Thumbs, paint: Paint, selected: Boolean) {
    val clip = p.clip
    val u = l.unit
    val body = Rect(rect.left + 0.5f * u, rect.top, max(rect.left + 2 * u, rect.right - 0.5f * u), rect.bottom)
    val color = when (clip.kind) {
        ClipKind.VIDEO, ClipKind.IMAGE -> Color(0xFF2A2540)
        ClipKind.AUDIO -> Color(0xFF12483F)
        ClipKind.TEXT -> Color(0xFF6D3FD1)
        ClipKind.ADJUST -> Color(0xFF7A5A16)
    }
    drawRoundRect(color, body.topLeft, body.size, CornerRadius(6 * u))

    clipRect(body.left, body.top, body.right, body.bottom) {
        val from = max(body.left, 0f)
        val to = min(body.right, size.width)
        when (clip.kind) {
            ClipKind.VIDEO, ClipKind.IMAGE -> {
                val h = body.height.toInt()
                val aspect = if (clip.height > 0) clip.width.toFloat() / clip.height else 1f
                val tile = (h * aspect.coerceIn(0.6f, 1.8f)).toInt().coerceAtLeast(8)
                var i = ((from - body.left) / tile).toInt()
                while (body.left + i * tile < to) {
                    val local = (i * tile / l.pxPerMs).toLong().coerceIn(0, clip.durationMs)
                    val second = if (clip.kind == ClipKind.IMAGE) 0L else clip.sourceAt(local) / 1000
                    thumbs.frame(clip, second, h)?.let { image ->
                        // Centre-crop the frame into its tile.
                        val w = min(image.width, max(1, tile * image.height / max(1, h)))
                        drawImage(
                            image,
                            srcOffset = IntOffset((image.width - w) / 2, 0), srcSize = IntSize(w, image.height),
                            dstOffset = IntOffset((body.left + i * tile).toInt(), body.top.toInt()), dstSize = IntSize(tile, h),
                        )
                    }
                    i++
                }
            }
            ClipKind.AUDIO -> {
                thumbs.wave(clip)?.let { wave ->
                    var x = body.left + ((from - body.left) / (3 * u)).toInt() * 3 * u
                    while (x < to) {
                        val source = clip.sourceAt(((x - body.left) / l.pxPerMs).toLong())
                        val level = wave.getOrElse((source / 100).toInt()) { 0f }.coerceIn(0.03f, 1f)
                        val half = level * body.height * 0.42f
                        drawLine(Color(0xFF4ADEBB), Offset(x, body.center.y - half), Offset(x, body.center.y + half), 1.8f * u)
                        x += 3 * u
                    }
                }
                label(clip.name, from + 8 * u, body.top + 9 * u, paint, 10 * u, -1)
            }
            ClipKind.TEXT -> label(clip.text?.text?.replace('\n', ' ') ?: "", from + 8 * u, body.center.y, paint, 12 * u, -1)
            ClipKind.ADJUST -> label("Adjustment layer", from + 8 * u, body.center.y, paint, 11 * u, -1)
        }
        val badges = listOfNotNull(
            if (clip.speed != 1f) String.format(Locale.US, "%.1fx", clip.speed) else null,
            if (clip.reversed) "REV" else null,
            if (clip.proxy.isNotEmpty()) "PROXY" else null,
        ).joinToString("  ")
        if (badges.isNotEmpty()) {
            paint.textSize = 10 * u
            val width = paint.measureText(badges)
            val x = from + 16 * u
            drawRoundRect(Color(0xB3000000), Offset(x - 4 * u, body.bottom - 16 * u), Size(width + 8 * u, 14 * u), CornerRadius(4 * u))
            label(badges, x, body.bottom - 9 * u, paint, 10 * u, -1)
        }
    }

    if (!selected) return
    drawRoundRect(Color.White, body.topLeft, body.size, CornerRadius(6 * u), style = Stroke(2 * u))
    for ((x, sign) in listOf(rect.left to -1f, rect.right to 1f)) {
        val left = if (sign < 0) x - 13 * u else x
        drawRoundRect(Color.White, Offset(left, rect.top), Size(13 * u, rect.height), CornerRadius(4 * u))
        drawLine(Color.Black, Offset(left + 6.5f * u, rect.center.y - 7 * u), Offset(left + 6.5f * u, rect.center.y + 7 * u), 2 * u)
    }
    for (key in clip.keyframes) {
        val x = rect.left + clip.localOf(key.atMs) * l.pxPerMs
        if (x < rect.left - 1 || x > rect.right + 1) continue
        val y = rect.bottom - 7 * u
        val diamond = Path().apply {
            moveTo(x, y - 5 * u)
            lineTo(x + 5 * u, y)
            lineTo(x, y + 5 * u)
            lineTo(x - 5 * u, y)
            close()
        }
        drawPath(diamond, Color(0xFFFFD54A))
    }
}
