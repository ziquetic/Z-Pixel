package com.ziquetic.zpixel.model

import org.json.JSONArray
import org.json.JSONObject

private fun JSONObject.f(key: String, default: Float) = optDouble(key, default.toDouble()).toFloat()

private inline fun <T> JSONArray?.mapObjects(f: (JSONObject) -> T): List<T> =
    if (this == null) emptyList() else (0 until length()).map { f(getJSONObject(it)) }

private fun <T> List<T>.toJsonArray(f: (T) -> JSONObject) = JSONArray().also { a -> forEach { a.put(f(it)) } }

fun Transform.toJson(): JSONObject = JSONObject()
    .put("x", x.toDouble()).put("y", y.toDouble()).put("s", scale.toDouble())
    .put("r", rotation.toDouble()).put("o", opacity.toDouble())

private fun transform(o: JSONObject?) =
    if (o == null) Transform() else Transform(o.f("x", 0f), o.f("y", 0f), o.f("s", 1f), o.f("r", 0f), o.f("o", 1f))

fun Adjust.toJson(): JSONObject = JSONObject()
    .put("b", brightness.toDouble()).put("c", contrast.toDouble()).put("s", saturation.toDouble())
    .put("t", temperature.toDouble()).put("lut", lut).put("mix", lutMix.toDouble())

fun adjustFromJson(o: JSONObject?) =
    if (o == null) Adjust()
    else Adjust(o.f("b", 0f), o.f("c", 1f), o.f("s", 1f), o.f("t", 0f), o.optString("lut"), o.f("mix", 1f))

private fun Clip.toJson(): JSONObject {
    val o = JSONObject()
        .put("id", id).put("kind", kind.name).put("uri", uri).put("name", name)
        .put("sourceMs", sourceMs).put("width", width).put("height", height).put("hasAudio", hasAudio)
        .put("inMs", inMs).put("outMs", outMs).put("startMs", startMs)
        .put("speed", speed.toDouble()).put("volume", volume.toDouble())
        .put("fadeIn", fadeInMs).put("fadeOut", fadeOutMs)
        .put("transform", transform.toJson())
        .put("crop", JSONObject().put("l", crop.l.toDouble()).put("t", crop.t.toDouble()).put("r", crop.r.toDouble()).put("b", crop.b.toDouble()))
        .put("turns", turns).put("flipH", flipH).put("flipV", flipV)
        .put("adjust", adjust.toJson())
        .put("keyframes", keyframes.toJsonArray { JSONObject().put("at", it.atMs).put("transform", it.transform.toJson()) })
        .put("proxy", proxy).put("reversed", reversed)
    chroma?.let { o.put("chroma", JSONObject().put("color", it.color).put("sim", it.similarity.toDouble()).put("smooth", it.smoothness.toDouble())) }
    transition?.let { o.put("transition", JSONObject().put("type", it.type.name).put("ms", it.durationMs)) }
    text?.let {
        o.put("text", JSONObject().put("text", it.text).put("color", it.color).put("size", it.size.toDouble())
            .put("bold", it.bold).put("bg", it.background).put("font", it.font))
    }
    return o
}

private fun clip(o: JSONObject): Clip {
    val crop = o.optJSONObject("crop")
    return Clip(
        id = o.getString("id"),
        kind = ClipKind.valueOf(o.getString("kind")),
        uri = o.optString("uri"),
        name = o.optString("name"),
        sourceMs = o.optLong("sourceMs"),
        width = o.optInt("width"),
        height = o.optInt("height"),
        hasAudio = o.optBoolean("hasAudio"),
        inMs = o.optLong("inMs"),
        outMs = o.optLong("outMs"),
        startMs = o.optLong("startMs"),
        speed = o.f("speed", 1f),
        volume = o.f("volume", 1f),
        fadeInMs = o.optLong("fadeIn"),
        fadeOutMs = o.optLong("fadeOut"),
        transform = transform(o.optJSONObject("transform")),
        crop = if (crop == null) Crop() else Crop(crop.f("l", 0f), crop.f("t", 0f), crop.f("r", 0f), crop.f("b", 0f)),
        turns = o.optInt("turns"),
        flipH = o.optBoolean("flipH"),
        flipV = o.optBoolean("flipV"),
        adjust = adjustFromJson(o.optJSONObject("adjust")),
        chroma = o.optJSONObject("chroma")?.let { Chroma(it.getInt("color"), it.f("sim", 0.35f), it.f("smooth", 0.08f)) },
        keyframes = o.optJSONArray("keyframes").mapObjects { Keyframe(it.getLong("at"), transform(it.optJSONObject("transform"))) },
        transition = o.optJSONObject("transition")?.let { Transition(TransitionType.valueOf(it.getString("type")), it.getLong("ms")) },
        text = o.optJSONObject("text")?.let {
            TextSpec(it.optString("text"), it.optInt("color", -1), it.f("size", 72f), it.optBoolean("bold", true), it.optInt("bg"), it.optString("font"))
        },
        proxy = o.optString("proxy"),
        reversed = o.optBoolean("reversed"),
    )
}

fun Project.toJson(): JSONObject = JSONObject()
    .put("id", id).put("name", name).put("updatedAt", updatedAt).put("ratio", ratio).put("useProxy", useProxy)
    .put("tracks", tracks.toJsonArray { t ->
        JSONObject().put("id", t.id).put("type", t.type.name).put("muted", t.muted).put("clips", t.clips.toJsonArray { it.toJson() })
    })

fun projectFromJson(o: JSONObject): Project = Project(
    id = o.getString("id"),
    name = o.optString("name", "Project"),
    updatedAt = o.optLong("updatedAt"),
    ratio = o.optString("ratio", "original"),
    useProxy = o.optBoolean("useProxy", true),
    tracks = o.optJSONArray("tracks").mapObjects { t ->
        Track(t.getString("id"), TrackType.valueOf(t.getString("type")), t.optJSONArray("clips").mapObjects(::clip), t.optBoolean("muted"))
    },
)
