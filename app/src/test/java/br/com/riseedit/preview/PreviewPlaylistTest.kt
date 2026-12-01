package br.com.riseedit.preview

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewPlaylistTest {
    private val a = slot("a")
    private val b = slot("b")
    private val c = slot("c")

    @Test
    fun trimAndSplitPreserveUnaffectedSlots() {
        val trimmed = b.copy(endMs = 600)
        val split = slot("split").copy(startMs = 600)
        assertEquals(
            listOf(PreviewPlaylistEdit.Replace(1, trimmed), PreviewPlaylistEdit.Add(2, split)),
            previewPlaylistEdits(listOf(a, b, c), listOf(a, trimmed, split, c))
        )
    }

    @Test
    fun deletingOrReorderingMovesOnlyWhatIsNeeded() {
        assertEquals(
            listOf(PreviewPlaylistEdit.Remove(0)),
            previewPlaylistEdits(listOf(a, b, c), listOf(b, c))
        )
        assertEquals(
            listOf(PreviewPlaylistEdit.Move(2, 0)),
            previewPlaylistEdits(listOf(a, b, c), listOf(c, a, b))
        )
    }

    @Test
    fun aProxyOrMissingClipReplacesOnlyItsOwnMediaSource() {
        val proxy = a.copy(uri = "file:///proxy.mp4")
        val missing = b.copy(placeholderDurationMs = 750)
        assertEquals(
            listOf(PreviewPlaylistEdit.Replace(0, proxy), PreviewPlaylistEdit.Replace(1, missing)),
            previewPlaylistEdits(listOf(a, b, c), listOf(proxy, missing, c))
        )
    }

    private fun slot(id: String) = PreviewSlot("project", id, "file:///source.mp4", 0, 1_000, null)
}
