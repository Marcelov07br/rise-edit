@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit.preview

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.common.VideoFrameProcessor
import androidx.media3.effect.SingleInputVideoGraph
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.PlaybackVideoGraphWrapper
import androidx.media3.exoplayer.video.VideoFrameReleaseControl
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.exoplayer.video.VideoSink
import br.com.riseedit.diagnostics.Diagnostics

internal class PreviewRenderersFactory(
    context: Context,
    private val frameProcessor: VideoFrameProcessor.Factory?,
    private val renderState: PreviewRenderState,
    private val stages: Set<PreviewEffectStage>
) : DefaultRenderersFactory(context) {
    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>
    ) {
        val builder = MediaCodecVideoRenderer.Builder(context)
            .setCodecAdapterFactory(getCodecAdapterFactory())
            .setMediaCodecSelector(mediaCodecSelector)
            .setEnableDecoderFallback(enableDecoderFallback)
            .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
            .setEventHandler(eventHandler)
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
        out.add(PreviewVideoRenderer(builder, frameProcessor, renderState, stages))
    }
}

private class PreviewVideoRenderer(
    builder: MediaCodecVideoRenderer.Builder,
    private val frameProcessor: VideoFrameProcessor.Factory?,
    private val renderState: PreviewRenderState,
    private val stages: Set<PreviewEffectStage>
) : MediaCodecVideoRenderer(builder) {
    private data class StreamKey(val startUs: Long, val offsetUs: Long)
    private data class Stream(val slot: PreviewSlot, val windowOffsetUs: Long)
    private data class Registration(val periodUid: Any, val stream: Stream?)

    private val streams = linkedMapOf<StreamKey, Registration>()
    private val period = Timeline.Period()
    private val window = Timeline.Window()

    // Media3 1.9 exposes this renderer hook, but its return type is library-group scoped.
    // Keep the dependency local to the graph override that installs FrameCompat.
    @SuppressLint("RestrictedApi")
    override fun createPlaybackVideoGraphWrapper(
        context: Context,
        videoFrameReleaseControl: VideoFrameReleaseControl
    ): PlaybackVideoGraphWrapper {
        val factory = frameProcessor
            ?: return super.createPlaybackVideoGraphWrapper(context, videoFrameReleaseControl)
        return PlaybackVideoGraphWrapper.Builder(context, videoFrameReleaseControl)
            .setVideoGraphFactory(SingleInputVideoGraph.Factory(factory))
            .setEnablePlaylistMode(true)
            .experimentalSetLateThresholdToDropInputUs(C.TIME_UNSET)
            .setClock(clock)
            .build()
    }

    override fun onStreamChanged(
        formats: Array<Format>,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId
    ) {
        // Input can advance before the previous stream's last output buffer.
        val uid = mediaPeriodId.periodUid
        streams[StreamKey(startPositionUs, offsetUs)] = Registration(uid, findStream(uid))
        super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId)
    }

    private fun findStream(uid: Any): Stream? {
        val index = timeline.getIndexOfPeriod(uid)
        if (index == C.INDEX_UNSET) return null
        timeline.getPeriod(index, period)
        val item = timeline.getWindow(period.windowIndex, window).mediaItem
        val slot = item.localConfiguration?.tag as? PreviewSlot ?: return null
        return Stream(slot, period.positionInWindowUs)
    }

    override fun changeVideoSinkInputStream(
        videoSink: VideoSink,
        inputType: Int,
        format: Format,
        firstFrameReleaseInstruction: Int
    ) {
        val key = StreamKey(outputStreamStartPositionUs, outputStreamOffsetUs)
        val stream = streams[key]?.let { it.stream ?: findStream(it.periodUid) }
        val effects = if (stream == null) {
            Diagnostics.log("prévia", "rápida: trecho sem identificação no renderer")
            emptyList()
        } else {
            streams.keys.removeAll(streams.keys.takeWhile { it != key }.toSet())
            val clock = PreviewFrameClock(
                key.offsetUs,
                stream.windowOffsetUs,
                bufferTimestampAdjustmentUs,
                stream.slot.startMs,
                stream.slot.endMs
            )
            renderState.bind(stream.slot, clock)?.asEffects(stages).orEmpty()
        }
        videoSink.onInputStreamChanged(
            inputType,
            format,
            key.startUs,
            firstFrameReleaseInstruction,
            effects
        )
    }

    override fun onDisabled() {
        try {
            super.onDisabled()
        } finally {
            streams.clear()
        }
    }
}
