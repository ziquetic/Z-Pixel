package com.ziquetic.zpixel.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ziquetic.zpixel.model.Adjust
import com.ziquetic.zpixel.model.Chroma
import com.ziquetic.zpixel.model.Clip
import com.ziquetic.zpixel.model.Crop
import com.ziquetic.zpixel.model.Edit
import com.ziquetic.zpixel.model.TextSpec
import com.ziquetic.zpixel.model.TrackType
import com.ziquetic.zpixel.model.Transform
import com.ziquetic.zpixel.model.Transition
import com.ziquetic.zpixel.model.TransitionType
import com.ziquetic.zpixel.model.aspect
import com.ziquetic.zpixel.model.main
import com.ziquetic.zpixel.model.ratios
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

private val builtInPresets = linkedMapOf(
    "None" to Adjust(),
    "Cinematic" to Adjust(contrast = 1.18f, saturation = 0.85f, temperature = -0.2f),
    "Warm" to Adjust(brightness = 0.02f, saturation = 1.1f, temperature = 0.5f),
    "Cool" to Adjust(temperature = -0.55f),
    "Vivid" to Adjust(contrast = 1.1f, saturation = 1.45f),
    "B&W" to Adjust(contrast = 1.15f, saturation = 0f),
)

private fun percent(v: Float) = "${Math.round(v * 100)}%"

@Composable
private fun LabeledSlider(
    model: EditorModel,
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    text: String,
    onChange: (Float) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, color = Muted, modifier = Modifier.width(78.dp))
        Slider(
            value.coerceIn(range), onChange, Modifier.weight(1f),
            valueRange = range, onValueChangeFinished = { model.end() },
        )
        Text(text, fontSize = 12.sp, modifier = Modifier.width(52.dp).padding(start = 8.dp))
    }
}

@Composable
private fun Swatches(colors: List<Int>, selected: Int, onPick: (Int) -> Unit) {
    ChipRow {
        colors.forEach { c ->
            Box(
                Modifier.size(30.dp).clip(CircleShape).background(if (c == 0) Surface2 else Color(c))
                    .border(if (c == selected) 3.dp else 1.dp, if (c == selected) Accent else Color(0x55FFFFFF), CircleShape)
                    .clickable { onPick(c) },
                contentAlignment = Alignment.Center,
            ) { if (c == 0) Text("✕", fontSize = 12.sp) }
        }
    }
}

@Composable
fun PanelHost(model: EditorModel, panel: Panel, onPickLut: () -> Unit, onPickFont: () -> Unit, modifier: Modifier) {
    val placed = model.selected
    val clip = placed?.clip
    Column(modifier.fillMaxWidth().background(Surface1)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(panel.name.lowercase().replaceFirstChar { it.uppercase() }, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            IconButton({ model.end(); model.panel = null }) { Icon(Icons.Filled.Check, "Done", tint = Accent) }
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 10.dp)) {
            if (panel == Panel.CANVAS) {
                ChipRow {
                    ratios.forEach { r ->
                        Chip(if (r == "original") "Original" else r, model.project.ratio == r) { model.commit(model.project.copy(ratio = r)) }
                    }
                }
            } else if (clip == null) {
                Text("Select a clip on the timeline", color = Muted)
            } else {
                when (panel) {
                    Panel.SPEED -> SpeedPanel(model, clip)
                    Panel.VOLUME -> VolumePanel(model, clip)
                    Panel.CROP -> CropPanel(model, clip)
                    Panel.TRANSFORM -> TransformPanel(model, clip)
                    Panel.KEYFRAME -> KeyframePanel(model, clip)
                    Panel.FILTER -> FilterPanel(model, clip, onPickLut)
                    Panel.CHROMA -> ChromaPanel(model, clip)
                    Panel.TRANSITION -> TransitionPanel(model, clip)
                    Panel.TEXT -> TextPanel(model, clip, onPickFont)
                    Panel.CANVAS -> Unit
                }
            }
        }
    }
}

@Composable
private fun SpeedPanel(model: EditorModel, clip: Clip) {
    if (!clip.timed) {
        Text("Speed applies to video and audio clips", color = Muted)
        return
    }
    LabeledSlider(model, "Speed", log10(clip.speed), -1f..1f, String.format(Locale.US, "%.2fx", clip.speed)) { v ->
        val speed = (Math.round(10f.pow(v) * 20) / 20f).coerceIn(0.1f, 10f)
        model.liveChange { it.copy(speed = speed) }
    }
    ChipRow {
        listOf(0.1f, 0.25f, 0.5f, 1f, 1.5f, 2f, 4f, 10f).forEach { s ->
            Chip("${if (s == s.toInt().toFloat()) s.toInt().toString() else s.toString()}x", clip.speed == s) {
                model.change { it.copy(speed = s) }
            }
        }
    }
    Text("New length: ${formatTime(clip.durationMs)}", color = Muted, fontSize = 12.sp)
}

@Composable
private fun VolumePanel(model: EditorModel, clip: Clip) {
    LabeledSlider(model, "Volume", clip.volume, 0f..2f, percent(clip.volume)) { v -> model.liveChange { it.copy(volume = v) } }
    LabeledSlider(model, "Fade in", clip.fadeInMs / 1000f, 0f..5f, String.format(Locale.US, "%.1fs", clip.fadeInMs / 1000f)) { v ->
        model.liveChange { it.copy(fadeInMs = (v * 1000).toLong()) }
    }
    LabeledSlider(model, "Fade out", clip.fadeOutMs / 1000f, 0f..5f, String.format(Locale.US, "%.1fs", clip.fadeOutMs / 1000f)) { v ->
        model.liveChange { it.copy(fadeOutMs = (v * 1000).toLong()) }
    }
    val track = model.selected?.track ?: return
    ChipRow {
        Chip(if (track.muted) "Track muted" else "Mute whole track", track.muted) {
            model.commit(model.project.copy(tracks = model.project.tracks.map { if (it.id == track.id) it.copy(muted = !it.muted) else it }))
        }
    }
    Text("Volume above 100% is applied in the exported video.", color = Muted, fontSize = 11.sp)
}

@Composable
private fun CropPanel(model: EditorModel, clip: Clip) {
    ChipRow {
        Chip("Rotate 90°", false) { model.change { it.copy(turns = (it.turns + 1) % 4) } }
        Chip("Flip ↔", clip.flipH) { model.change { it.copy(flipH = !it.flipH) } }
        Chip("Flip ↕", clip.flipV) { model.change { it.copy(flipV = !it.flipV) } }
        Chip("Reset", false) { model.change { it.copy(crop = Crop(), turns = 0, flipH = false, flipV = false) } }
    }
    val c = clip.crop
    LabeledSlider(model, "Left", c.l, 0f..0.45f, percent(c.l)) { v -> model.liveChange { it.copy(crop = it.crop.copy(l = v)) } }
    LabeledSlider(model, "Right", c.r, 0f..0.45f, percent(c.r)) { v -> model.liveChange { it.copy(crop = it.crop.copy(r = v)) } }
    LabeledSlider(model, "Top", c.t, 0f..0.45f, percent(c.t)) { v -> model.liveChange { it.copy(crop = it.crop.copy(t = v)) } }
    LabeledSlider(model, "Bottom", c.b, 0f..0.45f, percent(c.b)) { v -> model.liveChange { it.copy(crop = it.crop.copy(b = v)) } }
}

/** Scale at which a fitted clip covers the whole canvas. */
private fun fillScale(model: EditorModel, clip: Clip): Float {
    if (clip.width <= 0 || clip.height <= 0) return 1f
    var w = clip.width * (1 - clip.crop.l - clip.crop.r)
    var h = clip.height * (1 - clip.crop.t - clip.crop.b)
    if (clip.turns % 2 != 0) w = h.also { h = w }
    val ratio = (w / h) / model.project.aspect()
    return max(ratio, 1f / ratio)
}

@Composable
private fun TransformPanel(model: EditorModel, clip: Clip) {
    // Reading the position keeps the sliders in step with animated values.
    model.preview.positionMs
    val t = clip.transformAt(model.sourceNow())
    ChipRow {
        Chip("Fit", false) { model.transform({ Transform() }, false) }
        Chip("Fill", false) { model.transform({ Transform(scale = fillScale(model, clip)) }, false) }
        listOf("PiP ↖" to (-1 to -1), "PiP ↗" to (1 to -1), "PiP ↙" to (-1 to 1), "PiP ↘" to (1 to 1)).forEach { (label, side) ->
            Chip(label, false) { model.transform({ Transform(x = side.first * 0.25f, y = side.second * 0.25f, scale = 0.4f) }, false) }
        }
    }
    LabeledSlider(model, "Size", t.scale, 0.05f..4f, percent(t.scale)) { v -> model.transform({ it.copy(scale = v) }, true) }
    LabeledSlider(model, "Position X", t.x, -1f..1f, percent(t.x)) { v -> model.transform({ it.copy(x = v) }, true) }
    LabeledSlider(model, "Position Y", t.y, -1f..1f, percent(t.y)) { v -> model.transform({ it.copy(y = v) }, true) }
    LabeledSlider(model, "Rotation", t.rotation, -180f..180f, "${t.rotation.toInt()}°") { v -> model.transform({ it.copy(rotation = v) }, true) }
    LabeledSlider(model, "Opacity", t.opacity, 0f..1f, percent(t.opacity)) { v -> model.transform({ it.copy(opacity = v) }, true) }
}

@Composable
private fun KeyframePanel(model: EditorModel, clip: Clip) {
    Text("${clip.keyframes.size} keyframes", fontSize = 13.sp)
    Text(
        "Add a keyframe, move the playhead, then drag or pinch the clip on the preview.",
        color = Muted, fontSize = 12.sp,
    )
    ChipRow {
        Chip("◆ Add", false) {
            val at = model.sourceNow()
            model.change { it.withKeyframe(at, it.transformAt(at)) }
        }
        Chip("Remove here", false) {
            val at = model.sourceNow()
            model.change { c -> c.copy(keyframes = c.keyframes.filter { abs(it.atMs - at) > 150 }) }
        }
        Chip("Clear all", false) {
            val at = model.sourceNow()
            model.change { it.copy(transform = it.transformAt(at), keyframes = emptyList()) }
        }
    }
}

@Composable
private fun FilterPanel(model: EditorModel, clip: Clip, onPickLut: () -> Unit) {
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(model.store.presets()) }
    val a = clip.adjust
    ChipRow {
        (builtInPresets + saved).forEach { (name, preset) -> Chip(name, a == preset) { model.change { it.copy(adjust = preset) } } }
        Chip("+ Save preset", false) { saving = true }
    }
    fun set(f: (Adjust) -> Adjust) = model.liveChange { it.copy(adjust = f(it.adjust)) }
    LabeledSlider(model, "Brightness", a.brightness, -0.5f..0.5f, percent(a.brightness)) { v -> set { it.copy(brightness = v) } }
    LabeledSlider(model, "Contrast", a.contrast, 0.5f..1.8f, percent(a.contrast)) { v -> set { it.copy(contrast = v) } }
    LabeledSlider(model, "Saturation", a.saturation, 0f..2f, percent(a.saturation)) { v -> set { it.copy(saturation = v) } }
    LabeledSlider(model, "Warmth", a.temperature, -1f..1f, percent(a.temperature)) { v -> set { it.copy(temperature = v) } }
    ChipRow {
        Chip("Import LUT (.cube)", false, onClick = onPickLut)
        if (a.lut.isNotEmpty()) Chip("Remove LUT", true) { model.change { it.copy(adjust = it.adjust.copy(lut = "")) } }
    }
    if (a.lut.isNotEmpty()) {
        LabeledSlider(model, "LUT amount", a.lutMix, 0f..1f, percent(a.lutMix)) { v -> set { it.copy(lutMix = v) } }
    }
    if (saving) RenameDialog("My preset", { saving = false }) { name ->
        if (name.isNotBlank()) {
            model.store.savePreset(name.trim(), a)
            saved = model.store.presets()
        }
    }
}

@Composable
private fun ChromaPanel(model: EditorModel, clip: Clip) {
    val key = clip.chroma
    ChipRow {
        Chip("Off", key == null) { model.change { it.copy(chroma = null) } }
        Chip("Green screen", key?.color == 0xFF00FF00.toInt()) { model.change { it.copy(chroma = Chroma()) } }
        Chip("Blue screen", key?.color == 0xFF0000FF.toInt()) { model.change { it.copy(chroma = Chroma(color = 0xFF0000FF.toInt())) } }
    }
    if (key == null) {
        Text("Place this clip on an overlay track to show another video behind it.", color = Muted, fontSize = 12.sp)
        return
    }
    LabeledSlider(model, "Strength", key.similarity, 0.05f..0.6f, percent(key.similarity)) { v ->
        model.liveChange { it.copy(chroma = it.chroma?.copy(similarity = v)) }
    }
    LabeledSlider(model, "Softness", key.smoothness, 0f..0.3f, percent(key.smoothness)) { v ->
        model.liveChange { it.copy(chroma = it.chroma?.copy(smoothness = v)) }
    }
}

@Composable
private fun TransitionPanel(model: EditorModel, clip: Clip) {
    val index = model.project.main.clips.indexOfFirst { it.id == clip.id }
    if (model.selected?.track?.type != TrackType.MAIN || index < 1) {
        Text("Tap the button between two main-track clips", color = Muted)
        return
    }
    val current = clip.transition
    ChipRow {
        Chip("None", current == null) { model.change { it.copy(transition = null) } }
        TransitionType.entries.forEach { type ->
            Chip(type.label, current?.type == type) { model.change { it.copy(transition = Transition(type, current?.durationMs ?: 600)) } }
        }
    }
    if (current != null) {
        LabeledSlider(model, "Length", current.durationMs / 1000f, 0.2f..2f, String.format(Locale.US, "%.1fs", current.durationMs / 1000f)) { v ->
            model.liveChange { it.copy(transition = current.copy(durationMs = (v * 1000).toLong())) }
        }
    }
    ChipRow {
        Chip("Apply to all", false) {
            var next = model.project
            next.main.clips.drop(1).forEach { c -> next = Edit.update(next, c.id) { it.copy(transition = current) } }
            model.commit(next)
        }
    }
}

@Composable
private fun TextPanel(model: EditorModel, clip: Clip, onPickFont: () -> Unit) {
    val spec = clip.text ?: return
    // Typing is one undo step, closed when the panel goes away.
    DisposableEffect(clip.id) { onDispose { model.end() } }
    fun set(f: (TextSpec) -> TextSpec) = model.change { it.copy(text = it.text?.let(f)) }

    OutlinedTextField(
        spec.text, { value -> model.liveChange { it.copy(text = it.text?.copy(text = value)) } },
        Modifier.fillMaxWidth(), maxLines = 3, label = { Text("Text") },
    )
    LabeledSlider(model, "Size", spec.size, 24f..220f, "${spec.size.toInt()}") { v ->
        model.liveChange { it.copy(text = it.text?.copy(size = v)) }
    }
    Text("Colour", color = Muted, fontSize = 12.sp)
    Swatches(
        listOf(-1, 0xFF000000.toInt(), 0xFF8B5CF6.toInt(), 0xFFFFD54A.toInt(), 0xFFFF5252.toInt(), 0xFF40C4FF.toInt(), 0xFF69F0AE.toInt()),
        spec.color,
    ) { c -> set { it.copy(color = c) } }
    Text("Background", color = Muted, fontSize = 12.sp)
    Swatches(listOf(0, 0x99000000.toInt(), -1, 0xFF8B5CF6.toInt()), spec.background) { c -> set { it.copy(background = c) } }
    ChipRow {
        Chip("Bold", spec.bold) { set { it.copy(bold = !it.bold) } }
        Chip("Import font", spec.font.isNotEmpty(), onClick = onPickFont)
        Chip("Default font", spec.font.isEmpty()) { set { it.copy(font = "") } }
    }
}
