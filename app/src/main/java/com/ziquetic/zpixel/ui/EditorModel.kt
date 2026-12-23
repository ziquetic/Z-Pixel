package com.ziquetic.zpixel.ui

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ziquetic.zpixel.data.Media
import com.ziquetic.zpixel.data.Store
import com.ziquetic.zpixel.engine.ExportSettings
import com.ziquetic.zpixel.engine.Preview
import com.ziquetic.zpixel.engine.bitrateFor
import com.ziquetic.zpixel.engine.exportVideo
import com.ziquetic.zpixel.engine.makeProxy
import com.ziquetic.zpixel.engine.reverseClip
import com.ziquetic.zpixel.model.Adjust
import com.ziquetic.zpixel.model.Clip
import com.ziquetic.zpixel.model.ClipKind
import com.ziquetic.zpixel.model.Edit
import com.ziquetic.zpixel.model.Placed
import com.ziquetic.zpixel.model.Project
import com.ziquetic.zpixel.model.TextSpec
import com.ziquetic.zpixel.model.Track
import com.ziquetic.zpixel.model.TrackType
import com.ziquetic.zpixel.model.Transform
import com.ziquetic.zpixel.model.canvasSize
import com.ziquetic.zpixel.model.find
import com.ziquetic.zpixel.model.main
import com.ziquetic.zpixel.model.placed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Panel { SPEED, VOLUME, CROP, TRANSFORM, KEYFRAME, FILTER, CHROMA, TRANSITION, TEXT, CANVAS }

/** Shortcuts offered on the Tools tab. */
enum class Tool(val label: String) {
    TRIM("Trim"), SPLIT("Split"), MERGE("Merge"), CROP("Crop & Rotate"), SPEED("Speed"), REVERSE("Reverse"),
    FREEZE("Freeze frame"), CHROMA("Green screen"), LUT("Filters & LUT"), TEXT("Text"), SUBTITLES("Subtitles"), MUSIC("Add music"),
}

class Busy(val label: String, val progress: Float)

enum class AddAs { MAIN, OVERLAY, AUDIO }

class EditorModel(app: Application) : AndroidViewModel(app) {
    private val context: Context get() = getApplication<Application>()
    val store = Store(app)
    val preview = Preview(app)

    var open by mutableStateOf(false)
        private set
    var project by mutableStateOf(Project())
        private set
    var projects by mutableStateOf(listOf<Project>())
        private set
    var selectedId by mutableStateOf<String?>(null)
    var panel by mutableStateOf<Panel?>(null)
    var busy by mutableStateOf<Busy?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    var exported by mutableStateOf<Uri?>(null)
    var pendingTool by mutableStateOf<Tool?>(null)
    private var history by mutableIntStateOf(0)

    private val undoStack = ArrayDeque<Project>()
    private val redoStack = ArrayDeque<Project>()
    private var gestureStart: Project? = null
    private var saveJob: Job? = null
    private var work: Job? = null
    @Volatile private var cancelled = false

    val canUndo: Boolean get() = history >= 0 && undoStack.isNotEmpty()
    val canRedo: Boolean get() = history >= 0 && redoStack.isNotEmpty()
    val selected: Placed? get() = project.find(selectedId)

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch { projects = withContext(Dispatchers.IO) { store.list() } }
    }

    // ----- Project lifecycle -----

    fun openProject(value: Project, tool: Tool? = null) {
        undoStack.clear()
        redoStack.clear()
        history++
        gestureStart = null
        project = value
        selectedId = null
        panel = null
        preview.setProject(value)
        preview.seek(0)
        open = true
        pendingTool = tool
    }

    /** Runs the Tools-tab shortcut once the editor is showing and nothing else is busy. */
    fun runPendingTool(): Tool? {
        val tool = pendingTool ?: return null
        pendingTool = null
        applyTool(tool)
        return tool
    }

    private fun applyTool(tool: Tool) {
        val first = project.main.clips.firstOrNull() ?: return
        selectedId = first.id
        panel = when (tool) {
            Tool.CROP -> Panel.CROP
            Tool.SPEED -> Panel.SPEED
            Tool.CHROMA -> Panel.CHROMA
            Tool.LUT -> Panel.FILTER
            else -> null
        }
        when (tool) {
            Tool.REVERSE -> reverse()
            Tool.TEXT -> addText()
            Tool.MERGE -> selectedId = null
            else -> Unit
        }
    }

    fun close() {
        work?.let { cancelled = true }
        flush()
        preview.detach()
        open = false
        refresh()
    }

    fun flush() {
        saveJob?.cancel()
        if (open) store.save(project.copy(updatedAt = System.currentTimeMillis()))
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(400)
            val snapshot = project.copy(updatedAt = System.currentTimeMillis())
            withContext(Dispatchers.IO) { store.save(snapshot) }
        }
    }

    fun createProject(uris: List<Uri>, tool: Tool? = null) = task("Importing…") { _ ->
        val clips = import(uris)
        check(clips.isNotEmpty()) { "These files could not be opened" }
        val visual = clips.filter { it.visual }
        val audio = clips.filter { it.kind == ClipKind.AUDIO }
        check(visual.isNotEmpty()) { "Pick at least one video or photo" }
        var created = Project(
            name = "Project " + SimpleDateFormat("d MMM, HH:mm", Locale.US).format(Date()),
            useProxy = store.proxyByDefault,
            tracks = listOf(Track(type = TrackType.MAIN, clips = visual)),
        )
        audio.forEach { created = Edit.add(created, TrackType.AUDIO, it) }
        store.save(created)
        withContext(Dispatchers.Main) { openProject(created, tool) }
    }

    private fun import(uris: List<Uri>): List<Clip> = uris.mapNotNull {
        Media.persist(context, it)
        Media.probe(context, it)
    }

    fun rename(id: String, name: String) {
        if (name.isBlank()) return
        if (open && project.id == id) commit(project.copy(name = name.trim())) else {
            store.rename(id, name.trim())
            refresh()
        }
    }

    fun duplicateProject(id: String) {
        store.duplicate(id)
        refresh()
    }

    fun deleteProject(id: String) {
        store.delete(id)
        refresh()
    }

    // ----- Undo, redo and edits -----

    private fun show(value: Project) {
        project = value
        if (selectedId != null && value.find(selectedId) == null) {
            selectedId = null
            panel = null
        }
        preview.setProject(value)
    }

    fun commit(value: Project) {
        if (value == project) return
        gestureStart?.let { if (it != project) undoStack.addLast(it) }
        gestureStart = null
        undoStack.addLast(project)
        if (undoStack.size > 100) undoStack.removeFirst()
        redoStack.clear()
        history++
        show(value)
        scheduleSave()
    }

    /** Starts a continuous change (drag or slider) that becomes a single undo step. */
    fun begin() {
        if (gestureStart == null) gestureStart = project
    }

    fun live(value: Project) = show(value)

    /** Moves a free clip that now overlaps a neighbour onto another track. */
    private fun settle(value: Project): Project {
        val p = value.find(selectedId) ?: return value
        return if (p.track.type == TrackType.MAIN) value else Edit.moveTo(value, p.clip.id, p.start)
    }

    fun end() {
        val start = gestureStart ?: return
        gestureStart = null
        val settled = settle(project)
        if (settled != project) show(settled)
        if (start == project) return
        undoStack.addLast(start)
        redoStack.clear()
        history++
        scheduleSave()
    }

    fun undo() {
        end()
        val previous = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(project)
        history++
        show(previous)
        scheduleSave()
    }

    fun redo() {
        end()
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(project)
        history++
        show(next)
        scheduleSave()
    }

    fun change(f: (Clip) -> Clip) {
        val id = selectedId ?: return
        commit(settle(Edit.update(project, id, f)))
    }

    fun liveChange(f: (Clip) -> Clip) {
        val id = selectedId ?: return
        begin()
        live(Edit.update(project, id, f))
    }

    /** Source time of the selected clip under the playhead. */
    fun sourceNow(): Long {
        val p = selected ?: return 0
        return p.clip.sourceAt((preview.positionMs - p.start).coerceIn(0, p.clip.durationMs))
    }

    fun transform(f: (Transform) -> Transform, live: Boolean) {
        val at = sourceNow()
        val edit: (Clip) -> Clip = { it.withTransform(f(it.transformAt(at)), at) }
        if (live) liveChange(edit) else change(edit)
    }

    private fun under(): Placed? {
        val t = preview.positionMs
        selected?.let { if (t > it.start && t < it.end) return it }
        return project.placed().firstOrNull { it.track.type == TrackType.MAIN && t > it.start && t < it.end }
    }

    fun split() {
        val target = under() ?: run {
            message = "Move the playhead over a clip to split it"
            return
        }
        commit(Edit.split(project, target.clip.id, preview.positionMs))
    }

    fun delete() {
        val id = selectedId ?: return
        if (selected?.track?.type == TrackType.MAIN && project.main.clips.size == 1) {
            message = "The main track needs at least one clip"
            return
        }
        panel = null
        commit(Edit.remove(project, id))
    }

    fun duplicate() {
        val id = selectedId ?: return
        commit(Edit.duplicate(project, id))
    }

    fun move(step: Int) {
        val p = selected ?: return
        if (p.track.type != TrackType.MAIN) return
        val index = project.main.clips.indexOfFirst { it.id == p.clip.id }
        commit(Edit.reorderMain(project, p.clip.id, index + step))
    }

    // ----- Adding things -----

    fun addMedia(uris: List<Uri>, kind: AddAs) = task("Importing…") { _ ->
        val clips = import(uris)
        check(clips.isNotEmpty()) { "These files could not be opened" }
        withContext(Dispatchers.Main) {
            var result = project
            val at = preview.positionMs
            for (clip in clips) {
                when {
                    clip.kind == ClipKind.AUDIO -> result = Edit.add(result, TrackType.AUDIO, clip.copy(startMs = at))
                    kind == AddAs.AUDIO -> {
                        // A video picked as music contributes only its sound.
                        if (clip.hasAudio) result = Edit.add(result, TrackType.AUDIO, clip.copy(kind = ClipKind.AUDIO, startMs = at))
                    }
                    kind == AddAs.OVERLAY -> {
                        result = Edit.add(result, TrackType.OVERLAY, clip.copy(startMs = at, transform = Transform(x = 0.22f, y = -0.22f, scale = 0.45f)))
                    }
                    else -> result = Edit.add(result, TrackType.MAIN, clip)
                }
            }
            commit(result)
        }
    }

    fun addText(text: String = "Your text") {
        val clip = Clip(kind = ClipKind.TEXT, name = "Text", startMs = preview.positionMs, outMs = 3000, text = TextSpec(text = text))
        commit(Edit.add(project, TrackType.TEXT, clip))
        selectedId = clip.id
        panel = Panel.TEXT
    }

    fun addAdjustmentLayer() {
        val clip = Clip(
            kind = ClipKind.ADJUST, name = "Adjust", startMs = preview.positionMs, outMs = 4000,
            adjust = Adjust(contrast = 1.1f, saturation = 1.15f),
        )
        commit(Edit.add(project, TrackType.ADJUST, clip))
        selectedId = clip.id
        panel = Panel.FILTER
    }

    fun importSubtitles(uri: Uri) = task("Reading subtitles…") { _ ->
        val content = context.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }.orEmpty()
        val lines = Media.parseSrt(content)
        check(lines.isNotEmpty()) { "No subtitles found. Pick an .srt file." }
        withContext(Dispatchers.Main) {
            var result = project
            for (line in lines) {
                val clip = Clip(
                    kind = ClipKind.TEXT, name = "Subtitle", startMs = line.startMs, outMs = line.endMs - line.startMs,
                    text = TextSpec(text = line.text, size = 54f, background = 0x99000000.toInt()),
                    transform = Transform(y = 0.36f),
                )
                result = Edit.add(result, TrackType.TEXT, clip)
            }
            commit(result)
            message = "${lines.size} subtitles added"
        }
    }

    /** Copies a picked file into private storage so presets and projects keep working. */
    private fun keep(uri: Uri, extension: String): File {
        val file = store.newMediaFile(extension)
        context.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    fun importLut(uri: Uri) = task("Loading LUT…") { _ ->
        val file = keep(uri, "cube")
        if (Media.parseCube(file.readText()) == null) {
            file.delete()
            error("This is not a 3D .cube LUT")
        }
        withContext(Dispatchers.Main) { change { it.copy(adjust = it.adjust.copy(lut = Uri.fromFile(file).toString(), lutMix = 1f)) } }
    }

    fun importFont(uri: Uri) = task("Loading font…") { _ ->
        val file = keep(uri, "ttf")
        withContext(Dispatchers.Main) { change { c -> c.copy(text = c.text?.copy(font = file.absolutePath)) } }
    }

    // ----- Long-running work -----

    private fun task(label: String, block: suspend (progress: (Float) -> Unit) -> Unit) {
        if (busy != null) return
        cancelled = false
        busy = Busy(label, -1f)
        work = viewModelScope.launch(Dispatchers.Default) {
            try {
                block { busy = Busy(label, it) }
            } catch (e: Throwable) {
                android.util.Log.e("ZPixel", label, e)
                if (!cancelled) message = e.message ?: "Something went wrong"
            } finally {
                busy = null
            }
        }
    }

    fun cancel() {
        cancelled = true
    }

    /** Like [task], but with the preview's decoders released first. */
    private fun heavy(label: String, block: suspend (progress: (Float) -> Unit) -> Unit) {
        if (busy != null) return
        preview.suspendPlayback()
        task(label) { progress ->
            try {
                block(progress)
            } finally {
                withContext(Dispatchers.Main) { preview.resumePlayback() }
            }
        }
    }

    fun freezeFrame() {
        val p = under()?.takeIf { it.clip.kind == ClipKind.VIDEO } ?: run {
            message = "Move the playhead over a video clip"
            return
        }
        val at = preview.positionMs
        val source = p.clip.sourceAt(at - p.start)
        task("Freezing frame…") { _ ->
            val bitmap = checkNotNull(Media.frame(context, p.clip.uri, source)) { "Could not read that frame" }
            val file = store.newMediaFile("jpg")
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            val image = Clip(
                kind = ClipKind.IMAGE, uri = Uri.fromFile(file).toString(), name = "Freeze",
                width = bitmap.width, height = bitmap.height,
            )
            withContext(Dispatchers.Main) { commit(Edit.freeze(project, p.clip.id, at, image)) }
        }
    }

    fun reverse() {
        val p = selected?.takeIf { it.clip.kind == ClipKind.VIDEO } ?: return
        heavy("Reversing…") { progress ->
            val result = reverseClip(context, p.clip, store.newMediaFile("mp4"), { cancelled }, progress)
            withContext(Dispatchers.Main) { commit(Edit.update(project, p.clip.id) { result }) }
        }
    }

    fun proxy() {
        val p = selected?.takeIf { it.clip.kind == ClipKind.VIDEO } ?: return
        if (p.clip.proxy.isNotEmpty()) {
            change { it.copy(proxy = "") }
            message = "Proxy removed"
            return
        }
        heavy("Making proxy…") { progress ->
            val file = store.newMediaFile("mp4")
            makeProxy(context, p.clip, file, { cancelled }, progress)
            withContext(Dispatchers.Main) {
                commit(Edit.update(project.copy(useProxy = true), p.clip.id) { it.copy(proxy = Uri.fromFile(file).toString()) })
                message = "Proxy ready. Export still uses the original."
            }
        }
    }

    fun export(shortSide: Int, fps: Int) {
        store.defaultShortSide = shortSide
        store.defaultFps = fps
        flush()
        val snapshot = project
        heavy("Exporting…") { progress ->
            val (w, h) = snapshot.canvasSize(shortSide)
            val file = File(context.cacheDir, "export.mp4")
            exportVideo(context, snapshot, ExportSettings(w, h, fps, bitrateFor(w, h, fps)), file, { cancelled }, progress)
            exported = saveToGallery(file, "ZPixel_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4")
            file.delete()
        }
    }

    private fun saveToGallery(file: File, name: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        }
        if (Build.VERSION.SDK_INT >= 29) {
            values.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ZPixel")
            values.put(MediaStore.Video.Media.IS_PENDING, 1)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "ZPixel").apply { mkdirs() }
            @Suppress("DEPRECATION")
            values.put(MediaStore.Video.Media.DATA, File(dir, name).absolutePath)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)) { "Could not save to the gallery" }
        resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        if (Build.VERSION.SDK_INT >= 29) {
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        return uri
    }

    override fun onCleared() {
        cancelled = true
        preview.close()
    }
}
