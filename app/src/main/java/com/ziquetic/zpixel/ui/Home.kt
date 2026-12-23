package com.ziquetic.zpixel.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.FastRewind
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.MergeType
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Splitscreen
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ziquetic.zpixel.R
import com.ziquetic.zpixel.data.Media
import com.ziquetic.zpixel.model.Project
import com.ziquetic.zpixel.model.durationMs
import com.ziquetic.zpixel.model.main
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun toolIcon(tool: Tool): ImageVector = when (tool) {
    Tool.TRIM -> Icons.Outlined.ContentCut
    Tool.SPLIT -> Icons.Outlined.Splitscreen
    Tool.MERGE -> Icons.Outlined.MergeType
    Tool.CROP -> Icons.Outlined.Crop
    Tool.SPEED -> Icons.Outlined.Speed
    Tool.REVERSE -> Icons.Outlined.FastRewind
    Tool.FREEZE -> Icons.Outlined.AcUnit
    Tool.CHROMA -> Icons.Outlined.Wallpaper
    Tool.LUT -> Icons.Outlined.Palette
    Tool.TEXT -> Icons.Outlined.TextFields
    Tool.SUBTITLES -> Icons.Outlined.ClosedCaption
    Tool.MUSIC -> Icons.Outlined.MusicNote
}

@Composable
fun HomeShell(model: EditorModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var tool by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) model.createProject(uris, tool?.let { Tool.valueOf(it) })
    }
    fun create(with: Tool? = null) {
        tool = with?.name
        picker.launch(arrayOf("video/*", "image/*"))
    }

    if (settings) {
        SettingsScreen(model) { settings = false }
        return
    }
    BackHandler(enabled = tab != 0) { tab = 0 }

    Column(Modifier.fillMaxSize().background(Night)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                0 -> HomeTab(model, onNew = { create() }, onSettings = { settings = true }, onSeeAll = { tab = 1 })
                1 -> ProjectsTab(model) { create() }
                else -> ToolsTab { create(it) }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x1AFFFFFF)))
        Row(Modifier.fillMaxWidth().navigationBarsPadding().height(68.dp)) {
            val items = listOf("Home" to Icons.Outlined.Home, "Projects" to Icons.Outlined.Folder, "Tools" to Icons.Outlined.GridView)
            items.forEachIndexed { i, (label, icon) ->
                val color = if (tab == i) Accent else Muted
                Column(
                    Modifier.weight(1f).clickable { tab = i }.padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(icon, null, tint = color, modifier = Modifier.size(26.dp))
                    Text(label, color = color, fontSize = 12.sp)
                }
            }
        }
    }
}

/** The purple horizon in the top right corner of the home screen. */
@Composable
private fun Glow() {
    Canvas(Modifier.fillMaxWidth().height(340.dp)) {
        val radius = size.width * 0.75f
        val center = Offset(size.width * 1.27f, 120.dp.toPx() + radius * 0.93f)
        val corner = Offset(center.x - radius, center.y - radius)
        for ((width, alpha) in listOf(44f to 0.03f, 26f to 0.05f, 14f to 0.08f, 6f to 0.22f, 2f to 1f)) {
            drawArc(
                brush = Brush.verticalGradient(
                    listOf(Accent.copy(alpha = alpha), Color(0xFF5A3DF8).copy(alpha = alpha * 0.5f), Color.Transparent),
                    startY = 100.dp.toPx(), endY = 320.dp.toPx(),
                ),
                startAngle = 170f, sweepAngle = 110f, useCenter = false,
                topLeft = corner, size = Size(radius * 2, radius * 2),
                style = Stroke(width.dp.toPx()),
            )
        }
    }
}

@Composable
private fun HomeTab(model: EditorModel, onNew: () -> Unit, onSettings: () -> Unit, onSeeAll: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Glow()
        Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 12.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.logo), "Z Pixel", Modifier.size(52.dp))
                Spacer(Modifier.weight(1f))
                IconButton(onSettings) { Icon(Icons.Outlined.Settings, "Settings", Modifier.size(28.dp)) }
            }
            Column(Modifier.padding(start = 26.dp, top = 36.dp)) {
                Text("Create.", fontSize = 42.sp, lineHeight = 44.sp, fontWeight = FontWeight.SemiBold)
                Text("Edit.", fontSize = 42.sp, lineHeight = 44.sp, fontWeight = FontWeight.SemiBold)
                Text("Inspire.", fontSize = 42.sp, lineHeight = 48.sp, fontWeight = FontWeight.SemiBold, color = Accent)
                Text("Turn your ideas into amazing videos", color = Muted, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
            }
            NewProjectButton(Modifier.padding(horizontal = 20.dp, vertical = 30.dp), onNew)
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Recent Projects", fontSize = 18.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.weight(1f))
                Row(Modifier.clickable(onClick = onSeeAll).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("See All", color = Muted, fontSize = 14.sp)
                    Icon(Icons.Filled.ChevronRight, null, tint = Muted)
                }
            }
            if (model.projects.isEmpty()) {
                Text("No projects yet. Tap New Project to start.", color = Muted, modifier = Modifier.padding(20.dp))
            } else {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(model.projects.take(8), key = { it.id }) { ProjectCard(model, it, Modifier.width(176.dp)) }
                }
            }
        }
    }
}

@Composable
private fun NewProjectButton(modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.fillMaxWidth().height(70.dp).clip(RoundedCornerShape(22.dp)).background(AccentBrush).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Add, null, Modifier.size(30.dp))
            Text("New Project", fontSize = 19.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 12.dp))
        }
        Icon(Icons.Filled.ChevronRight, null, Modifier.align(Alignment.CenterEnd).padding(end = 18.dp).size(28.dp))
    }
}

@Composable
private fun ProjectCard(model: EditorModel, project: Project, modifier: Modifier) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val cover by produceState<Bitmap?>(null, project.id, project.updatedAt) {
        value = withContext(Dispatchers.IO) {
            project.main.clips.firstOrNull { it.visual }?.let { Media.thumbnail(context, it, it.inMs, 240) }
        }
    }
    Column(modifier.clickable { model.openProject(project) }) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.5f).clip(RoundedCornerShape(14.dp)).background(Surface2)) {
            cover?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))))
            Icon(
                Icons.Filled.PlayArrow, null,
                Modifier.align(Alignment.TopEnd).padding(8.dp).size(28.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x99000000)).padding(4.dp),
            )
            Text(formatTime(project.durationMs, false), fontSize = 12.sp, modifier = Modifier.align(Alignment.BottomStart).padding(10.dp))
            Box(Modifier.align(Alignment.BottomEnd)) {
                IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "Project options") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Rename") }, { menu = false; renaming = true })
                    DropdownMenuItem({ Text("Duplicate") }, { menu = false; model.duplicateProject(project.id) })
                    DropdownMenuItem({ Text("Delete") }, { menu = false; model.deleteProject(project.id) })
                }
            }
        }
        Text(project.name, fontSize = 13.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
    }
    if (renaming) RenameDialog(project.name, { renaming = false }) { model.rename(project.id, it) }
}

@Composable
fun RenameDialog(current: String, onClose: () -> Unit, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Name") },
        text = { OutlinedTextField(name, { name = it }, singleLine = true) },
        confirmButton = { TextButton({ onDone(name); onClose() }) { Text("Save") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

@Composable
private fun ProjectsTab(model: EditorModel, onNew: () -> Unit) {
    LaunchedEffect(Unit) { model.refresh() }
    LazyVerticalGrid(
        GridCells.Adaptive(156.dp),
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Text("Projects", fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
                Text("Drafts are saved automatically on this device", color = Muted, fontSize = 13.sp)
                NewProjectButton(Modifier.padding(top = 14.dp), onNew)
            }
        }
        items(model.projects, key = { it.id }) { ProjectCard(model, it, Modifier.fillMaxWidth()) }
    }
}

@Composable
private fun ToolsTab(onTool: (Tool) -> Unit) {
    LazyVerticalGrid(
        GridCells.Adaptive(104.dp),
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(bottom = 6.dp)) {
                Text("Tools", fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
                Text("Pick a tool, then choose your media", color = Muted, fontSize = 13.sp)
            }
        }
        items(Tool.entries.toList()) { tool ->
            Column(
                Modifier.clip(RoundedCornerShape(16.dp)).background(Surface1).clickable { onTool(tool) }.padding(vertical = 18.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(toolIcon(tool), null, tint = Accent, modifier = Modifier.size(30.dp))
                Text(tool.label, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun SettingsScreen(model: EditorModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    var version by remember { mutableIntStateOf(0) }
    val store = model.store
    val presets = remember(version) { store.presets().keys.toList() }
    val used = remember(version) { store.storageBytes() / 1_048_576 }
    val shortSide = remember(version) { store.defaultShortSide }
    val fps = remember(version) { store.defaultFps }
    val proxy = remember(version) { store.proxyByDefault }

    Column(Modifier.fillMaxSize().background(Night).statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text("Settings", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        }
        Text("Default export resolution", color = Muted, modifier = Modifier.padding(top = 16.dp))
        ChipRow {
            listOf(720 to "720p", 1080 to "1080p", 2160 to "4K").forEach { (v, label) ->
                Chip(label, shortSide == v) { store.defaultShortSide = v; version++ }
            }
        }
        Text("Default frame rate", color = Muted, modifier = Modifier.padding(top = 12.dp))
        ChipRow { listOf(24, 30, 60).forEach { v -> Chip("$v fps", fps == v) { store.defaultFps = v; version++ } } }
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Proxy editing")
                Text("Preview with light proxy copies when a clip has one", color = Muted, fontSize = 12.sp)
            }
            Switch(proxy, { store.proxyByDefault = it; version++ })
        }
        Text("Custom presets", color = Muted, modifier = Modifier.padding(top = 20.dp))
        if (presets.isEmpty()) Text("Save a preset from Filters inside the editor.", fontSize = 13.sp)
        presets.forEach { name ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f))
                TextButton({ store.deletePreset(name); version++ }) { Text("Delete") }
            }
        }
        Text("Storage used by projects: $used MB", modifier = Modifier.padding(top = 20.dp))
        TextButton({ store.collectGarbage(); version++ }) { Text("Remove unused files") }
        Text("Z Pixel by ZIQUETIC. Works fully offline.", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 24.dp))
    }
}
