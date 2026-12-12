package com.smoothzoom.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.android.material.materialswitch.MaterialSwitch
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.min

class EditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FILTER = "filter"
    }

    private lateinit var uri: Uri
    private lateinit var info: VideoUtils.Info
    private lateinit var player: ExoPlayer

    private lateinit var videoFrame: AspectRatioFrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var focusMarker: View
    private lateinit var playBtn: Button
    private lateinit var seekBar: SeekBar
    private lateinit var filterRow: LinearLayout
    private lateinit var hint4k: TextView
    private lateinit var zoomSwitch: MaterialSwitch
    private lateinit var endSeek: SeekBar
    private lateinit var endText: TextView
    private lateinit var startSeek: SeekBar
    private lateinit var startText: TextView
    private lateinit var lenSeek: SeekBar
    private lateinit var lenText: TextView
    private lateinit var resGroup: RadioGroup
    private lateinit var exportBtn: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var shareBtn: Button

    private var filterIndex = 0
    private var focusX = 0.5f // 0..1, origin top-left
    private var focusY = 0.5f
    private var userSeeking = false

    private var transformer: Transformer? = null
    private var exportFile: File? = null
    private var savedUri: Uri? = null
    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private val storagePerm =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startExport()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = intent.data
        val probed = data?.let { VideoUtils.probe(this, it) }
        if (data == null || probed == null) {
            Toast.makeText(this, R.string.editor_open_fail, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        uri = data
        info = probed
        filterIndex = intent.getIntExtra(EXTRA_FILTER, 0).coerceIn(0, Filters.all.size - 1)

        setContentView(R.layout.activity_editor)
        bindViews()
        setupPlayer()
        setupControls()
    }

    private fun bindViews() {
        videoFrame = findViewById(R.id.videoFrame)
        playerView = findViewById(R.id.playerView)
        focusMarker = findViewById(R.id.focusMarker)
        playBtn = findViewById(R.id.playBtn)
        seekBar = findViewById(R.id.seekBar)
        filterRow = findViewById(R.id.filterRow)
        hint4k = findViewById(R.id.hint4k)
        zoomSwitch = findViewById(R.id.zoomSwitch)
        endSeek = findViewById(R.id.endSeek)
        endText = findViewById(R.id.endText)
        startSeek = findViewById(R.id.startSeek)
        startText = findViewById(R.id.startText)
        lenSeek = findViewById(R.id.lenSeek)
        lenText = findViewById(R.id.lenText)
        resGroup = findViewById(R.id.resGroup)
        exportBtn = findViewById(R.id.exportBtn)
        progressBar = findViewById(R.id.progressBar)
        statusText = findViewById(R.id.statusText)
        shareBtn = findViewById(R.id.shareBtn)
    }

    // ---------------------------------------------------------------- preview

    private fun setupPlayer() {
        videoFrame.setAspectRatio(info.width.toFloat() / info.height.toFloat())
        player = ExoPlayer.Builder(this).build().also {
            playerView.player = it
            it.setMediaItem(MediaItem.fromUri(uri))
            it.repeatMode = Player.REPEAT_MODE_ALL
            it.prepare()
            it.playWhenReady = true
        }
        applyFilterPreview()
        videoFrame.post { updateMarker() }
    }

    private fun applyFilterPreview() {
        val tv = Ui.findTextureView(playerView.videoSurfaceView)
        Ui.applyPreviewFilter(tv, Filters.all[filterIndex])
    }

    private val tick = object : Runnable {
        override fun run() {
            val z = zoomAtMs(player.currentPosition)
            playerView.pivotX = focusX * playerView.width
            playerView.pivotY = focusY * playerView.height
            playerView.scaleX = z
            playerView.scaleY = z
            if (!userSeeking && info.durationMs > 0) {
                seekBar.progress = (player.currentPosition * 1000L / info.durationMs).toInt().coerceIn(0, 1000)
            }
            handler.postDelayed(this, 16)
        }
    }

    // ---------------------------------------------------------------- zoom model

    private fun endZoom(): Float = 1.2f + endSeek.progress * 0.1f
    private fun startFrac(): Float = startSeek.progress / 100f
    private fun lenFrac(): Float =
        min((lenSeek.progress + 5) / 100f, 1f - startFrac()).coerceAtLeast(0.02f)

    private fun zoomAtMs(ms: Long): Float {
        if (!zoomSwitch.isChecked) return 1f
        val d = info.durationMs.toFloat().coerceAtLeast(1f)
        val t = ((ms - startFrac() * d) / (lenFrac() * d)).coerceIn(0f, 1f)
        return ZoomMath.zoomAt(1f, endZoom(), t)
    }

    private fun updateZoomLabels() {
        endText.text = String.format(Locale.US, "%.1f×", endZoom())
        startText.text = "${startSeek.progress}%"
        lenText.text = "${(lenFrac() * 100).toInt()}%"
    }

    private fun updateMarker() {
        val w = videoFrame.width
        val h = videoFrame.height
        focusMarker.translationX = focusX * w - focusMarker.width / 2f
        focusMarker.translationY = focusY * h - focusMarker.height / 2f
    }

    // ---------------------------------------------------------------- controls

    @SuppressLint("ClickableViewAccessibility")
    private fun setupControls() {
        playBtn.setOnClickListener {
            if (player.isPlaying) {
                player.pause()
                playBtn.text = "▶"
            } else {
                player.play()
                playBtn.text = "❚❚"
            }
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) player.seekTo(info.durationMs * p / 1000L)
            }

            override fun onStartTrackingTouch(s: SeekBar?) {
                userSeeking = true
            }

            override fun onStopTrackingTouch(s: SeekBar?) {
                userSeeking = false
            }
        })

        Ui.buildFilterChips(this, filterRow, filterIndex) { idx ->
            filterIndex = idx
            applyFilterPreview()
            updateFilterHint()
            if (Filters.all[idx].forces4k) resGroup.check(R.id.res4k)
        }
        updateFilterHint()
        if (Filters.all[filterIndex].forces4k) resGroup.check(R.id.res4k)

        val labelWatcher = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) = updateZoomLabels()
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        }
        endSeek.setOnSeekBarChangeListener(labelWatcher)
        startSeek.setOnSeekBarChangeListener(labelWatcher)
        lenSeek.setOnSeekBarChangeListener(labelWatcher)
        updateZoomLabels()

        videoFrame.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_DOWN) v.parent?.requestDisallowInterceptTouchEvent(true)
            if (e.action == MotionEvent.ACTION_DOWN || e.action == MotionEvent.ACTION_MOVE) {
                focusX = (e.x / v.width).coerceIn(0f, 1f)
                focusY = (e.y / v.height).coerceIn(0f, 1f)
                updateMarker()
            }
            if (e.action == MotionEvent.ACTION_UP) v.performClick()
            true
        }

        exportBtn.setOnClickListener {
            if (transformer != null) cancelExport() else startExport()
        }
        shareBtn.setOnClickListener {
            val u = savedUri ?: return@setOnClickListener
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, u)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, getString(R.string.editor_share)))
        }
    }

    private fun updateFilterHint() {
        hint4k.visibility = if (Filters.all[filterIndex].forces4k) View.VISIBLE else View.GONE
    }

    // ---------------------------------------------------------------- export

    private fun selectedResolution(): Int = when (resGroup.checkedRadioButtonId) {
        R.id.res1080 -> 1
        R.id.res4k -> 2
        else -> 0
    }

    private fun zoomEffect(): Effect {
        val fx = focusX * 2f - 1f
        val fy = 1f - focusY * 2f // Media3 NDC: y points up
        val d = info.durationMs.toFloat().coerceAtLeast(1f)
        val startMs = startFrac() * d
        val lenMs = lenFrac() * d
        val end = endZoom()
        return object : MatrixTransformation {
            override fun getMatrix(presentationTimeUs: Long): Matrix {
                val ms = presentationTimeUs / 1000f
                val t = ((ms - startMs) / lenMs).coerceIn(0f, 1f)
                val z = ZoomMath.zoomAt(1f, end, t)
                return Matrix().apply { postScale(z, z, fx, fy) }
            }
        }
    }

    private fun startExport() {
        if (Build.VERSION.SDK_INT <= 28 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            storagePerm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }

        player.pause()
        playBtn.text = "▶"
        shareBtn.visibility = View.GONE

        val filter = Filters.all[filterIndex]
        val res = selectedResolution()
        val effects = ArrayList<Effect>()

        // 1) zoom → 2) scale to target size → 3) sharpen → 4) colour look
        if (zoomSwitch.isChecked && endZoom() > 1.01f) effects.add(zoomEffect())

        val portrait = info.height >= info.width
        val targetHeight = when (res) {
            2 -> if (portrait) 3840 else 2160
            1 -> if (portrait) 1920 else 1080
            else -> info.height
        }
        if (res != 0) effects.add(Presentation.createForHeight(targetHeight))
        if (filter.sharpen > 0f) effects.add(SharpenEffect(filter.sharpen))
        effects.addAll(filter.buildEffects())

        val outW = (targetHeight.toLong() * info.width / info.height).toInt()
        val bitrate = (outW.toLong() * targetHeight * 30 * 0.15).toLong()
            .coerceIn(8_000_000L, 60_000_000L).toInt()
        val encoderFactory = DefaultEncoderFactory.Builder(this)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
            .build()

        val out = File(cacheDir, "export_${System.currentTimeMillis()}.mp4")
        exportFile = out

        val t = Transformer.Builder(this)
            .setEncoderFactory(encoderFactory)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    onExportDone(out)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    onExportFailed(exportException.message ?: exportException.errorCodeName)
                }
            })
            .build()
        transformer = t

        val item = EditedMediaItem.Builder(MediaItem.fromUri(uri))
            .setEffects(Effects(emptyList(), effects))
            .build()

        progressBar.progress = 0
        progressBar.visibility = View.VISIBLE
        statusText.setText(R.string.editor_exporting)
        exportBtn.setText(R.string.editor_cancel)
        t.start(item, out.absolutePath)
        handler.post(progressPoll)
    }

    private val progressPoll = object : Runnable {
        override fun run() {
            val t = transformer ?: return
            val holder = ProgressHolder()
            if (t.getProgress(holder) != Transformer.PROGRESS_STATE_NOT_STARTED) {
                progressBar.progress = holder.progress
            }
            handler.postDelayed(this, 300)
        }
    }

    private fun cancelExport() {
        transformer?.cancel()
        transformer = null
        exportFile?.delete()
        resetExportUi()
        statusText.text = ""
    }

    private fun resetExportUi() {
        handler.removeCallbacks(progressPoll)
        progressBar.visibility = View.GONE
        exportBtn.setText(R.string.editor_export)
    }

    private fun onExportDone(file: File) {
        transformer = null
        handler.removeCallbacks(progressPoll)
        progressBar.progress = 100
        io.execute {
            val saved = VideoUtils.saveToGallery(this, file)
            file.delete()
            runOnUiThread {
                resetExportUi()
                if (saved != null) {
                    savedUri = saved
                    statusText.setText(R.string.editor_done)
                    shareBtn.visibility = View.VISIBLE
                } else {
                    statusText.text = getString(R.string.editor_fail, "gallery")
                }
            }
        }
    }

    private fun onExportFailed(message: String) {
        transformer = null
        exportFile?.delete()
        resetExportUi()
        statusText.text = getString(R.string.editor_fail, message)
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onStart() {
        super.onStart()
        handler.post(tick)
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        player.pause()
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        transformer?.cancel()
        if (::player.isInitialized) player.release()
        io.shutdown()
        super.onDestroy()
    }
}
