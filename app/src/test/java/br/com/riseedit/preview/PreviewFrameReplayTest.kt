package br.com.riseedit.preview

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewFrameReplayTest {
    @Test
    fun coalescesChangesUntilThePausedFrameCanBeReplayed() {
        val replay = PreviewFrameReplay()
        replay.request()
        replay.request()
        assertFalse(replay.consume(canReplay = true))

        replay.rendered()
        assertFalse(replay.consume(canReplay = false))
        assertTrue(replay.consume(canReplay = true))
        assertFalse(replay.consume(canReplay = true))
    }

    @Test
    fun aSeekWaitsForTheNewFrameBeforeReplayingAnEdit() {
        val replay = PreviewFrameReplay()
        replay.rendered()
        replay.request()
        replay.invalidate()
        assertFalse(replay.consume(canReplay = true))
        replay.rendered()
        assertTrue(replay.consume(canReplay = true))
    }
}
