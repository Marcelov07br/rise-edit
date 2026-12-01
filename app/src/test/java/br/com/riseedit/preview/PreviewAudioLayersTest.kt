package br.com.riseedit.preview

import br.com.riseedit.core.AudioClip
import br.com.riseedit.core.Clip
import br.com.riseedit.core.Project
import br.com.riseedit.core.timeline.AudioSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewAudioLayersTest {
    private val outputs = mutableListOf<TestOutput>()
    private val layers = PreviewAudioLayers { TestOutput().also(outputs::add) }

    @Test
    fun plays120SequentialSoundsWithAtMostSixReusedPlayers() {
        val sounds = List(120) { index ->
            sound("sfx-$index", offset = index * 400L)
        }
        open(sounds)
        for (sound in sounds) {
            tick(sound.offsetMs)
            assertEquals(sound.id, outputs.single { it.running }.item?.audio?.id)
        }

        assertEquals(6, outputs.size)
        layers.seek(0)
        tick(0)
        assertEquals(sounds.first().id, outputs.single { it.running }.item?.audio?.id)
        assertEquals(6, outputs.size)
    }

    @Test
    fun adjustsSpeedForSmallDriftAndSeeksOnAJump() {
        open(listOf(sound("music", offset = 2_000, length = 8_000)))
        tick(2_000)
        val output = outputs.single()
        output.positionMs = 960
        tick(3_000)
        assertEquals(1.03f, output.speed, 0f)
        assertTrue(output.seeks.isEmpty())

        output.positionMs = 1_046
        tick(3_033)
        assertEquals(1f, output.speed, 0f)

        output.positionMs = 2_050
        tick(4_000)
        assertEquals(0.97f, output.speed, 0f)
        assertTrue(output.seeks.isEmpty())

        output.positionMs = 2_300
        tick(5_000)
        assertEquals(listOf(3_000L), output.seeks)
        assertFalse(output.running)
        tick(5_020, timelineSpeed = 0.8f)
        assertTrue(output.running)
        assertEquals(0.8f, output.speed, 0f)
    }

    @Test
    fun seeksImmediatelyWhilePausedAndRetainsGainAndMuteOnResume() {
        val music = sound("music", length = 8_000).copy(volume = 0.8f, fadeMs = 500)
        open(listOf(music))
        tick(0)
        val output = outputs.single()
        layers.seek(250)
        assertEquals(listOf(250L), output.seeks)
        assertFalse(output.running)

        tick(250)
        assertEquals(0.4f, output.gain, 1e-6f)
        assertTrue(output.running)
        tick(250, muted = true)
        assertEquals(0f, output.gain, 0f)
        assertTrue(output.running)
        layers.pause()
        assertFalse(output.running)
    }

    @Test
    fun freesThePoolOnStopAndSeparatesFailuresFromOtherSounds() {
        val broken = sound("broken", length = 2_000)
        val working = sound("working", length = 2_000)
        open(listOf(broken, working))
        tick(0)
        outputs.first { it.item?.audio == broken }.failed = true
        tick(30)
        assertEquals(working, outputs.single { it.running }.item?.audio)

        layers.seek(0)
        tick(0)
        assertEquals(working, outputs.single { it.running }.item?.audio)
        layers.release()
        assertTrue(outputs.all { it.released && !it.running })

        tick(0)
        assertEquals(working, outputs.single { it.running }.item?.audio)
    }

    private fun open(audio: List<AudioClip>) {
        val project = Project(
            clips = listOf(Clip(uri = "video", name = "Video", sourceDurationMs = 60_000)),
            audio = audio
        )
        layers.update(project, project.durationMs)
    }

    private fun tick(position: Long, muted: Boolean = false, timelineSpeed: Float = 1f) {
        layers.tick(position, playing = true, muted, timelineSpeed)
    }

    private fun sound(id: String, offset: Long = 0, length: Long = 400) = AudioClip(
        id = id,
        uri = "file:///$id.m4a",
        name = id,
        sourceDurationMs = length,
        offsetMs = offset,
        fadeMs = 0
    )

    private class TestOutput : PreviewAudioOutput {
        override var positionMs = 0L
        override val ready get() = item != null && !failed
        override var running = false
        override var failed = false
        var item: AudioSchedule.Item? = null
        var released = false
        var gain = 0f
        var speed = 1f
        val seeks = mutableListOf<Long>()

        override fun load(item: AudioSchedule.Item, positionMs: Long) {
            this.item = item
            this.positionMs = positionMs
            failed = false
        }

        override fun seek(positionMs: Long) {
            seeks += positionMs
            this.positionMs = positionMs
        }

        override fun play(gain: Float, speed: Float) {
            this.gain = gain
            this.speed = speed
            running = true
        }

        override fun pause() {
            running = false
            gain = 0f
            speed = 1f
        }

        override fun clear() {
            pause()
            item = null
        }

        override fun release() {
            clear()
            released = true
        }
    }
}
