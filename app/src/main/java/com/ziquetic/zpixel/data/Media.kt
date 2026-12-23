package com.ziquetic.zpixel.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.ziquetic.zpixel.model.Clip
import com.ziquetic.zpixel.model.ClipKind
import com.ziquetic.zpixel.model.TextSpec
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max

/** A 3D colour table laid out as a 2D strip: width = size * size, height = size. */
class Lut(val size: Int, val pixels: ByteBuffer)

data class Subtitle(val startMs: Long, val endMs: Long, val text: String)

object Media {
    private inline fun <T> retriever(context: Context, uri: String, block: (MediaMetadataRetriever) -> T): T {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, Uri.parse(uri))
            return block(r)
        } finally {
            r.release()
        }
    }

    fun persist(context: Context, uri: Uri) {
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    fun displayName(context: Context, uri: Uri): String {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) return it.getString(0) ?: "media"
            }
        }
        return uri.lastPathSegment ?: "media"
    }

    private fun mimeOf(context: Context, uri: Uri, name: String): String =
        context.contentResolver.getType(uri) ?: when (name.substringAfterLast('.').lowercase()) {
            "jpg", "jpeg", "png", "webp", "heic", "bmp", "gif" -> "image/*"
            "mp3", "m4a", "aac", "wav", "ogg", "flac" -> "audio/*"
            else -> "video/*"
        }

    /** Reads what the editor needs to know about a picked file, or null if it cannot be decoded. */
    fun probe(context: Context, uri: Uri): Clip? = runCatching {
        val name = displayName(context, uri)
        val mime = mimeOf(context, uri, name)
        val text = uri.toString()
        if (mime.startsWith("image/")) {
            val bitmap = loadBitmap(context, text, 2048) ?: return null
            return Clip(kind = ClipKind.IMAGE, uri = text, name = name, width = bitmap.width, height = bitmap.height, inMs = 0, outMs = 3000)
        }
        retriever(context, text) { r ->
            fun meta(key: Int) = r.extractMetadata(key)?.toLongOrNull() ?: 0L
            val duration = meta(MediaMetadataRetriever.METADATA_KEY_DURATION)
            if (duration <= 0) return null
            val hasVideo = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != null
            if (mime.startsWith("audio/") || !hasVideo) {
                Clip(kind = ClipKind.AUDIO, uri = text, name = name, sourceMs = duration, outMs = duration, hasAudio = true)
            } else {
                var w = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
                var h = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
                val rotation = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION).toInt()
                if (rotation % 180 != 0) w = h.also { h = w }
                Clip(
                    kind = ClipKind.VIDEO, uri = text, name = name, sourceMs = duration, outMs = duration,
                    width = w, height = h,
                    hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null,
                )
            }
        }
    }.getOrNull()

    fun rotationOf(context: Context, uri: String): Int = runCatching {
        retriever(context, uri) { it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0 }
    }.getOrDefault(0)

    fun loadBitmap(context: Context, uri: String, maxSide: Int): Bitmap? = runCatching {
        val u = Uri.parse(uri)
        fun open() = context.contentResolver.openInputStream(u)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = open()?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val degrees = open()?.use {
            when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        if (degrees == 0f) bitmap
        else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
    }.getOrNull()

    fun frame(context: Context, uri: String, atMs: Long): Bitmap? = runCatching {
        retriever(context, uri) { it.getFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST) }
    }.getOrNull()

    fun thumbnail(context: Context, clip: Clip, atMs: Long, height: Int): Bitmap? = runCatching {
        val source = if (clip.kind == ClipKind.IMAGE) {
            loadBitmap(context, clip.uri, height * 3)
        } else {
            retriever(context, clip.uri) { it.getFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) }
        } ?: return null
        val width = max(1, source.width * height / source.height)
        Bitmap.createScaledBitmap(source, width, height, true)
    }.getOrNull()

    fun parseSrt(content: String): List<Subtitle> {
        val time = Regex("""(\d+):(\d+):(\d+)[,.](\d+)\s*-->\s*(\d+):(\d+):(\d+)[,.](\d+)""")
        return content.removePrefix("\uFEFF").replace("\r", "").split(Regex("\n\\s*\n")).mapNotNull { block ->
            val lines = block.trim().lines()
            val index = lines.indexOfFirst { time.containsMatchIn(it) }
            if (index < 0) return@mapNotNull null
            val v = time.find(lines[index])!!.groupValues.drop(1).map { it.toLong() }
            fun ms(o: Int) = v[o] * 3_600_000 + v[o + 1] * 60_000 + v[o + 2] * 1000 + v[o + 3]
            val text = lines.drop(index + 1).joinToString("\n").replace(Regex("<[^>]+>"), "").trim()
            if (text.isEmpty() || ms(4) <= ms(0)) null else Subtitle(ms(0), ms(4), text)
        }
    }

    /** Parses a .cube 3D LUT. Tables larger than 33 are sampled down so they fit in one texture. */
    fun parseCube(content: String): Lut? = runCatching {
        var size = 0
        val values = ArrayList<FloatArray>()
        content.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() || line.startsWith("#") -> Unit
                line.startsWith("LUT_3D_SIZE") -> size = line.split(Regex("\\s+"))[1].toInt()
                line[0].isDigit() || line[0] == '-' || line[0] == '.' -> {
                    val p = line.split(Regex("\\s+"))
                    values.add(floatArrayOf(p[0].toFloat(), p[1].toFloat(), p[2].toFloat()))
                }
            }
        }
        if (size < 2 || values.size < size * size * size) return null
        val out = minOf(size, 33)
        val pixels = ByteBuffer.allocateDirect(out * out * out * 4).order(ByteOrder.nativeOrder())
        fun pick(i: Int) = Math.round(i * (size - 1f) / (out - 1f))
        for (g in 0 until out) for (b in 0 until out) for (r in 0 until out) {
            val c = values[pick(r) + size * (pick(g) + size * pick(b))]
            for (k in 0..2) pixels.put((c[k].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte())
            pixels.put(255.toByte())
        }
        pixels.position(0)
        Lut(out, pixels)
    }.getOrNull()

    fun loadLut(context: Context, uri: String): Lut? = runCatching {
        context.contentResolver.openInputStream(Uri.parse(uri))?.use { parseCube(it.bufferedReader().readText()) }
    }.getOrNull()

    /** Draws a title for a canvas whose short side is [shortSide] pixels. */
    fun renderText(spec: TextSpec, shortSide: Int): Bitmap {
        val scale = shortSide / 1080f
        val base = spec.font.takeIf { it.isNotEmpty() && File(it).exists() }
            ?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() } ?: Typeface.DEFAULT
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.color
            textSize = max(4f, spec.size * scale)
            typeface = Typeface.create(base, if (spec.bold) Typeface.BOLD else Typeface.NORMAL)
            if (spec.background == 0) setShadowLayer(textSize * 0.08f, 0f, textSize * 0.04f, 0xAA000000.toInt())
        }
        val text = spec.text.ifEmpty { " " }
        val widest = text.split('\n').maxOf { paint.measureText(it) }
        val width = ceil(widest).toInt().coerceIn(1, max(1, (1700 * scale).toInt()))
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
        val pad = (paint.textSize * 0.3f).toInt()
        val bitmap = Bitmap.createBitmap(width + pad * 2, layout.height + pad * 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (spec.background != 0) {
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = spec.background }
            canvas.drawRoundRect(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), pad.toFloat(), pad.toFloat(), bg)
        }
        canvas.translate(pad.toFloat(), pad.toFloat())
        layout.draw(canvas)
        return bitmap
    }
}
