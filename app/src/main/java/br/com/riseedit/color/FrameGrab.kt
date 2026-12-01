package br.com.riseedit.color

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log

internal fun grab(context: Context, uri: String, sourceMs: Long, max: Int = 1280): Bitmap? {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(context, Uri.parse(uri))
        r.getScaledFrameAtTime(sourceMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST, max, max)
            ?.let {
                if (it.config ==
                    Bitmap.Config.ARGB_8888
                ) {
                    it
                } else {
                    it.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
    } catch (error: RuntimeException) {
        Log.w("RiseColor", "Frame grab error", error)
        null
    } finally {
        r.release()
    }
}
