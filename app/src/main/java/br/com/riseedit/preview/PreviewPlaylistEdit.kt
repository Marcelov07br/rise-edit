package br.com.riseedit.preview

/** A slot retains its decoder when a project edit leaves its source and trim intact. */
internal sealed interface PreviewPlaylistEdit {
    data class Add(val index: Int, val slot: PreviewSlot) : PreviewPlaylistEdit
    data class Remove(val index: Int) : PreviewPlaylistEdit
    data class Move(val from: Int, val to: Int) : PreviewPlaylistEdit
    data class Replace(val index: Int, val slot: PreviewSlot) : PreviewPlaylistEdit
}

internal fun previewPlaylistEdits(
    previous: List<PreviewSlot>,
    requested: List<PreviewSlot>
): List<PreviewPlaylistEdit> = buildList {
    val pending = previous.toMutableList()
    val wantedIds = requested.mapTo(hashSetOf()) { it.id }
    for (index in pending.indices.reversed()) {
        if (pending[index].id !in wantedIds) {
            pending.removeAt(index)
            add(PreviewPlaylistEdit.Remove(index))
        }
    }
    requested.forEachIndexed { index, slot ->
        if (pending.getOrNull(index) == slot) return@forEachIndexed
        val relative = pending.subList(index, pending.size).indexOfFirst { it.id == slot.id }
        if (relative == -1) {
            pending.add(index, slot)
            add(PreviewPlaylistEdit.Add(index, slot))
            return@forEachIndexed
        }
        if (relative > 0) {
            val from = index + relative
            pending.add(index, pending.removeAt(from))
            add(PreviewPlaylistEdit.Move(from, index))
        }
        if (pending[index] != slot) {
            pending[index] = slot
            add(PreviewPlaylistEdit.Replace(index, slot))
        }
    }
    for (index in pending.lastIndex downTo requested.size) {
        add(PreviewPlaylistEdit.Remove(index))
    }
}
