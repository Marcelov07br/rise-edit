package br.com.riseedit.preview

import br.com.riseedit.core.MediaFault

internal data class PlayheadSnapshot(
    val projectId: String,
    val positionMs: Long = 0,
    val sourceMs: Long = 0,
    val clipIndex: Int = -1,
    val playing: Boolean = false,
    val fault: MediaFault? = null
)

internal fun PreviewTimeline.samplePlayhead(
    projectId: String,
    positionMs: Long,
    fast: FastPreview?,
    playing: Boolean,
    faultFor: (String) -> MediaFault?
): PlayheadSnapshot {
    val index = fast?.currentIndex?.takeIf { it in clips.indices } ?: indexAt(positionMs)
    val clip = clips.getOrNull(index)
    val sourceMs = fast?.sourceMs(index, positionMs)
        ?: clip?.sourceAt(localOutput(index, positionMs))
        ?: 0
    return PlayheadSnapshot(
        projectId,
        positionMs,
        sourceMs,
        index,
        playing,
        clip?.let {
            faultFor(it.id)
        }
    )
}
