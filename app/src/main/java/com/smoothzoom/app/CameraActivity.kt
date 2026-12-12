package com.smoothzoom.app

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Range
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

class CameraActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var zoomText: TextView
    private lateinit var timerText: TextView
    private lateinit var stabChip: TextView
    private lateinit var fpsChip: TextView
    private lateinit var qualityChip: TextView
    private lateinit var flipChip: TextView
    private lateinit var filterRow: LinearLayout
    private lateinit var targetSeek: SeekBar
    private lateinit var targetText: TextView
    private lateinit var durationSeek: SeekBar
    private lateinit var durationText: TextView
    private lateinit var sunSwitch: MaterialSwitch
    private lateinit var autoStartSwitch: MaterialSwitch
    private lateinit var zoomBtn: Button
    private lateinit var recordBtn: View

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null

    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var supportedQualities: List<Quality> = emptyList()
    private var quality: Quality = Quality.UHD
    private var fps = 30
    private var stabSupported = false
    private var stabilization = true
    private var filterIndex = 0

    private var minZoom = 1f
    private var maxZoom = 1f
    private var zoomAnimator: ValueAnimator? = null
    private var baseEv = 0

    private var orientationListener: OrientationEventListener? = null
    private val handler = Handler(Looper.getMainLooper())

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasPermission(Manifest.permission.CAMERA)) startCamera() else {
                Toast.makeText(this, R.string.perm_denied, Toast.LENGTH_LONG).show()
                finish()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera)
        bindViews()
        setupUi()

        if (hasPermission(Manifest.permission.CAMERA)) startCamera() else {
            val perms = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT <= 28) perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            permLauncher.launch(perms.toTypedArray())
        }
    }

    private fun bindViews() {
        previewView = findViewById(R.id.previewView)
        zoomText = findViewById(R.id.zoomText)
        timerText = findViewById(R.id.timerText)
        stabChip = findViewById(R.id.stabChip)
        fpsChip = findViewById(R.id.fpsChip)
        qualityChip = findViewById(R.id.qualityChip)
        flipChip = findViewById(R.id.flipChip)
        filterRow = findViewById(R.id.filterRow)
        targetSeek = findViewById(R.id.targetSeek)
        targetText = findViewById(R.id.targetText)
        durationSeek = findViewById(R.id.durationSeek)
        durationText = findViewById(R.id.durationText)
        sunSwitch = findViewById(R.id.sunSwitch)
        autoStartSwitch = findViewById(R.id.autoStartSwitch)
        zoomBtn = findViewById(R.id.zoomBtn)
        recordBtn = findViewById(R.id.recordBtn)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupUi() {
        // TextureView mode lets us tint the live preview with the selected filter.
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        previewView.previewStreamState.observe(this) { state ->
            if (state == PreviewView.StreamState.STREAMING) applyPreviewFilter()
        }

        Ui.buildFilterChips(this, filterRow, filterIndex) {
            filterIndex = it
            applyPreviewFilter()
        }

        stabChip.isSelected = stabilization
        stabChip.setOnClickListener {
            if (recording != null) return@setOnClickListener
            stabilization = !stabilization
            bindCamera()
        }
        fpsChip.setOnClickListener {
            if (recording != null) return@setOnClickListener
            fps = if (fps == 30) 60 else 30
            bindCamera()
        }
        qualityChip.setOnClickListener {
            if (recording != null) return@setOnClickListener
            val options = supportedQualities.filter { it == Quality.UHD || it == Quality.FHD || it == Quality.HD }
            if (options.isEmpty()) return@setOnClickListener
            val next = options[(options.indexOf(quality) + 1).mod(options.size)]
            quality = next
            bindCamera()
        }
        flipChip.setOnClickListener {
            if (recording != null) return@setOnClickListener
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            bindCamera()
        }

        val seekListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) = updateLabels()
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        }
        targetSeek.setOnSeekBarChangeListener(seekListener)
        durationSeek.setOnSeekBarChangeListener(seekListener)
        updateLabels()

        zoomBtn.setOnClickListener { runSmoothZoom() }
        recordBtn.setOnClickListener { toggleRecording() }

        // Pinch to zoom + tap to focus (focus stays locked until the next tap).
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
                zoomAnimator?.cancel()
                return true
            }

            override fun onScale(d: ScaleGestureDetector): Boolean {
                val cam = camera ?: return true
                val cur = cam.cameraInfo.zoomState.value?.zoomRatio ?: return true
                val z = (cur * d.scaleFactor).coerceIn(minZoom, maxZoom)
                cam.cameraControl.setZoomRatio(z)
                return true
            }
        })
        previewView.setOnTouchListener { v, e ->
            scaleDetector.onTouchEvent(e)
            if (e.action == MotionEvent.ACTION_UP && !scaleDetector.isInProgress && e.pointerCount == 1) {
                val cam = camera
                if (cam != null) {
                    val pt = previewView.meteringPointFactory.createPoint(e.x, e.y)
                    cam.cameraControl.startFocusAndMetering(
                        FocusMeteringAction.Builder(pt).disableAutoCancel().build()
                    )
                }
                v.performClick()
            }
            true
        }

        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o == ORIENTATION_UNKNOWN) return
                videoCapture?.targetRotation = when (o) {
                    in 45..134 -> Surface.ROTATION_270
                    in 135..224 -> Surface.ROTATION_180
                    in 225..314 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
            }
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            provider = future.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val p = provider ?: return
        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        val info = selector.filter(p.availableCameraInfos).firstOrNull()
        if (info == null) {
            Toast.makeText(this, R.string.no_camera, Toast.LENGTH_LONG).show()
            return
        }

        supportedQualities = QualitySelector.getSupportedQualities(info)
        if (supportedQualities.isEmpty()) {
            Toast.makeText(this, R.string.no_camera, Toast.LENGTH_LONG).show()
            return
        }
        if (quality !in supportedQualities) quality = supportedQualities.first()
        stabSupported = try {
            Recorder.getVideoCapabilities(info).isStabilizationSupported
        } catch (e: Exception) {
            false
        }

        val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val recorder = Recorder.Builder()
            .setQualitySelector(
                QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))
            )
            .build()
        val vcBuilder = VideoCapture.Builder(recorder)
        if (stabilization && stabSupported) vcBuilder.setVideoStabilizationEnabled(true)
        // Best effort: if the phone cannot do 60 fps at this quality CameraX picks the closest.
        if (fps >= 60) vcBuilder.setTargetFrameRate(Range(60, 60))
        val vc = vcBuilder.build()

        p.unbindAll()
        val cam = try {
            p.bindToLifecycle(this, selector, preview, vc)
        } catch (e: Exception) {
            // The combination (quality + fps + stabilization) is not supported: fall back.
            Toast.makeText(this, e.message ?: getString(R.string.no_camera), Toast.LENGTH_LONG).show()
            fps = 30
            stabilization = false
            updateChips()
            return
        }
        camera = cam
        videoCapture = vc
        orientationListener?.enable()

        cam.cameraInfo.zoomState.removeObservers(this)
        cam.cameraInfo.zoomState.observe(this) { s ->
            minZoom = s.minZoomRatio
            maxZoom = s.maxZoomRatio
            zoomText.text = String.format(Locale.US, "%.1f×", s.zoomRatio)
            updateLabels()
            val mid = sqrt(baseZoom() * targetZoom())
            zoomBtn.setText(if (s.zoomRatio < mid) R.string.cam_zoom_in else R.string.cam_zoom_out)
        }
        updateChips()
    }

    private fun updateChips() {
        qualityChip.text = qualityLabel(quality)
        fpsChip.text = "${fps}fps"
        fpsChip.isSelected = fps >= 60
        stabChip.isSelected = stabilization && stabSupported
        stabChip.alpha = if (stabSupported) 1f else 0.4f
        flipChip.isSelected = lensFacing == CameraSelector.LENS_FACING_FRONT
    }

    private fun qualityLabel(q: Quality): String = when (q) {
        Quality.UHD -> "4K"
        Quality.FHD -> "1080p"
        Quality.HD -> "720p"
        Quality.SD -> "480p"
        else -> "Auto"
    }

    private fun applyPreviewFilter() {
        Ui.applyPreviewFilter(Ui.findTextureView(previewView), Filters.all[filterIndex])
    }

    // ---------------------------------------------------------------- smooth zoom

    private fun baseZoom() = max(1f, minZoom)
    private fun capZoom() = max(baseZoom(), min(maxZoom, 30f))

    private fun targetZoom(): Float {
        val p = targetSeek.progress / 100f
        return baseZoom() * (capZoom() / baseZoom()).toDouble().pow(p.toDouble()).toFloat()
    }

    private fun durationMs(): Long = (durationSeek.progress + 2) * 1000L

    private fun updateLabels() {
        targetText.text = String.format(Locale.US, "%.1f×", targetZoom())
        durationText.text = "${durationSeek.progress + 2} s"
    }

    private fun runSmoothZoom() {
        val cam = camera ?: return
        val zs = cam.cameraInfo.zoomState.value ?: return
        val from = zs.zoomRatio
        val inTarget = targetZoom()
        val outTarget = baseZoom()
        val goIn = from < sqrt(outTarget * inTarget)
        val to = if (goIn) inTarget else outTarget

        val evState = cam.cameraInfo.exposureState
        val ev0 = evState.exposureCompensationIndex
        val range = evState.exposureCompensationRange
        val ev1 = if (goIn) {
            baseEv = ev0
            if (sunSwitch.isChecked && range.lower < 0) (range.lower * 0.6f).roundToInt() else ev0
        } else baseEv.coerceIn(range.lower, range.upper)

        zoomAnimator?.cancel()
        var lastEv = ev0
        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs()
            interpolator = LinearInterpolator()
            addUpdateListener { a ->
                val t = a.animatedFraction
                cam.cameraControl.setZoomRatio(ZoomMath.zoomAt(from, to, t).coerceIn(minZoom, maxZoom))
                val idx = (ev0 + (ev1 - ev0) * ZoomMath.smootherStep(t)).roundToInt()
                if (idx != lastEv) {
                    lastEv = idx
                    cam.cameraControl.setExposureCompensationIndex(idx)
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    zoomAnimator = null
                }
            })
            start()
        }
    }

    // ---------------------------------------------------------------- recording

    private fun toggleRecording() {
        val rec = recording
        if (rec != null) {
            rec.stop() // the Finalize event does the clean-up
            return
        }
        startRecording()
    }

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        val vc = videoCapture ?: return
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, VideoUtils.timestampName())
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SmoothZoom")
        }
        val options = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values)
            .build()

        var pending = vc.output.prepareRecording(this, options)
        if (hasPermission(Manifest.permission.RECORD_AUDIO)) pending = pending.withAudioEnabled()

        recordBtn.isSelected = true
        recording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Status -> {
                    val sec = event.recordingStats.recordedDurationNanos / 1_000_000_000L
                    timerText.text = String.format(Locale.US, "● %02d:%02d", sec / 60, sec % 60)
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    recordBtn.isSelected = false
                    timerText.text = ""
                    if (event.hasError()) {
                        Toast.makeText(this, getString(R.string.cam_error, event.error), Toast.LENGTH_LONG).show()
                    } else if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        Toast.makeText(this, R.string.cam_saved, Toast.LENGTH_SHORT).show()
                        val i = Intent(this, EditorActivity::class.java)
                        i.data = event.outputResults.outputUri
                        i.putExtra(EditorActivity.EXTRA_FILTER, filterIndex)
                        startActivity(i)
                    }
                }
                else -> {}
            }
        }

        if (autoStartSwitch.isChecked) handler.postDelayed({ runSmoothZoom() }, 800)
    }

    // ---------------------------------------------------------------- misc

    private fun hasPermission(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    override fun onDestroy() {
        zoomAnimator?.cancel()
        handler.removeCallbacksAndMessages(null)
        orientationListener?.disable()
        super.onDestroy()
    }
}
