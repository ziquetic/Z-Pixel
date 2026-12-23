package com.ziquetic.zpixel.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FastRewind
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PictureInPicture
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Timeline as KeyframeIcon
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.ziquetic.zpixel.engine.bitrateFor
import com.ziquetic.zpixel.engine.canEncode
import com.ziquetic.zpixel.model.ClipKind
import com.ziquetic.zpixel.model.TrackType
import com.ziquetic.zpixel.model.aspect
import com.ziquetic.zpixel.model.canvasSize
import com.ziquetic.zpixel.model.main
import kotlin.math.abs

private val anyFile = arrayOf("*/*")
private val visualFiles = arrayOf("video/*", "image/*")
private val soundFiles = arrayOf("audio/*", "video/*")

@Composable
fun EditorScreen(model: EditorModel) {
    val preview = model.preview
    val activity = LocalContext.current as ComponentActivity
    var exporting by remember { mutableStateOf(false) }

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) model.addMedia(it, AddAs.MAIN)
    }
    val overlayPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) model.addMedia(it, AddAs.OVERLAY)
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) model.addMedia(it, AddAs.AUDIO)
    }
    val srtPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::importSubtitles) }
    val lutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::importLut) }
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::importFont) }

    BackHandler {
        when {
            model.panel != null -> {
                model.end()
                model.panel = null
            }
            model.selectedId != null -> model.selectedId = null
            else -> model.close()
        }
    }

    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                preview.pause()
                preview.glView?.onPause()
                model.flush()
            } else if (event == Lifecycle.Event.ON_RESUME) {
                preview.glView?.onResume()
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(model.busy == null, model.pendingTool) {
        if (model.busy == null && model.pendingTool != null) {
            when (model.runPendingTool()) {
                Tool.SUBTITLES -> srtPicker.launch(anyFile)
                Tool.MUSIC -> audioPicker.launch(soundFiles)
                else -> Unit
            }
        }
    }

    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    @Composable
    fun bottom() {
        val panel = model.panel
        if (panel != null) {
            PanelHost(model, panel, { lutPicker.launch(anyFile) }, { fontPicker.launch(anyFile) }, Modifier.heightIn(max = 250.dp))
        } else {
            Toolbar(
                model,
                onAdd = { mediaPicker.launch(visualFiles) },
                onOverlay = { overlayPicker.launch(visualFiles) },
                onAudio = { audioPicker.launch(soundFiles) },
                onSubtitles = { srtPicker.launch(anyFile) },
            )
        }
    }

    @Composable
    fun timeline(modifier: Modifier) {
        Timeline(model, modifier, { mediaPicker.launch(visualFiles) }, { audioPicker.launch(soundFiles) })
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Night).safeDrawingPadding()) {
        if (maxWidth > maxHeight && !typing) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f)) {
                    TopBar(model) { exporting = true }
                    PreviewArea(model, Modifier.weight(1f))
                    Transport(model)
                }
                Column(Modifier.weight(1.1f)) {
                    timeline(Modifier.weight(1f).fillMaxWidth())
                    bottom()
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                TopBar(model) { exporting = true }
                PreviewArea(model, Modifier.weight(1f))
                Transport(model)
                if (!typing) timeline(Modifier.fillMaxWidth().height(if (model.panel == null) 236.dp else 140.dp))
                bottom()
            }
        }
    }

    if (exporting) ExportDialog(model) { exporting = false }
}

@Composable
private fun TopBar(model: EditorModel, onExport: () -> Unit) {
    var renaming by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(model::close) { Icon(Icons.Filled.Close, "Close editor") }
        Text(
            model.project.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp,
            modifier = Modifier.weight(1f).clickable { renaming = true },
        )
        val ratio = model.project.ratio
        Chip(if (ratio == "original") "Original" else ratio, false, Modifier.padding(horizontal = 8.dp)) { model.panel = Panel.CANVAS }
        Text(
            "Export", fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
            modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(AccentBrush).clickable {
                model.preview.pause()
                onExport()
            }.padding(horizontal = 18.dp, vertical = 8.dp),
        )
    }
    if (renaming) RenameDialog(model.project.name, { renaming = false }) { model.rename(model.project.id, it) }
}

@Composable
private fun PreviewArea(model: EditorModel, modifier: Modifier) {
    val preview = model.preview
    BoxWithConstraints(modifier.fillMaxWidth().background(Color.Black), contentAlignment = Alignment.Center) {
        val aspect = model.project.aspect().coerceIn(0.25f, 4f)
        val width = if (maxWidth > maxHeight * aspect) maxHeight * aspect else maxWidth
        Box(Modifier.size(width, width / aspect)) {
            AndroidView(
                factory = { preview.createView(it) },
                modifier = Modifier.fillMaxSize(),
                onRelease = { if (preview.glView === it) preview.detach() },
            )
            // Tap plays or pauses; drag, pinch and twist move the selected layer.
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown()
                        val target = model.selected?.takeIf {
                            it.clip.kind != ClipKind.AUDIO && it.clip.kind != ClipKind.ADJUST &&
                                preview.positionMs >= it.start && preview.positionMs <= it.end
                        }
                        val base = target?.clip?.transformAt(model.sourceNow())
                        var pan = Offset.Zero
                        var zoom = 1f
                        var turn = 0f
                        var moved = false
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.none { it.pressed }) break
                            pan += event.calculatePan()
                            zoom *= event.calculateZoom()
                            turn += event.calculateRotation()
                            if (pan.getDistance() > viewConfiguration.touchSlop || abs(zoom - 1) > 0.03f || abs(turn) > 4f) moved = true
                            if (moved && base != null) {
                                preview.pause()
                                var x = base.x + pan.x / size.width
                                var y = base.y + pan.y / size.height
                                var rotation = base.rotation + turn
                                // Snap to the centre and to upright.
                                if (abs(x) < 0.02f) x = 0f
                                if (abs(y) < 0.02f) y = 0f
                                if (abs(rotation) < 3f) rotation = 0f
                                val scale = (base.scale * zoom).coerceIn(0.05f, 8f)
                                model.transform({ it.copy(x = x, y = y, scale = scale, rotation = rotation) }, true)
                                event.changes.forEach { it.consume() }
                            }
                        }
                        if (moved) model.end() else preview.toggle()
                    }
                },
            )
        }
    }
}

@Composable
private fun Transport(model: EditorModel) {
    val preview = model.preview
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(76.dp).padding(start = 8.dp)) {
            Text(formatTime(preview.positionMs), fontSize = 12.sp)
            Text(formatTime(preview.durationMs), fontSize = 11.sp, color = Muted)
        }
        Spacer(Modifier.weight(1f))
        IconButton({ preview.pause(); preview.seek(preview.positionMs - 33) }) { Icon(Icons.Filled.SkipPrevious, "Previous frame") }
        IconButton(preview::toggle) {
            Icon(if (preview.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Play or pause", Modifier.size(34.dp))
        }
        IconButton({ preview.pause(); preview.seek(preview.positionMs + 34) }) { Icon(Icons.Filled.SkipNext, "Next frame") }
        Spacer(Modifier.weight(1f))
        IconButton(model::undo, enabled = model.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo") }
        IconButton(model::redo, enabled = model.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo") }
    }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.clickable(onClick = onClick).width(68.dp).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label, Modifier.size(22.dp))
        Text(label, fontSize = 10.sp, color = Muted, maxLines = 1, modifier = Modifier.padding(top = 5.dp))
    }
}

@Composable
private fun Toolbar(
    model: EditorModel,
    onAdd: () -> Unit,
    onOverlay: () -> Unit,
    onAudio: () -> Unit,
    onSubtitles: () -> Unit,
) {
    val selected = model.selected
    fun open(panel: Panel) {
        model.preview.pause()
        model.panel = panel
    }
    Row(Modifier.fillMaxWidth().background(Surface1).horizontalScroll(rememberScrollState())) {
        if (selected == null) {
            ToolButton(Icons.Outlined.Add, "Add", onAdd)
            ToolButton(Icons.Outlined.ContentCut, "Split", model::split)
            ToolButton(Icons.Outlined.MusicNote, "Music", onAudio)
            ToolButton(Icons.Outlined.TextFields, "Text") { model.addText() }
            ToolButton(Icons.Outlined.ClosedCaption, "Subtitles", onSubtitles)
            ToolButton(Icons.Outlined.PictureInPicture, "Overlay", onOverlay)
            ToolButton(Icons.Outlined.Tune, "Adjust layer", model::addAdjustmentLayer)
            ToolButton(Icons.Outlined.AspectRatio, "Canvas") { open(Panel.CANVAS) }
        } else {
            val clip = selected.clip
            val kind = clip.kind
            val main = selected.track.type == TrackType.MAIN
            ToolButton(Icons.Outlined.ContentCut, "Split", model::split)
            if (kind == ClipKind.TEXT) ToolButton(Icons.Outlined.Edit, "Edit") { open(Panel.TEXT) }
            if (clip.timed) ToolButton(Icons.Outlined.Speed, "Speed") { open(Panel.SPEED) }
            if (clip.timed && clip.hasAudio) ToolButton(Icons.AutoMirrored.Outlined.VolumeUp, "Volume") { open(Panel.VOLUME) }
            if (clip.visual) ToolButton(Icons.Outlined.Crop, "Crop") { open(Panel.CROP) }
            if (clip.visual || kind == ClipKind.TEXT) {
                ToolButton(Icons.Outlined.OpenWith, "Transform") { open(Panel.TRANSFORM) }
                ToolButton(Icons.Outlined.KeyframeIcon, "Keyframe") { open(Panel.KEYFRAME) }
            }
            if (clip.visual || kind == ClipKind.ADJUST) ToolButton(Icons.Outlined.Palette, "Filters") { open(Panel.FILTER) }
            if (clip.visual) ToolButton(Icons.Outlined.Wallpaper, "Green screen") { open(Panel.CHROMA) }
            if (main && model.project.main.clips.indexOfFirst { it.id == clip.id } > 0) {
                ToolButton(Icons.Outlined.SwapHoriz, "Transition") { open(Panel.TRANSITION) }
            }
            if (kind == ClipKind.VIDEO) {
                ToolButton(Icons.Outlined.AcUnit, "Freeze", model::freezeFrame)
                ToolButton(Icons.Outlined.FastRewind, if (clip.reversed) "Unreverse" else "Reverse", model::reverse)
                ToolButton(Icons.Outlined.Bolt, if (clip.proxy.isEmpty()) "Proxy" else "No proxy", model::proxy)
            }
            ToolButton(Icons.Outlined.ContentCopy, "Duplicate", model::duplicate)
            if (main) {
                ToolButton(Icons.AutoMirrored.Filled.ArrowBack, "Move left") { model.move(-1) }
                ToolButton(Icons.AutoMirrored.Filled.ArrowForward, "Move right") { model.move(1) }
            }
            ToolButton(Icons.Outlined.Delete, "Delete", model::delete)
        }
    }
}

@Composable
private fun ExportDialog(model: EditorModel, onClose: () -> Unit) {
    val context = LocalContext.current
    var shortSide by remember { mutableIntStateOf(model.store.defaultShortSide) }
    var fps by remember { mutableIntStateOf(model.store.defaultFps) }
    val (w, h) = model.project.canvasSize(shortSide)
    val supported = remember(w, h) { canEncode(w, h) }
    val megabytes = (bitrateFor(w, h, fps).toLong() * model.preview.durationMs / 8000) / 1_048_576
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) model.export(shortSide, fps) else model.message = "Storage permission is needed to save the video"
        onClose()
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Export video") },
        text = {
            Column {
                ChipRow {
                    listOf(720 to "720p", 1080 to "1080p", 2160 to "4K").forEach { (v, label) -> Chip(label, shortSide == v) { shortSide = v } }
                }
                ChipRow { listOf(24, 30, 60).forEach { v -> Chip("$v fps", fps == v) { fps = v } } }
                Text("$w × $h · about $megabytes MB", color = Muted, fontSize = 13.sp)
                if (!supported) Text("This phone cannot encode this size. Choose a lower resolution.", color = Color(0xFFFF8A80), fontSize = 13.sp)
            }
        },
        confirmButton = {
            TextButton(
                enabled = supported,
                onClick = {
                    val needsPermission = Build.VERSION.SDK_INT < 29 &&
                        context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                    if (needsPermission) {
                        permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    } else {
                        onClose()
                        model.export(shortSide, fps)
                    }
                },
            ) { Text("Export") }
        },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}
