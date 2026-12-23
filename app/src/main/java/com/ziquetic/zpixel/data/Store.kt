package com.ziquetic.zpixel.data

import android.content.Context
import com.ziquetic.zpixel.model.Adjust
import com.ziquetic.zpixel.model.Project
import com.ziquetic.zpixel.model.adjustFromJson
import com.ziquetic.zpixel.model.newId
import com.ziquetic.zpixel.model.projectFromJson
import com.ziquetic.zpixel.model.toJson
import org.json.JSONObject
import java.io.File

/** Projects, generated media and presets. Everything stays in the app's private storage. */
class Store(private val context: Context) {
    private val projectDir = File(context.filesDir, "projects").apply { mkdirs() }
    val mediaDir = File(context.filesDir, "media").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("zpixel", Context.MODE_PRIVATE)

    fun newMediaFile(extension: String) = File(mediaDir, "${newId()}.$extension")

    private fun file(id: String) = File(projectDir, "$id.json")

    fun list(): List<Project> = projectDir.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { runCatching { projectFromJson(JSONObject(it.readText())) }.getOrNull() }
        .sortedByDescending { it.updatedAt }

    fun load(id: String): Project? = runCatching { projectFromJson(JSONObject(file(id).readText())) }.getOrNull()

    /** Writes to a temporary file first so a crash never leaves a half-written draft. */
    @Synchronized
    fun save(project: Project) {
        val tmp = File(projectDir, "${project.id}.tmp")
        tmp.writeText(project.toJson().toString())
        tmp.renameTo(file(project.id))
    }

    fun rename(id: String, name: String) {
        load(id)?.let { save(it.copy(name = name)) }
    }

    fun duplicate(id: String) {
        load(id)?.let { save(it.copy(id = newId(), name = "${it.name} copy", updatedAt = System.currentTimeMillis())) }
    }

    fun delete(id: String) {
        file(id).delete()
        collectGarbage()
    }

    /** Removes generated files (reverse, freeze frames, proxies) that no project uses any more. */
    fun collectGarbage() {
        val used = projectDir.listFiles().orEmpty().joinToString { it.readText() }
        mediaDir.listFiles().orEmpty().filter { !used.contains(it.name) }.forEach { it.delete() }
    }

    fun storageBytes(): Long = (mediaDir.listFiles().orEmpty().toList() + projectDir.listFiles().orEmpty()).sumOf { it.length() }

    var defaultShortSide: Int
        get() = prefs.getInt("shortSide", 1080)
        set(value) = prefs.edit().putInt("shortSide", value).apply()

    var defaultFps: Int
        get() = prefs.getInt("fps", 30)
        set(value) = prefs.edit().putInt("fps", value).apply()

    var proxyByDefault: Boolean
        get() = prefs.getBoolean("proxy", true)
        set(value) = prefs.edit().putBoolean("proxy", value).apply()

    fun presets(): Map<String, Adjust> {
        val o = JSONObject(prefs.getString("presets", "{}") ?: "{}")
        return o.keys().asSequence().associateWith { adjustFromJson(o.getJSONObject(it)) }
    }

    fun savePreset(name: String, adjust: Adjust) {
        val o = JSONObject(prefs.getString("presets", "{}") ?: "{}").put(name, adjust.toJson())
        prefs.edit().putString("presets", o.toString()).apply()
    }

    fun deletePreset(name: String) {
        val o = JSONObject(prefs.getString("presets", "{}") ?: "{}")
        o.remove(name)
        prefs.edit().putString("presets", o.toString()).apply()
    }
}
