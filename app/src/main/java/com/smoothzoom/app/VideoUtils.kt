package com.smoothzoom.app

import android.content.ContentValues
import android.content.Context
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object VideoUtils {

    /** Size is as the video is *displayed* (rotation already applied). */
    data class Info(val width: Int, val height: Int, val durationMs: Long)

    fun probe(context: Context, uri: Uri): Info? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (rot == 90 || rot == 270) {
                val t = w; w = h; h = t
            }
            Info(w, h, dur)
        } catch (e: Exception) {
            null
        } finally {
            r.release()
        }
    }

    fun timestampName(): String =
        "SmoothZoom_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    /** Copies an exported file into Movies/SmoothZoom and returns its gallery Uri. */
    fun saveToGallery(context: Context, file: File): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, timestampName() + ".mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SmoothZoom")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            if (Build.VERSION.SDK_INT >= 29) {
                val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            null
        }
    }
}

object Ui {

    fun findTextureView(v: View?): TextureView? {
        if (v is TextureView) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                findTextureView(v.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    /** Cheap live colour preview of a filter on a TextureView. */
    fun applyPreviewFilter(tv: TextureView?, filter: VideoFilter) {
        if (tv == null) return
        val m = filter.previewMatrix
        if (m == null) {
            tv.setLayerType(View.LAYER_TYPE_NONE, null)
        } else {
            val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(m) }
            tv.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        }
    }

    /** Fills [container] with one chip per filter; [onSelect] gets the index. */
    fun buildFilterChips(
        context: Context,
        container: LinearLayout,
        selected: Int,
        onSelect: (Int) -> Unit
    ) {
        container.removeAllViews()
        val density = context.resources.displayMetrics.density
        Filters.all.forEachIndexed { index, filter ->
            val chip = TextView(context).apply {
                text = filter.name
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 13f
                setPadding((14 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
                setBackgroundResource(R.drawable.bg_chip)
                isSelected = index == selected
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (8 * density).toInt() }
                setOnClickListener {
                    for (i in 0 until container.childCount) container.getChildAt(i).isSelected = i == index
                    // selected chip uses dark text on the amber background
                    for (i in 0 until container.childCount) {
                        (container.getChildAt(i) as TextView)
                            .setTextColor(if (i == index) 0xFF1A1200.toInt() else 0xFFFFFFFF.toInt())
                    }
                    onSelect(index)
                }
            }
            if (index == selected) chip.setTextColor(0xFF1A1200.toInt())
            container.addView(chip)
        }
    }
}
