@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.preview

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoFrameProcessor
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ScrubbingModeParameters
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SilenceMediaSource
import br.com.riseedit.core.MediaFault
import br.com.riseedit.core.MotionAnalysis
import br.com.riseedit.core.Project
import br.com.riseedit.core.TransformKeyframe
import br.com.riseedit.media.FrameCompat
import kotlin.math.min

/** Decodes the existing original/proxy track. A renderer size limit cannot turn it into a 480p decode. */
internal class FastPreview(
    context: Context,
    private val stages: Set<PreviewEffectStage> = PreviewEffectStage.entries.toSet()
) {
    private val renderState = PreviewRenderState()
    val usesFrameCompat = FrameCompat.tolerant
    val rendersCanvas get() = PreviewEffectStage.Canvas in stages
    val player: ExoPlayer = createPlayer(context, stages)
    private val replay = PreviewFrameReplay()
    private val sources = DefaultMediaSourceFactory(context)
    private val audioLayers = PreviewAudioLayers { ExoPreviewAudioOutput(context) }
    private var audioScrubbing = false
    private var audioTimelineSpeed = 1f
    private var timeline = PreviewTimeline(emptyList())
    private var projectId: String? = null
    private var slots = emptyList<PreviewSlot>()
    private var atEnd = false
    private var changingPlaylist = false
    val currentIndex: Int get() = player.currentMediaItemIndex
    val positionMs: Long get() = if (atEnd && !player.playWhenReady) {
        timeline.durationMs
    } else {
        timeline.globalPosition(
            currentIndex,
            player.currentPosition.coerceAtLeast(0),
            slots.getOrNull(currentIndex)?.unavailable == true
        )
    }

    fun sourceMs(index: Int, positionMs: Long): Long? {
        val slot = slots.getOrNull(index) ?: return null
        if (changingPlaylist || slot.unavailable || index != currentIndex) return null
        if (atEnd && !player.playWhenReady && positionMs == timeline.durationMs) return slot.endMs
        return (slot.startMs + player.currentPosition).coerceIn(slot.startMs, slot.endMs)
    }

    fun scrubbing(enabled: Boolean) {
        if (enabled) {
            audioScrubbing = true
            audioLayers.pause()
        }
        player.setScrubbingModeEnabled(enabled)
        val parameters = if (enabled) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT
        player.setSeekParameters(parameters)
        audioScrubbing = enabled
    }

    private fun createPlayer(context: Context, stages: Set<PreviewEffectStage>): ExoPlayer {
        val builder = if (stages.isEmpty()) {
            ExoPlayer.Builder(context)
        } else {
            ExoPlayer.Builder(
                context,
                PreviewRenderersFactory(
                    context,
                    FrameCompat.previewFactory(usesFrameCompat),
                    renderState,
                    stages
                )
            )
        }
        return builder.build().apply {
            setSeekParameters(SeekParameters.EXACT)
            setScrubbingModeParameters(
                ScrubbingModeParameters.DEFAULT.buildUpon()
                    .setDisabledTrackTypes(setOf(C.TRACK_TYPE_AUDIO))
                    .setShouldIncreaseCodecOperatingRate(true)
                    .build()
            )
            // Request the GL graph. The renderer registers the effects with each input stream.
            if (stages.isNotEmpty()) setVideoEffects(emptyList())
        }
    }

    fun update(
        project: Project,
        newFaults: Map<String, MediaFault>,
        analyses: Map<String, MotionAnalysis>,
        positionMs: Long
    ) {
        val previousTimeline = timeline
        val previousSlots = slots
        val previousIndex = currentIndex
        val projectChanged = projectId != project.id
        timeline = PreviewTimeline(project.clips)
        projectId = project.id
        audioLayers.update(project, timeline.durationMs)
        slots = project.clips.map { clip ->
            PreviewSlot(
                project.id,
                clip.id,
                project.previewUri(clip),
                clip.startMs,
                clip.endMs,
                if (clip.id in newFaults) clip.durationMs else null
            )
        }
        renderState.update(
            timeline, slots, analyses, project.adjustmentLayers, project.aspectRatio, project.background
        )
        requestRedraw()
        if (projectChanged || previousSlots != slots) {
            if (projectChanged || previousSlots.getOrNull(previousIndex) !in slots) replay.invalidate()
            changingPlaylist = true
            try {
                updatePlaylist(projectChanged, previousSlots, positionMs)
            } catch (error: Exception) {
                // On retry, rebuild from the model if ExoPlayer accepted only part of the edit.
                projectId = null
                throw error
            } finally {
                changingPlaylist = false
            }
        }
        if (slots.isEmpty()) return
        val index = timeline.indexAt(positionMs)
        val sameMapping = previousSlots.getOrNull(previousIndex) == slots[index] &&
            previousTimeline.starts.getOrNull(previousIndex) == timeline.starts[index] &&
            previousTimeline.clips.getOrNull(previousIndex)?.speedPoints ==
            timeline.clips[index].speedPoints
        if (player.playbackState == Player.STATE_IDLE) {
            seek(positionMs)
            player.prepare()
        } else if (!projectChanged && !sameMapping) {
            seek(positionMs)
        }
    }

    private fun updatePlaylist(
        projectChanged: Boolean,
        previous: List<PreviewSlot>,
        positionMs: Long
    ) {
        if (slots.isEmpty()) {
            player.clearMediaItems()
            stop()
            atEnd = false
            return
        }
        if (projectChanged) {
            val index = timeline.indexAt(positionMs)
            player.setMediaSources(slots.map(::mediaSource), index, seekPosition(index, positionMs))
            atEnd = positionMs >= timeline.durationMs
            return
        }
        previewPlaylistEdits(previous, slots).forEach { edit ->
            when (edit) {
                is PreviewPlaylistEdit.Add -> player.addMediaSource(
                    edit.index,
                    mediaSource(edit.slot)
                )
                is PreviewPlaylistEdit.Move -> player.moveMediaItem(edit.from, edit.to)
                is PreviewPlaylistEdit.Remove -> player.removeMediaItem(edit.index)
                is PreviewPlaylistEdit.Replace -> {
                    // Add first so ExoPlayer never exposes an empty playlist when replacing the only clip.
                    player.addMediaSource(edit.index + 1, mediaSource(edit.slot))
                    player.removeMediaItem(edit.index)
                }
            }
        }
    }

    private fun mediaSource(slot: PreviewSlot): MediaSource {
        val silenceDuration = slot.placeholderDurationMs
        if (silenceDuration != null) {
            return SilenceMediaSource.Factory().setDurationUs(silenceDuration * 1_000)
                .setTag(slot).createMediaSource()
        }
        val trim = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(slot.startMs)
            .setEndPositionMs(slot.endMs)
            .build()
        return sources.createMediaSource(
            MediaItem.Builder().setUri(slot.uri).setMediaId(slot.id).setTag(slot)
                .setClippingConfiguration(trim).build()
        )
    }

    fun seek(positionMs: Long) {
        val bounded = positionMs.coerceIn(0, timeline.durationMs)
        val index = timeline.indexAt(bounded)
        if (index < 0) return
        atEnd = bounded == timeline.durationMs
        val target = seekPosition(index, bounded)
        if (index != currentIndex || target != player.currentPosition) replay.invalidate()
        if (!audioScrubbing) audioLayers.seek(bounded)
        player.seekTo(index, target)
    }

    fun stop() {
        replay.invalidate()
        audioLayers.release()
        player.stop()
    }

    fun frameRendered() = replay.rendered()

    fun requestRedraw() = replay.request()

    fun setTransformDraft(clipId: String?, transform: TransformKeyframe?) {
        if (renderState.setDraft(projectId, clipId, transform)) requestRedraw()
    }

    private fun seekPosition(index: Int, globalMs: Long): Long {
        val slot = slots[index]
        val duration = slot.mediaDurationMs
        val local = if (slot.unavailable) {
            timeline.localOutput(
                index,
                globalMs
            )
        } else {
            timeline.sourcePosition(index, globalMs)
        }
        return local.coerceIn(0, (duration - 1).coerceAtLeast(0))
    }

    fun tick(muted: Boolean) {
        if (changingPlaylist) return
        replayIfPaused()
        val index = currentIndex
        val clip = timeline.clips.getOrNull(index) ?: return
        val unavailable = slots.getOrNull(index)?.unavailable ?: return
        val source = if (unavailable) {
            clip.sourceAt(timeline.localOutput(index, positionMs))
        } else {
            clip.startMs +
                player.currentPosition
        }
        val speed = if (unavailable) 1f else clip.speedAt(source).toFloat()
        // Curves are sampled at the playback tick; export applies their precise timestamps.
        // ExoPlayer's Sonic caps at 8×; export applies the real value (up to 10×).
        val live = speed.coerceAtMost(PREVIEW_MAX_SPEED)
        audioTimelineSpeed = live / speed
        val pitch = if (clip.keepPitch) 1f else live
        val params = player.playbackParameters
        if (params.speed != live || params.pitch != pitch) {
            player.playbackParameters = androidx.media3.common.PlaybackParameters(live, pitch)
        }
        val local = timeline.localOutput(index, positionMs)
        val fade = min(clip.fadeMs, clip.durationMs / 2)
        val envelope = if (fade <=
            0
        ) {
            1f
        } else {
            min(
                1f,
                min(
                    local.toFloat() / fade,
                    (clip.durationMs - local).toFloat() / fade
                )
            ).coerceAtLeast(0f)
        }
        // Player volume supports 0..1. Gain above one is an explicit fast-preview approximation.
        val volume = if (muted ||
            unavailable ||
            clip.muted
        ) {
            0f
        } else {
            (clip.volume * envelope).coerceIn(0f, 1f)
        }
        if (player.volume != volume) player.volume = volume
        syncAudio(muted)
    }

    fun syncAudio(muted: Boolean) {
        if (changingPlaylist || audioScrubbing || player.playbackState == Player.STATE_IDLE) {
            audioLayers.pause()
            return
        }
        audioLayers.tick(positionMs, player.isPlaying, muted, audioTimelineSpeed)
    }

    private fun replayIfPaused() {
        val state = player.playbackState
        val paused = state == Player.STATE_ENDED || (state == Player.STATE_READY && !player.playWhenReady)
        val canReplay = stages.isNotEmpty() && paused && !player.isScrubbingModeEnabled &&
            player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
        if (replay.consume(canReplay)) player.setVideoEffects(VideoFrameProcessor.REDRAW)
    }
    fun release() {
        audioLayers.release()
        player.release()
    }
}

private const val PREVIEW_MAX_SPEED = 8f
