package br.com.riseedit.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import br.com.riseedit.MediaThumbnail
import br.com.riseedit.MotionAnalysisProgress
import br.com.riseedit.RiseWhite

@Composable
internal fun BoxScope.TimelineClip(
    entry: TimelineEntry,
    ui: TimelineUiState,
    actions: TimelineActions,
    motion: MotionAnalysisProgress? = null
) {
    TimelinePerfProbe.clipCalls++
    val density = LocalDensity.current.density
    val left = ui.viewport.pxAtTime(entry.startUs)
    val right = ui.viewport.pxAtTime(entry.endUs)
    val visibleLeft = left.coerceAtLeast(0.0)
    val visibleRight = right.coerceAtMost(ui.viewport.widthPx)
    if (visibleRight <= visibleLeft) return
    TimelinePerfProbe.clipEmitted++
    Box(
        Modifier.offset(x = (visibleLeft / density).dp)
            .width(((visibleRight - visibleLeft) / density).dp).fillMaxHeight()
            .clip(RoundedCornerShape(6.dp)).background(entry.color.copy(alpha = 0.3f))
            .clipSemantics(entry, actions, motion)
    ) {
        ClipBackground(
            entry,
            left - visibleLeft,
            ui.viewport.pixelsPerSecond,
            visibleRight - visibleLeft
        )
        Text(
            entry.name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.6f)).padding(3.dp)
        )
        KeyDiamonds(entry, left - visibleLeft, ui.viewport.pixelsPerSecond)
        ClipAnalysisProgress(motion?.fraction)
        Box(
            Modifier.fillMaxSize().border(
                if (entry.selected) 2.dp else if (ui.hoverId == entry.id) 1.5.dp else 1.dp,
                when {
                    entry.selected -> Color.White
                    ui.hoverId == entry.id -> Color.White.copy(alpha = 0.7f)
                    else -> entry.color
                },
                RoundedCornerShape(6.dp)
            )
        )
    }
    if (entry.selected &&
        (entry.mainIndex != null || entry.overlay != null || entry.audio != null)
    ) {
        if (left in 0.0..ui.viewport.widthPx) TrimHandle(left.toFloat(), "Aresta inicial")
        if (right in 0.0..ui.viewport.widthPx) TrimHandle(right.toFloat(), "Aresta final")
    }
}

private fun Modifier.clipSemantics(
    entry: TimelineEntry,
    actions: TimelineActions,
    motion: MotionAnalysisProgress?
): Modifier = semantics {
    val selection = if (entry.selected) ", selecionado" else ""
    contentDescription = "Clipe ${entry.name}$selection"
    if (motion != null) {
        stateDescription = motion.fraction?.let { "Análise ${(it * 100).toInt()}%" }
            ?: "Na fila de análise"
    }
    onClick("Selecionar clipe") {
        actions.select(entry)
        true
    }
}

@Composable
private fun BoxScope.ClipAnalysisProgress(fraction: Float?) {
    if (fraction == null) return
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().height(3.dp)
    )
}

/**
 * Film strip anchored to source time ([br.com.riseedit.core.timeline.FilmStrip]): each tile is a
 * fixed source interval for the current zoom, positioned by real time (speed included) and cut at
 * the clip edges by the parent clip, so trimming reveals/hides frames live instead of stretching.
 * [originPx] = clip left edge relative to this box (≤ 0 when scrolled off screen).
 */
@Composable
private fun ClipBackground(
    entry: TimelineEntry,
    originPx: Double,
    pxPerSecond: Double,
    widthPx: Double
) {
    val clip = entry.clip
    if (clip != null && clip.uri != br.com.riseedit.core.AdjustmentLayer.URI) {
        val density = LocalDensity.current.density
        val tiles = br.com.riseedit.core.timeline.FilmStrip.tiles(
            clip,
            pxPerSecond,
            br.com.riseedit.settings.SettingsStore.current.thumbs.tileDp * density,
            visibleFromPx = -originPx,
            visibleToPx = widthPx - originPx
        )
        tiles.forEach { t ->
            androidx.compose.runtime.key(t.sourceMs) {
                MediaThumbnail(
                    clip.effectiveUri(true),
                    t.sourceMs.coerceIn(0, clip.sourceDurationMs - 1),
                    Modifier.offset(x = ((originPx + t.xPx) / density).dp)
                        .width((t.widthPx / density).dp).fillMaxHeight()
                )
            }
        }
    }
    entry.audio?.let { TimelineWaveform(it) }
}

@Composable
private fun BoxScope.TrimHandle(x: Float, label: String) {
    val density = LocalDensity.current.density
    Box(
        Modifier.offset(x = (x / density - 8).dp).width(16.dp).fillMaxHeight()
            .background(RiseWhite, RoundedCornerShape(4.dp)).semantics {
                contentDescription = label
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.width(
                3.dp
            ).fillMaxHeight(0.55f).background(Color.Black, RoundedCornerShape(2.dp))
        )
    }
}

@Composable
private fun KeyDiamonds(entry: TimelineEntry, shiftPx: Double, pixelsPerSecond: Double) {
    if (entry.keyOffsetsUs.isEmpty()) return
    Canvas(Modifier.fillMaxSize()) {
        val r = 4.5f * density
        val y = r + 2 * density
        entry.keyOffsetsUs.forEach { us ->
            val x = (shiftPx + us * pixelsPerSecond / 1_000_000).toFloat()
            if (x < -r || x > size.width + r) return@forEach
            val path = Path().apply {
                moveTo(x, y - r)
                lineTo(x + r, y)
                lineTo(x, y + r)
                lineTo(x - r, y)
                close()
            }
            drawPath(path, RiseWhite)
            drawPath(path, Color.Black, style = Stroke(density))
        }
    }
}
