@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package br.com.riseedit

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import br.com.riseedit.color.ColorLive
import br.com.riseedit.color.ScopesOverlay
import br.com.riseedit.core.BackgroundKind
import br.com.riseedit.core.Clip
import br.com.riseedit.core.FrameFormat
import br.com.riseedit.core.MediaFault
import br.com.riseedit.core.ScaleMode
import br.com.riseedit.core.TextLayer
import br.com.riseedit.core.Timeline
import br.com.riseedit.core.TransformKeyframe
import br.com.riseedit.core.outputAt
import br.com.riseedit.edit.FrameSampler
import br.com.riseedit.edit.PreviewEditLayer
import br.com.riseedit.edit.PreviewEditState
import br.com.riseedit.edit.PreviewItem
import br.com.riseedit.edit.PreviewLayers
import br.com.riseedit.edit.previewItems
import br.com.riseedit.editor.ProxyBus
import br.com.riseedit.media.displayMessage
import br.com.riseedit.proxy.ProxyToggle
import br.com.riseedit.tools.ColorTools
import br.com.riseedit.tools.VignetteHandle
import kotlin.math.min
import kotlinx.coroutines.launch

@Composable
fun PreviewPanel(
    vm: EditorViewModel,
    state: EditorState,
    modifier: Modifier = Modifier,
    editable: Boolean = false,
    mainSelected: Boolean = false,
    onSelect: (Boolean) -> Unit = {},
    textDraft: TextLayer? = null,
    onDraftTransform: (TextLayer) -> Unit = {},
    pickColor: ((Int) -> Unit)? = null,
    draftLookAll: Boolean = false
) {
    val player = vm.player
    val playhead by vm.previewPlayhead.collectAsState()
    val clip = state.project.clips.getOrNull(playhead.clipIndex)
        .takeIf { state.project.id == playhead.projectId }
    val edit = remember { PreviewEditState() }
    val draft = edit.draftFor(clip?.id)
    val surface = remember { PreviewSurfaceCapture() }
    val decodedRatio = decodedAspect(player)
    val sourceRatio = sourceAspect(clip, decodedRatio)
    val ratio = state.project.aspectRatio.takeIf { it > 0f } ?: sourceRatio
    val items = previewItems(
        state,
        playhead.clipIndex.takeIf { clip != null },
        playhead.sourceMs,
        ratio,
        textDraft,
        draftLookAll
    )
    SideEffect { vm.previewTransformDraft(clip?.id, draft) }
    DisposableEffect(vm) {
        onDispose { vm.previewTransformDraft(null, null) }
    }
    LaunchedEffect(vm, ColorLive.tick.intValue) { vm.redrawPreview() }

    BoxWithConstraints(
        modifier.clip(RoundedCornerShape(16.dp)).background(Color.Black)
            .then(if (editable) Modifier else Modifier.clickable(onClick = vm::togglePlay)),
        contentAlignment = Alignment.Center
    ) {
        val geometry = PreviewGeometry.of(maxWidth.value, maxHeight.value, sourceRatio, ratio, clip)
        PreviewPicture(
            vm, state, player, clip, playhead.sourceMs, geometry,
            decodedRatio ?: sourceRatio, draft, surface
        ) {
            if (editable) {
                PreviewGestures(
                    vm,
                    state,
                    edit,
                    items,
                    clip,
                    geometry,
                    textDraft,
                    mainSelected,
                    onSelect,
                    onDraftTransform,
                    pickColor
                )
            } else {
                PreviewLayers(items, edit)
            }
        }
        PreviewStatus(vm, state, clip, playhead.sourceMs, items)
        if (clip != null && state.previewFault == null) {
            ScopesOverlay(surface::capture, Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
    }
}

private data class PreviewGeometry(
    val outWidth: Float,
    val outHeight: Float,
    val videoWidth: Float,
    val videoHeight: Float,
    val ratio: Float
) {
    companion object {
        fun of(
            maxW: Float,
            maxH: Float,
            sourceRatio: Float,
            ratio: Float,
            clip: Clip?
        ): PreviewGeometry {
            val width = min(maxW, maxH * ratio)
            val height = width / ratio
            val mode = clip?.orientation?.scaleMode ?: ScaleMode.FILL
            val (fw, fh) = FrameFormat.previewContentSize(sourceRatio, ratio, mode)
            return PreviewGeometry(width, height, width * fw, height * fh, ratio)
        }
    }
}

private fun sourceAspect(clip: Clip?, decodedRatio: Float?): Float {
    val info = clip?.sourceInfo
    if (info != null && info.width > 0 && info.height > 0) {
        return if (info.rotationDegrees == 90 || info.rotationDegrees == 270) {
            info.height.toFloat() / info.width
        } else {
            info.width.toFloat() / info.height
        }
    }
    return decodedRatio ?: (16f / 9f)
}

@Composable
private fun decodedAspect(player: Player): Float? {
    var size by remember(player) { mutableStateOf(player.videoSize) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                size = videoSize
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    return if (size.width > 0 && size.height > 0) {
        size.width * size.pixelWidthHeightRatio / size.height
    } else {
        null
    }
}

@Composable
private fun PreviewPicture(
    vm: EditorViewModel,
    state: EditorState,
    player: Player,
    clip: Clip?,
    sourceMs: Long,
    geometry: PreviewGeometry,
    decodedRatio: Float,
    draft: TransformKeyframe?,
    surface: PreviewSurfaceCapture,
    layers: @Composable BoxScope.() -> Unit
) {
    val (outWidth, outHeight, videoWidth, videoHeight) = geometry
    val canvas = vm.previewRendersCanvas
    val bg = state.project.background
    val background = if (!canvas &&
        clip?.orientation?.scaleMode == ScaleMode.FIT &&
        bg.kind == BackgroundKind.COLOR
    ) {
        Color(bg.color)
    } else {
        Color.Black
    }
    Box(
        Modifier.size(outWidth.dp, outHeight.dp).clip(RectangleShape).background(background),
        contentAlignment = Alignment.Center
    ) {
        val placement = when {
            canvas -> Modifier.mapCanvas(outWidth, outHeight, decodedRatio)
            clip != null -> Modifier.requiredSize(videoWidth.dp, videoHeight.dp)
                .fallbackTransform(clip, sourceMs, draft)
            else -> Modifier.fillMaxSize()
        }
        PlayerSurface(player, surface, placement, state.previewFault == null)
        if (state.project.clips.isEmpty()) {
            Text("PRÉVIA", color = Color.Gray)
        } else if (state.previewFault != null) {
            PreviewFaultMessage(state.previewFault)
        } else {
            if (clip != null && vm.scrubPending) {
                ScrubThumbnail(state.project.previewUri(clip), clip, sourceMs, draft, geometry)
            }
            layers()
        }
    }
}

private class PreviewSurfaceCapture {
    var view: PlayerView? = null

    fun capture(width: Int): Bitmap? {
        val texture = view?.videoSurfaceView as? TextureView ?: return null
        if (!texture.isAvailable || texture.width == 0 || texture.height == 0) return null
        val height = (texture.height * width / texture.width).coerceAtLeast(1)
        return try {
            texture.getBitmap(width, height)
        } catch (_: IllegalStateException) {
            null
        }
    }
}

/** The GL graph fits to its surface. Keep that surface at the decoded ratio and scale the view. */
private fun Modifier.mapCanvas(width: Float, height: Float, decodedRatio: Float): Modifier {
    val surfaceWidth = min(width, height * decodedRatio)
    val surfaceHeight = surfaceWidth / decodedRatio
    if (surfaceWidth <= 0f || surfaceHeight <= 0f) return this
    return requiredSize(surfaceWidth.dp, surfaceHeight.dp).graphicsLayer {
        scaleX = width / surfaceWidth
        scaleY = height / surfaceHeight
    }
}

// AndroidView supplies its parent after the factory returns.
@SuppressLint("InflateParams")
@Composable
private fun PlayerSurface(
    player: Player,
    capture: PreviewSurfaceCapture,
    modifier: Modifier,
    visible: Boolean
) {
    AndroidView(
        factory = { context ->
            val layout = LayoutInflater.from(context).inflate(R.layout.preview_player, null)
            (layout as PlayerView).apply {
                setEnableComposeSurfaceSyncWorkaround(true)
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
            }
        },
        update = { view ->
            capture.view = view
            view.alpha = if (visible) 1f else 0f
            if (view.player !== player) view.player = player
        },
        modifier = modifier,
        onRelease = {
            capture.view = null
            it.player = null
        }
    )
}

@Composable
private fun ScrubThumbnail(
    uri: String,
    clip: Clip,
    sourceMs: Long,
    draft: TransformKeyframe?,
    geometry: PreviewGeometry
) {
    val bitmap = MediaAssets.nearestCached(uri, sourceMs) ?: return
    Image(
        bitmap.asImageBitmap(),
        contentDescription = null,
        modifier = Modifier.requiredSize(geometry.videoWidth.dp, geometry.videoHeight.dp)
            .fallbackTransform(clip, sourceMs, draft),
        contentScale = ContentScale.FillBounds
    )
}

private fun Modifier.fallbackTransform(
    clip: Clip,
    sourceMs: Long,
    draft: TransformKeyframe?
): Modifier = graphicsLayer {
    val key = draft ?: Timeline.keyframe(clip, sourceMs)
    val orientation = clip.orientation
    scaleX = key.scale * if (orientation.flipHorizontal) -1f else 1f
    scaleY = key.scale * if (orientation.flipVertical) -1f else 1f
    rotationZ = -(key.rotation + orientation.rotationDegrees)
    translationX = key.x * size.width / 2
    translationY = -key.y * size.height / 2
    val fade = min(clip.fadeMs, clip.durationMs / 2)
    val localMs = clip.outputAt(sourceMs) ?: 0L
    val gain = if (fade > 0) min(localMs, clip.durationMs - localMs).toFloat() / fade else 1f
    alpha = key.opacity * gain.coerceIn(0f, 1f)
}

@Composable
private fun PreviewFaultMessage(fault: MediaFault) {
    val tech = (fault as? MediaFault.PreviewFailed)?.technical
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.padding(16.dp)) {
        Text(fault.displayMessage(), style = MaterialTheme.typography.bodySmall)
        if (tech != null) {
            Text(
                if (open) "Ocultar detalhes ▲" else "Detalhes técnicos ▼",
                Modifier.clickable { open = !open }.padding(top = 8.dp),
                color = Color.Gray,
                style = MaterialTheme.typography.labelSmall
            )
            if (open) Text(tech, color = Color.Gray, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun BoxScope.PreviewGestures(
    vm: EditorViewModel,
    state: EditorState,
    edit: PreviewEditState,
    items: List<PreviewItem>,
    clip: Clip?,
    geometry: PreviewGeometry,
    textDraft: TextLayer?,
    mainSelected: Boolean,
    onSelect: (Boolean) -> Unit,
    onDraftTransform: (TextLayer) -> Unit,
    pickColor: ((Int) -> Unit)?
) {
    val selected = textDraft?.id ?: state.layerId ?: clip?.id?.takeIf { mainSelected }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = if (pickColor != null && clip != null) {
        { u: Float, v: Float ->
            scope.launch {
                FrameSampler.sample(context, clip, vm.previewSourceMs, u, v)?.let(pickColor)
            }
            Unit
        }
    } else {
        null
    }
    PreviewEditLayer(
        vm,
        state,
        edit,
        items,
        selected,
        onSelect,
        textDraft?.id,
        onDraftTransform,
        pick
    )
    if (ColorTools.vignetteCenter != null) {
        Box(
            Modifier.align(Alignment.Center)
                .requiredSize(geometry.videoWidth.dp, geometry.videoHeight.dp)
        ) { VignetteHandle() }
    }
    MaskHandleLayer(state, geometry)
}

@Composable
private fun BoxScope.PreviewStatus(
    vm: EditorViewModel,
    state: EditorState,
    clip: Clip?,
    sourceMs: Long,
    items: List<PreviewItem>
) {
    val project = state.project
    val available = (project.clips + project.overlays.map { it.clip }).any { it.hasPreviewProxy }
    val generating = ProxyBus.state.collectAsState().value.active
    if (available || generating) {
        ProxyToggle(
            available,
            project.useProxies,
            generating,
            Modifier.align(Alignment.BottomStart).padding(8.dp),
            vm::useProxies
        )
    }
    if (state.comparing) {
        Text(
            "Original · sem estabilização",
            Modifier.align(Alignment.CenterStart).padding(8.dp),
            style = MaterialTheme.typography.labelSmall
        )
    }
    val notice = when {
        state.motionAnalyses.values.any { it.previewPaused } -> "Prévia pausada durante a análise"
        state.previewFault != null || clip == null -> null
        vm.previewLimitedEffects -> "Prévia com efeitos limitados"
        items.any { it is PreviewItem.Overlay } -> "Camada de vídeo em miniatura"
        clip.speedAt(sourceMs) > 8 -> "Velocidade aproximada na prévia"
        else -> null
    }
    if (notice != null) {
        Text(
            notice,
            Modifier.align(Alignment.BottomCenter)
                .background(Color.Black.copy(alpha = 0.7f)).padding(6.dp)
                .semantics { contentDescription = "Aviso da prévia" },
            style = MaterialTheme.typography.labelSmall
        )
    }
}

/**
 * Mask handles over the preview while the Máscara tool is open: clip = video frame box (same
 * coords as the take shader), layer = output frame, overlay = the overlay's own box (rotated).
 */
@Composable
private fun MaskHandleLayer(state: EditorState, geometry: PreviewGeometry) {
    val (outWidth, outHeight, videoWidth, videoHeight, outputRatio) = geometry
    val live = br.com.riseedit.tools.MaskLive
    val owner = live.owner ?: return
    if (live.shown.none { it.isGeometric }) return
    val handles = @Composable { m: Modifier ->
        br.com.riseedit.tools.MaskHandles(
            live.shown,
            live.selectedId,
            { live.selectedId = it },
            { id, g -> live.onGeom?.invoke(id, g) },
            m
        )
    }
    when (owner) {
        br.com.riseedit.tools.MaskOwner.CLIP -> Box(
            Modifier.requiredSize(videoWidth.dp, videoHeight.dp)
        ) {
            handles(Modifier)
        }
        br.com.riseedit.tools.MaskOwner.LAYER -> Box(
            Modifier.requiredSize(outWidth.dp, outHeight.dp)
        ) {
            handles(Modifier)
        }
        br.com.riseedit.tools.MaskOwner.OVERLAY -> {
            val o = state.project.overlays.firstOrNull { it.id == live.ownerId } ?: return
            val t = o.transformAt((state.positionMs - o.offsetMs).coerceAtLeast(0))
            val (fw, fh) = 1f to outputRatio / br.com.riseedit.edit.overlayAspect(o.clip)
            val w = fw * t.scale * outWidth
            val h = fh * t.scale * outHeight
            val cx = (t.x + 1) / 2 * outWidth
            val cy = (1 - t.y) / 2 * outHeight
            Box(Modifier.requiredSize(outWidth.dp, outHeight.dp)) {
                Box(
                    Modifier.offset(
                        (cx - w / 2).dp,
                        (cy - h / 2).dp
                    ).size(w.coerceAtLeast(1f).dp, h.coerceAtLeast(1f).dp)
                        .graphicsLayer { rotationZ = -t.rotation }
                ) { handles(Modifier) }
            }
        }
    }
}
