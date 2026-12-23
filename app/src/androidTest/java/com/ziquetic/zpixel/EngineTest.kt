package com.ziquetic.zpixel

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ziquetic.zpixel.data.Media
import com.ziquetic.zpixel.data.Store
import com.ziquetic.zpixel.engine.ExportSettings
import com.ziquetic.zpixel.engine.bitrateFor
import com.ziquetic.zpixel.engine.canEncode
import com.ziquetic.zpixel.engine.exportVideo
import com.ziquetic.zpixel.engine.makeProxy
import com.ziquetic.zpixel.engine.reverseClip
import com.ziquetic.zpixel.model.Adjust
import com.ziquetic.zpixel.model.Chroma
import com.ziquetic.zpixel.model.Clip
import com.ziquetic.zpixel.model.ClipKind
import com.ziquetic.zpixel.model.Edit
import com.ziquetic.zpixel.model.Keyframe
import com.ziquetic.zpixel.model.Project
import com.ziquetic.zpixel.model.TextSpec
import com.ziquetic.zpixel.model.Track
import com.ziquetic.zpixel.model.TrackType
import com.ziquetic.zpixel.model.Transform
import com.ziquetic.zpixel.model.Transition
import com.ziquetic.zpixel.model.TransitionType
import com.ziquetic.zpixel.model.main
import com.ziquetic.zpixel.ui.EditorModel
import com.ziquetic.zpixel.ui.Panel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class EngineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dir = File(context.filesDir, "media").apply { mkdirs() }

    private fun image(name: String, color: Int, ms: Long = 2000): Clip {
        val file = File(dir, "$name.png")
        val bitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Clip(kind = ClipKind.IMAGE, uri = Uri.fromFile(file).toString(), name = name, width = 640, height = 360, outMs = ms)
    }

    private fun tone(): Clip {
        val file = File(dir, "tone.wav")
        val samples = 44100 * 2
        val data = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray())
        data.putInt(16).putShort(1).putShort(1).putInt(44100).putInt(88200).putShort(2).putShort(16)
        data.put("data".toByteArray()).putInt(samples * 2)
        for (i in 0 until samples) data.putShort((sin(i * 2 * Math.PI * 440 / 44100) * 8000).toInt().toShort())
        file.writeBytes(data.array())
        return checkNotNull(Media.probe(context, Uri.fromFile(file))) { "WAV probe failed" }
    }

    private fun project(vararg clips: Clip) =
        Project(ratio = "16:9", tracks = listOf(Track(type = TrackType.MAIN, clips = clips.toList())))

    private fun render(p: Project, name: String, w: Int = 640, h: Int = 360): File {
        val file = File(dir, "$name.mp4")
        exportVideo(context, p, ExportSettings(w, h, 30, bitrateFor(w, h, 30)), file)
        return file
    }

    private fun probe(file: File): Clip = checkNotNull(Media.probe(context, Uri.fromFile(file))) { "Probe failed for ${file.name}" }

    private fun pixel(file: File, ms: Long): Int {
        val r = MediaMetadataRetriever()
        r.setDataSource(file.absolutePath)
        val frame = r.getFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST)!!
        r.release()
        return frame.getPixel(frame.width / 2, frame.height / 2)
    }

    private fun assertColor(expected: Int, actual: Int, what: String) {
        val off = maxOf(
            abs(Color.red(expected) - Color.red(actual)),
            abs(Color.green(expected) - Color.green(actual)),
            abs(Color.blue(expected) - Color.blue(actual)),
        )
        assertTrue("$what: expected ${Integer.toHexString(expected)} got ${Integer.toHexString(actual)}", off < 80)
    }

    private fun assertLength(expected: Long, clip: Clip) =
        assertTrue("length ${clip.sourceMs} instead of $expected", abs(clip.sourceMs - expected) < 250)

    @Test
    fun exportsImageTextAndAudio() {
        var p = project(image("red", Color.RED))
        p = Edit.add(p, TrackType.TEXT, Clip(kind = ClipKind.TEXT, outMs = 2000, text = TextSpec("Z Pixel"), transform = Transform(y = 0.35f)))
        p = Edit.add(p, TrackType.AUDIO, tone())
        val file = render(p, "basic")
        val out = probe(file)
        assertLength(2000, out)
        assertEquals(640, out.width)
        assertEquals(360, out.height)
        assertTrue("no audio track", out.hasAudio)
        assertColor(Color.RED, pixel(file, 500), "image")
    }

    @Test
    fun exportsLayersTransitionsAndEffects() {
        val blue = probe(render(project(image("blue", Color.BLUE)), "blue-src"))
        val green = probe(render(project(image("green", Color.GREEN)), "green-src"))
        val lut = File(dir, "identity.cube")
        lut.writeText(
            buildString {
                appendLine("LUT_3D_SIZE 2")
                for (b in 0..1) for (g in 0..1) for (r in 0..1) appendLine("$r $g $b")
            },
        )
        var p = project(
            blue.copy(adjust = Adjust(lut = Uri.fromFile(lut).toString())),
            blue.copy(
                id = "second", transition = Transition(TransitionType.DISSOLVE, 600),
                keyframes = listOf(Keyframe(0, Transform()), Keyframe(2000, Transform(scale = 1.5f))),
            ),
            blue.copy(id = "fast", speed = 2f, turns = 2, flipH = true),
        )
        p = Edit.add(p, TrackType.OVERLAY, green.copy(id = "key", chroma = Chroma()))
        p = Edit.add(p, TrackType.ADJUST, Clip(kind = ClipKind.ADJUST, startMs = 2800, outMs = 600, adjust = Adjust(saturation = 0f)))
        val file = render(p, "effects")
        assertLength(4400, probe(file))
        assertColor(Color.BLUE, pixel(file, 500), "green screen")
        val grey = pixel(file, 3100)
        assertTrue("adjustment layer: ${Integer.toHexString(grey)}", abs(Color.red(grey) - Color.blue(grey)) < 30)
    }

    @Test
    fun reversesAndMakesProxy() {
        val source = probe(render(project(image("r1", Color.RED, 1000), image("b1", Color.BLUE, 1000)), "two"))
        val reversed = reverseClip(context, source, File(dir, "reversed.mp4"), { false }, {})
        val file = File(dir, "reversed.mp4")
        assertLength(2000, probe(file))
        assertTrue(reversed.reversed)
        assertColor(Color.BLUE, pixel(file, 200), "reversed start")
        assertColor(Color.RED, pixel(file, 1700), "reversed end")

        val proxy = File(dir, "proxy.mp4")
        makeProxy(context, source, proxy, { false }, {})
        assertLength(2000, probe(proxy))
    }

    @Test
    fun keepsAudioThroughSpeedAndExportsLargeSizes() {
        var base = project(image("base", Color.MAGENTA))
        base = Edit.add(base, TrackType.AUDIO, tone())
        val video = probe(render(base, "with-audio"))
        val slow = probe(render(project(video.copy(speed = 0.5f)), "slow"))
        assertLength(4000, slow)
        assertTrue("audio lost", slow.hasAudio)

        val short = project(video.copy(outMs = 500))
        assertEquals(1080, probe(render(short, "hd", 1920, 1080)).height)
        if (canEncode(3840, 2160)) assertEquals(2160, probe(render(short, "uhd", 3840, 2160)).height)
    }

    private fun shot(name: String) {
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val folder = File(context.getExternalFilesDir(null), "shots").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun screensPlaybackAndFreezeFrame() {
        val a = probe(render(project(image("ui1", 0xFF3949AB.toInt(), 3000)), "ui1"))
        val b = probe(render(project(image("ui2", 0xFF00897B.toInt(), 3000)), "ui2"))
        var p = project(a, b.copy(transition = Transition(TransitionType.SLIDE)))
        p = Edit.add(p, TrackType.TEXT, Clip(kind = ClipKind.TEXT, outMs = 2500, text = TextSpec("Hello Z Pixel")))
        p = Edit.add(p, TrackType.OVERLAY, image("pip", Color.YELLOW).copy(transform = Transform(x = 0.25f, y = -0.25f, scale = 0.35f)))
        p = Edit.add(p, TrackType.AUDIO, tone())
        Store(context).save(p.copy(name = "Demo project"))

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: EditorModel
            fun ui(block: () -> Unit) {
                scenario.onActivity { block() }
                instrumentation.waitForIdleSync()
            }
            Thread.sleep(4000)
            shot("1-home")
            scenario.onActivity { model = ViewModelProvider(it)[EditorModel::class.java] }
            ui { model.openProject(p) }
            Thread.sleep(4000)
            shot("2-editor")
            ui { model.preview.play() }
            Thread.sleep(2500)
            var reached = 0L
            ui { reached = model.preview.positionMs }
            assertTrue("playback did not advance: $reached", reached > 500)
            ui {
                model.preview.pause()
                model.preview.seek(1000)
                model.selectedId = a.id
                model.panel = Panel.FILTER
            }
            Thread.sleep(2000)
            shot("3-filters")
            ui { model.freezeFrame() }
            Thread.sleep(5000)
            var clips = 0
            ui { clips = model.project.main.clips.size }
            assertEquals("freeze frame", 4, clips)
            ui { model.undo() }
            ui { clips = model.project.main.clips.size }
            assertEquals("undo", 2, clips)
            shot("4-after-undo")
        }
    }
}
