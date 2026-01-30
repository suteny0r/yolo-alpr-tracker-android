package com.alpr.tracker

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.alpr.tracker.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Main Activity for ALPR Tracker.
 *
 * Handles camera preview, frame processing, and result visualization.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService

    private var isInitialized = false
    private var isProcessing = false
    private var vehicleOnlyMode = false
    private var rotateFixEnabled = true
    private var yoloNmsEnabled = true
    private var confidenceThreshold = 0.35f
    private var minSizePixels = 50f
    private var isRecording = false

    // Camera zoom
    private var camera: Camera? = null
    private lateinit var scaleGestureDetector: ScaleGestureDetector
    private lateinit var gestureDetector: GestureDetector
    private var currentZoomRatio = 1f

    // Vehicle class IDs in COCO: car=2, motorcycle=3, bus=5, truck=7
    private val vehicleClassIds = setOf(2, 3, 5, 7)

    // Performance tracking
    private var frameCount = 0
    private var totalProcessingTime = 0L
    private var lastFpsUpdate = System.currentTimeMillis()

    private lateinit var prefs: SharedPreferences

    companion object {
        private const val TAG = "ALPRTracker"
        private const val VEHICLE_MODEL = "yolo11n"  // In assets folder
        private const val PLATE_MODEL = "yolo11s"    // In assets folder
        private const val USE_GPU = true             // Use Vulkan on Adreno 650

        // Preference keys
        private const val PREFS_NAME = "alpr_settings"
        private const val PREF_VEHICLE_ONLY = "vehicle_only"
        private const val PREF_ROTATE_FIX = "rotate_fix"
        private const val PREF_YOLO_NMS = "yolo_nms"
        private const val PREF_CONFIDENCE = "confidence"
        private const val PREF_MIN_SIZE = "min_size"
        private const val PREF_ZOOM_RATIO = "zoom_ratio"
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startCamera()
        } else {
            Toast.makeText(this, "Camera permission required", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val intent = Intent(this, ScreenRecordService::class.java).apply {
                action = ScreenRecordService.ACTION_START
                putExtra(ScreenRecordService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenRecordService.EXTRA_RESULT_DATA, result.data)
            }
            startForegroundService(intent)
        } else {
            Toast.makeText(this, "Screen capture permission denied", Toast.LENGTH_SHORT).show()
            updateRecordButton(false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraExecutor = Executors.newSingleThreadExecutor()

        // Load saved settings
        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        loadSettings()

        // Setup pinch-to-zoom
        setupPinchZoom()

        // Initialize native library
        initializeNative()

        // Request camera permission
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }

        // Setup UI
        setupUI()
    }

    private fun setupPinchZoom() {
        // Pinch to zoom
        scaleGestureDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val cam = camera ?: return true
                val zoomState = cam.cameraInfo.zoomState.value ?: return true

                // Calculate new zoom ratio
                val newZoomRatio = currentZoomRatio * detector.scaleFactor

                // Clamp to valid range (uses optical zoom first, then digital)
                val minZoom = zoomState.minZoomRatio
                val maxZoom = zoomState.maxZoomRatio
                currentZoomRatio = newZoomRatio.coerceIn(minZoom, maxZoom)

                // Apply zoom
                cam.cameraControl.setZoomRatio(currentZoomRatio)

                // Update status with zoom level
                binding.statusText.text = "Zoom: ${String.format("%.1f", currentZoomRatio)}x"

                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                saveSettings()
                // Restore status text after a delay
                binding.statusText.postDelayed({
                    if (isInitialized) binding.statusText.text = "Ready"
                }, 1500)
            }
        })

        // Double-tap to reset zoom / Single tap to focus
        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                // Reset zoom to 1x
                camera?.let { cam ->
                    currentZoomRatio = 1f
                    cam.cameraControl.setZoomRatio(currentZoomRatio)
                    saveSettings()
                    Toast.makeText(this@MainActivity, "Zoom reset to 1x", Toast.LENGTH_SHORT).show()
                }
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                // Tap to focus
                camera?.let { cam ->
                    val factory = binding.previewView.meteringPointFactory
                    val point = factory.createPoint(e.x, e.y)
                    val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                        .setAutoCancelDuration(3, java.util.concurrent.TimeUnit.SECONDS)
                        .build()
                    cam.cameraControl.startFocusAndMetering(action)
                }
                return true
            }
        })

        // Set touch listener on preview view
        binding.previewView.setOnTouchListener { _, event ->
            var handled = scaleGestureDetector.onTouchEvent(event)
            if (!scaleGestureDetector.isInProgress) {
                handled = gestureDetector.onTouchEvent(event) || handled
            }
            true
        }
    }

    private fun loadSettings() {
        vehicleOnlyMode = prefs.getBoolean(PREF_VEHICLE_ONLY, false)
        rotateFixEnabled = prefs.getBoolean(PREF_ROTATE_FIX, true)
        yoloNmsEnabled = prefs.getBoolean(PREF_YOLO_NMS, true)
        confidenceThreshold = prefs.getInt(PREF_CONFIDENCE, 35) / 100f
        minSizePixels = prefs.getInt(PREF_MIN_SIZE, 50).toFloat()
        currentZoomRatio = prefs.getFloat(PREF_ZOOM_RATIO, 1f)
    }

    private fun saveSettings() {
        prefs.edit()
            .putBoolean(PREF_VEHICLE_ONLY, vehicleOnlyMode)
            .putBoolean(PREF_ROTATE_FIX, rotateFixEnabled)
            .putBoolean(PREF_YOLO_NMS, yoloNmsEnabled)
            .putInt(PREF_CONFIDENCE, (confidenceThreshold * 100).toInt())
            .putInt(PREF_MIN_SIZE, minSizePixels.toInt())
            .putFloat(PREF_ZOOM_RATIO, currentZoomRatio)
            .apply()
    }

    private fun initializeNative() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val success = NativeLib.init(
                    assets,
                    VEHICLE_MODEL,
                    PLATE_MODEL,
                    USE_GPU
                )

                withContext(Dispatchers.Main) {
                    if (success) {
                        isInitialized = true
                        Log.i(TAG, "ALPR system initialized")
                        binding.statusText.text = "Ready"
                    } else {
                        Log.e(TAG, "Failed to initialize ALPR system")
                        binding.statusText.text = "Init failed"
                        Toast.makeText(
                            this@MainActivity,
                            "Failed to load models. Check assets folder.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Exception during initialization", e)
                withContext(Dispatchers.Main) {
                    binding.statusText.text = "Error: ${e.message}"
                }
            }
        }
    }

    private fun setupUI() {
        // Apply loaded settings to UI
        binding.vehicleOnlySwitch.isChecked = vehicleOnlyMode
        binding.rotateSwitch.isChecked = rotateFixEnabled
        binding.yoloNmsSwitch.isChecked = yoloNmsEnabled
        binding.confidenceSeekBar.progress = (confidenceThreshold * 100).toInt()
        binding.confidenceText.text = "${(confidenceThreshold * 100).toInt()}%"
        binding.minSizeSeekBar.progress = minSizePixels.toInt()
        binding.minSizeText.text = "${minSizePixels.toInt()}px"

        binding.resetButton.setOnClickListener {
            NativeLib.reset()
            binding.overlayView.clear()
            Toast.makeText(this, "Tracker reset", Toast.LENGTH_SHORT).show()
        }

        binding.vehicleOnlySwitch.setOnCheckedChangeListener { _, isChecked ->
            vehicleOnlyMode = isChecked
            saveSettings()
            NativeLib.reset()
        }

        binding.rotateSwitch.setOnCheckedChangeListener { _, isChecked ->
            rotateFixEnabled = isChecked
            saveSettings()
            NativeLib.reset()
        }

        binding.yoloNmsSwitch.setOnCheckedChangeListener { _, isChecked ->
            yoloNmsEnabled = isChecked
            saveSettings()
            NativeLib.reset()
        }

        binding.confidenceSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                confidenceThreshold = progress / 100f
                binding.confidenceText.text = "$progress%"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                saveSettings()
            }
        })

        binding.minSizeSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                minSizePixels = progress.toFloat()
                binding.minSizeText.text = "${progress}px"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                saveSettings()
            }
        })

        // Setup recording button
        binding.recordButton.setOnClickListener {
            if (isRecording) {
                stopRecording()
            } else {
                startRecording()
            }
        }

        // Setup recording callback
        ScreenRecordService.recordingCallback = object : ScreenRecordService.RecordingCallback {
            override fun onRecordingStarted() {
                runOnUiThread {
                    isRecording = true
                    updateRecordButton(true)
                }
            }

            override fun onRecordingStopped(filePath: String?) {
                runOnUiThread {
                    isRecording = false
                    updateRecordButton(false)
                    Toast.makeText(
                        this@MainActivity,
                        "Saved: ${filePath?.substringAfterLast("/")}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            override fun onRecordingError(error: String) {
                runOnUiThread {
                    isRecording = false
                    updateRecordButton(false)
                    Toast.makeText(this@MainActivity, "Recording error: $error", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun startRecording() {
        val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
        updateRecordButton(true)  // Show pending state
    }

    private fun stopRecording() {
        val intent = Intent(this, ScreenRecordService::class.java).apply {
            action = ScreenRecordService.ACTION_STOP
        }
        startService(intent)
    }

    private fun updateRecordButton(recording: Boolean) {
        if (recording) {
            binding.recordButton.text = "Stop"
            binding.recordButton.setBackgroundColor(Color.parseColor("#FF5555"))
        } else {
            binding.recordButton.text = "Record"
            binding.recordButton.setBackgroundColor(Color.parseColor("#6200EE"))
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            // Preview use case
            val preview = Preview.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_16_9)
                .build()
                .also {
                    it.setSurfaceProvider(binding.previewView.surfaceProvider)
                }

            // Image analysis for ALPR processing
            val imageAnalyzer = ImageAnalysis.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_16_9)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor) { imageProxy ->
                        processImage(imageProxy)
                    }
                }

            // Select back camera
            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(
                    this,
                    cameraSelector,
                    preview,
                    imageAnalyzer
                )

                // Apply saved zoom ratio
                camera?.let { cam ->
                    val zoomState = cam.cameraInfo.zoomState.value
                    if (zoomState != null) {
                        // Clamp saved zoom to valid range
                        currentZoomRatio = currentZoomRatio.coerceIn(
                            zoomState.minZoomRatio,
                            zoomState.maxZoomRatio
                        )
                        cam.cameraControl.setZoomRatio(currentZoomRatio)

                        Log.i(TAG, "Camera zoom range: ${zoomState.minZoomRatio}x - ${zoomState.maxZoomRatio}x")
                        Log.i(TAG, "Applied zoom: ${currentZoomRatio}x")
                    }
                }

                Log.i(TAG, "Camera started")
            } catch (e: Exception) {
                Log.e(TAG, "Camera binding failed", e)
            }

        }, ContextCompat.getMainExecutor(this))
    }

    private fun processImage(imageProxy: ImageProxy) {
        if (!isInitialized || isProcessing) {
            imageProxy.close()
            return
        }

        isProcessing = true
        val startTime = System.currentTimeMillis()

        try {
            // Convert ImageProxy to Bitmap (already rotated to upright)
            val bitmap = imageProxy.toBitmap()

            Log.i("ALPR", "Original: ${imageProxy.width}x${imageProxy.height} rot=${imageProxy.imageInfo.rotationDegrees}, Bitmap: ${bitmap.width}x${bitmap.height}, rotateFixEnabled=$rotateFixEnabled, yoloNmsEnabled=$yoloNmsEnabled")

            // Run detection - pass 90 to enable rotation fix, 0 to disable
            val rotationParam = if (rotateFixEnabled) 90 else 0
            val results = NativeLib.detect(
                bitmap,
                bitmap.width,
                bitmap.height,
                rotationParam,
                yoloNmsEnabled
            )

            // Update UI on main thread
            val processingTime = System.currentTimeMillis() - startTime
            totalProcessingTime += processingTime
            frameCount++

            // Camera dimensions and rotation
            val origW = imageProxy.width   // 1280
            val origH = imageProxy.height  // 720
            val cameraRotation = imageProxy.imageInfo.rotationDegrees  // Usually 90 in portrait

            runOnUiThread {
                // Update overlay with results
                if (results != null) {
                    // Filter by confidence, minimum size, and optionally by vehicle class
                    val filteredResults = results.filter { det ->
                        val minDimension = minOf(det.vehicleWidth, det.vehicleHeight)
                        det.confidence >= confidenceThreshold &&
                        minDimension >= minSizePixels &&
                        (!vehicleOnlyMode || det.classId in vehicleClassIds)
                    }

                    // Transform coordinates only if rotation was applied
                    val transformedResults = if (rotateFixEnabled) {
                        // Transform coordinates from rotated (720x1280) back to original (1280x720)
                        // Our 90° CW rotation: dst(719-y, x) = src(x, y)
                        // Inverse: src(x, y) = dst(y, 719-x)
                        // So for detection (dx, dy, dw, dh) in rotated space:
                        //   original x = dy, y = origH - 1 - dx - dw, w = dh, h = dw
                        filteredResults.map { det ->
                            DetectionResult(
                                det.trackId,
                                det.classId,
                                det.confidence,
                                det.vehicleY,                           // new x = old y
                                origH - det.vehicleX - det.vehicleWidth, // new y
                                det.vehicleHeight,                       // new w = old h
                                det.vehicleWidth,                        // new h = old w
                                det.plateY,
                                if (det.hasPlate) origH - det.plateX - det.plateWidth else -1f,
                                det.plateHeight,
                                det.plateWidth
                            )
                        }
                    } else {
                        // No rotation - use coordinates as-is
                        filteredResults
                    }

                    // When rotateFixEnabled: we rotated in C++, then transformed coords back, pass 0
                    // When disabled: detection coords are in sensor space, pass camera rotation
                    //                so OverlayView can transform to match preview display
                    val overlayRotation = if (rotateFixEnabled) 0 else cameraRotation

                    binding.overlayView.setDetections(
                        transformedResults,
                        origW,
                        origH,
                        overlayRotation
                    )

                    // Update stats
                    val count = filteredResults.size
                    val plateCount = filteredResults.count { it.hasPlate }
                    val label = if (vehicleOnlyMode) "Vehicles" else "Objects"
                    binding.detectionText.text = "$label: $count | Plates: $plateCount"
                }

                // Update FPS every second
                val now = System.currentTimeMillis()
                if (now - lastFpsUpdate > 1000) {
                    val fps = frameCount * 1000f / (now - lastFpsUpdate)
                    val avgTime = if (frameCount > 0) totalProcessingTime / frameCount else 0
                    binding.fpsText.text = String.format("%.1f FPS (%dms)", fps, avgTime)

                    frameCount = 0
                    totalProcessingTime = 0
                    lastFpsUpdate = now
                }
            }

            bitmap.recycle()

        } catch (e: Exception) {
            Log.e(TAG, "Processing error", e)
        } finally {
            isProcessing = false
            imageProxy.close()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        NativeLib.release()
        ScreenRecordService.recordingCallback = null

        // Stop recording if still running
        if (isRecording) {
            stopRecording()
        }
    }
}

/**
 * Extension to convert ImageProxy to rotated Bitmap.
 */
private fun ImageProxy.toBitmap(): Bitmap {
    val buffer = planes[0].buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)

    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    buffer.rewind()
    bitmap.copyPixelsFromBuffer(buffer)

    return bitmap  // Rotation handled in native code
}
