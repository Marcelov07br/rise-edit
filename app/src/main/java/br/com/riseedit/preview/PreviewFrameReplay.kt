package br.com.riseedit.preview

/** Coalesces edits until a paused player has a displayed frame from its current input. */
internal class PreviewFrameReplay {
    private var hasFrame = false
    private var pending = false

    fun invalidate() {
        hasFrame = false
    }
    fun rendered() {
        hasFrame = true
    }
    fun request() {
        pending = true
    }

    fun consume(canReplay: Boolean): Boolean {
        if (!canReplay || !hasFrame || !pending) return false
        pending = false
        return true
    }
}
