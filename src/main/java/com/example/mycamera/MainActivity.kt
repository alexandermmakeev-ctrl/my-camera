package com.example.mycamera

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.app.AlertDialog
import android.app.ProgressDialog
import android.provider.MediaStore
import android.util.Rational
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutionException
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.io.IOException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalCamera2Interop::class)
class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var zoomValue: TextView
    private lateinit var zoomSeekBar: SeekBar
    private lateinit var lensRow: LinearLayout
    private lateinit var formatRow: LinearLayout
    private lateinit var galleryButton: ImageView
    private lateinit var flashButton: TextView
    private lateinit var stabilizationButton: TextView
    private lateinit var gridOverlay: GridOverlay
    private lateinit var cinematicOverlay: View
    private lateinit var exposureLabel: TextView
    private lateinit var exposureSeekBar: SeekBar
    private var provider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var previewUseCase: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var backLenses: List<Lens> = emptyList()
    private var selectedLensId: String? = null
    private var selectedFormat = CaptureFormat.FOUR_THREE
    private var flashMode = FLASH_OFF
    private var isTorchOn = false
    private var isStabilizationOn = false
    private var isGridOn = false
    private var isCinematicOn = false
    private var latestPhotoUri: Uri? = null
    private val thumbnailExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val aiExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private lateinit var sanaModelDownloader: SanaModelDownloader
    private var aiProgressDialog: ProgressDialog? = null

    private val permission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else toast("Нужен доступ к камере")
        }

    private val photoPicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                latestPhotoUri = uri
                loadThumbnail(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(10, 12, 15)
        window.navigationBarColor = Color.rgb(10, 12, 15)
        sanaModelDownloader = SanaModelDownloader(this)
        latestPhotoUri = getPreferences(MODE_PRIVATE).getString(KEY_LATEST_PHOTO, null)?.let(Uri::parse)
        setContentView(createCameraScreen())
        latestPhotoUri?.let(::loadThumbnail)

        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onDestroy() {
        if (::sanaModelDownloader.isInitialized) sanaModelDownloader.cancel()
        aiProgressDialog?.dismiss()
        aiExecutor.shutdown()
        thumbnailExecutor.shutdown()
        super.onDestroy()
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            try {
                provider = cameraProviderFuture.get()
                discoverBackLenses()
                val primary = primaryLens()
                bindCamera(primary?.selector ?: CameraSelector.DEFAULT_BACK_CAMERA, primary?.id)
            } catch (error: ExecutionException) {
                toast("Не удалось запустить камеру: ${error.cause?.message ?: error.message}")
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                toast("Запуск камеры прерван")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun discoverBackLenses() {
        val manager = getSystemService(android.hardware.camera2.CameraManager::class.java)
        backLenses = provider?.availableCameraInfos.orEmpty().mapNotNull { info ->
            val camera2Info = Camera2CameraInfo.from(info)
            val cameraId = camera2Info.cameraId
            val characteristics = manager.getCameraCharacteristics(cameraId)
            if (characteristics.get(CameraCharacteristics.LENS_FACING) !=
                CameraCharacteristics.LENS_FACING_BACK
            ) {
                return@mapNotNull null
            }
            val physicalIds = characteristics.physicalCameraIds
            if (physicalIds.isEmpty()) {
                listOfNotNull(createLens(cameraId, null, characteristics))
            } else {
                physicalIds.mapNotNull { physicalId ->
                    createLens(
                        cameraId,
                        physicalId,
                        manager.getCameraCharacteristics(physicalId)
                    )
                }
            }
        }.flatten().distinctBy { it.id }.sortedBy { it.equivalentFocalLength }

        selectedLensId = primaryLens()?.id
        rebuildLensControls()
    }

    private fun createLens(
        cameraId: String,
        physicalCameraId: String?,
        characteristics: CameraCharacteristics
    ): Lens? {
        val focalLength = characteristics.get(
            CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
        )?.firstOrNull() ?: return null
        val sensorWidth = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            ?.width ?: return null
        val equivalentFocalLength = focalLength * 36f / sensorWidth
        val selectorBuilder = CameraSelector.Builder()
            .addCameraFilter { infos ->
                infos.filter { Camera2CameraInfo.from(it).cameraId == cameraId }
            }
        if (physicalCameraId != null) {
            selectorBuilder.setPhysicalCameraId(physicalCameraId)
        }
        return Lens(
            id = "$cameraId:${physicalCameraId ?: "logical"}",
            physicalCameraId = physicalCameraId,
            equivalentFocalLength = equivalentFocalLength,
            selector = selectorBuilder.build()
        )
    }

    private fun createCameraScreen(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    focusAt(event.x, event.y)
                    performClick()
                    true
                } else {
                    true
                }
            }
        }
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))

        cinematicOverlay = View(this).apply {
            setBackgroundColor(Color.argb(24, 225, 180, 130))
            visibility = View.GONE
            isClickable = false
        }
        root.addView(cinematicOverlay, FrameLayout.LayoutParams(-1, -1))
        gridOverlay = GridOverlay().apply { visibility = View.GONE; isClickable = false }
        root.addView(gridOverlay, FrameLayout.LayoutParams(-1, -1))
        root.addView(createTopBar(), FrameLayout.LayoutParams(-1, dp(64), Gravity.TOP))
        root.addView(createCameraDock(), FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        return root
    }

    private fun createTopBar(): View {
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(158, 8, 10, 13), Color.TRANSPARENT)
            )
        }
        val title = TextView(this).apply {
            text = "СЕВЕР  ·  ФОТО"
            textSize = 12f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            letterSpacing = 0.08f
        }
        bar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        flashButton = iconButton("⚡", "Вспышка") { cycleFlashMode() }
        bar.addView(flashButton, LinearLayout.LayoutParams(dp(44), dp(44)))
        val gridButton = iconButton("▦", "Сетка") {
            isGridOn = !isGridOn
            gridOverlay.visibility = if (isGridOn) View.VISIBLE else View.GONE
        }
        bar.addView(gridButton, LinearLayout.LayoutParams(dp(44), dp(44)).apply {
            marginStart = dp(8)
        })
        return bar
    }

    private fun createCameraDock(): View {
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.rgb(14, 17, 21))
                cornerRadii = floatArrayOf(dp(24).toFloat(), dp(24).toFloat(),
                    dp(24).toFloat(), dp(24).toFloat(), 0f, 0f, 0f, 0f)
            }
        }

        val zoomHeader = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        zoomHeader.addView(label("ЗУМ", 10f, secondaryText, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        zoomValue = label("24 мм", 15f, Color.WHITE, true)
        zoomHeader.addView(zoomValue)
        dock.addView(zoomHeader)

        zoomSeekBar = SeekBar(this).apply {
            max = SLIDER_STEPS
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList =
                android.content.res.ColorStateList.valueOf(Color.rgb(57, 61, 66))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) setZoomFromSlider(progress)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        dock.addView(zoomSeekBar, LinearLayout.LayoutParams(-1, dp(34)))

        val lensScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(0, dp(2), 0, dp(10))
        }
        lensRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER
        }
        lensScroll.addView(lensRow)
        dock.addView(lensScroll)

        val shutterRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(8))
        }
        galleryButton = ImageView(this).apply {
            contentDescription = "Открыть последнее фото или галерею"
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = roundBackground(Color.rgb(39, 43, 48), dp(12))
            clipToOutline = true
            setImageResource(android.R.drawable.ic_menu_gallery)
            setOnClickListener {
                if (latestPhotoUri == null) photoPicker.launch("image/*") else openLatestPhoto()
            }
        }
        shutterRow.addView(galleryButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        shutterRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val shutter = View(this).apply {
            background = roundBackground(Color.WHITE, dp(40)).also {
                it.setStroke(dp(3), accent)
            }
            contentDescription = "Сделать фото"
            isClickable = true
            isFocusable = true
            setOnClickListener { takePhoto() }
        }
        shutterRow.addView(shutter, LinearLayout.LayoutParams(dp(66), dp(66)))
        shutterRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        shutterRow.addView(iconButton("↻", "Переключить камеру") { flipCamera() },
            LinearLayout.LayoutParams(dp(48), dp(48)))
        dock.addView(shutterRow)

        val divider = View(this).apply { setBackgroundColor(Color.rgb(43, 47, 52)) }
        dock.addView(divider, LinearLayout.LayoutParams(-1, dp(1)))
        dock.addView(createFormatRow(), LinearLayout.LayoutParams(-1, -2))

        val toolsRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        toolsRow.addView(label("EV", 10f, secondaryText, true))
        exposureLabel = label("0", 11f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
        }
        toolsRow.addView(exposureLabel, LinearLayout.LayoutParams(dp(36), -2))
        exposureSeekBar = SeekBar(this).apply {
            max = 4
            progress = 2
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) setExposure(progress)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        toolsRow.addView(exposureSeekBar, LinearLayout.LayoutParams(0, dp(32), 1f))
        stabilizationButton = toolButton("OIS") { toggleStabilization() }
        toolsRow.addView(stabilizationButton, LinearLayout.LayoutParams(dp(50), dp(32)).apply {
            marginStart = dp(8)
        })
        val cinemaButton = toolButton("Кино") { toggleCinematic() }
        toolsRow.addView(cinemaButton, LinearLayout.LayoutParams(dp(58), dp(32)).apply {
            marginStart = dp(6)
        })
        dock.addView(toolsRow)
        return dock
    }

    private fun createFormatRow(): View {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, dp(7))
        }
        row.addView(label("ФОРМАТ", 9f, secondaryText, true),
            LinearLayout.LayoutParams(dp(62), -2))
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        formatRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        scroll.addView(formatRow)
        row.addView(scroll, LinearLayout.LayoutParams(0, dp(34), 1f))
        rebuildFormatControls()
        return row
    }

    private fun rebuildFormatControls() {
        if (!::formatRow.isInitialized) return
        formatRow.removeAllViews()
        CaptureFormat.entries.forEachIndexed { index, format ->
            val button = toolButton(format.label) { setFormat(format) }
            button.background = roundBackground(
                if (format == selectedFormat) accent else Color.rgb(35, 39, 44),
                dp(14)
            )
            formatRow.addView(button, LinearLayout.LayoutParams(
                if (format.label == "16:9") dp(56) else dp(48), dp(32)
            ).apply {
                if (index > 0) marginStart = dp(6)
            })
        }
    }

    private fun rebuildLensControls() {
        if (!::lensRow.isInitialized) return
        lensRow.removeAllViews()
        val lenses = backLenses
        if (lenses.isEmpty()) return

        val primary = primaryLens() ?: return
        val distinctOpticalLenses = lenses.filter { lens ->
            lens.id == primary.id || abs(lens.equivalentFocalLength - primary.equivalentFocalLength) > 3f
        }
        if (distinctOpticalLenses.size > 1) {
            distinctOpticalLenses.forEachIndexed { index, lens ->
                val ratio = lens.equivalentFocalLength / primary.equivalentFocalLength
                val factor = if (ratio < 0.8f) "ШИРИК" else if (ratio > 1.4f) "ТЕЛЕ" else "ОСНОВА"
                val text = "${formatFactor(ratio)}×  $factor"
                val button = toolButton(text) { selectLens(lens) }
                lensRow.addView(button, LinearLayout.LayoutParams(-2, dp(34)).apply {
                    if (index > 0) marginStart = dp(6)
                })
            }
        } else {
            listOf(0.6f, 1f, 2f).forEachIndexed { index, ratio ->
                val button = toolButton("${formatFactor(ratio)}×") { chooseZoom(ratio) }
                lensRow.addView(button, LinearLayout.LayoutParams(dp(62), dp(34)).apply {
                    if (index > 0) marginStart = dp(6)
                })
            }
        }
    }

    private fun bindCamera(
        selector: CameraSelector,
        lensId: String? = selectedLensId,
        allowFallback: Boolean = true
    ) {
        val cameraProvider = provider ?: return
        val oldPreview = previewUseCase
        val oldCapture = imageCapture
        if (oldPreview != null) cameraProvider.unbind(oldPreview)
        if (oldCapture != null) cameraProvider.unbind(oldCapture)
        previewUseCase = null
        imageCapture = null
        boundCamera = null

        val preview = Preview.Builder().build().apply {
            setSurfaceProvider(previewView.surfaceProvider)
        }
        val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
        capture.setCropAspectRatio(selectedFormat.ratio)

        try {
            val activeCamera = cameraProvider.bindToLifecycle(this, selector, preview, capture)
            previewUseCase = preview
            imageCapture = capture
            boundCamera = activeCamera
            selectedLensId = lensId
            isStabilizationOn = false
            isTorchOn = false
            flashMode = FLASH_OFF
            configureCameraControls()
            updateFlashButton()
            updateZoomFromCamera()
            updateExposureRange()
            updateStabilizationAvailability()
        } catch (error: IllegalArgumentException) {
            toast("Этот объектив сейчас недоступен")
            if (allowFallback) {
                val primary = primaryLens()
                bindCamera(
                    primary?.selector ?: CameraSelector.DEFAULT_BACK_CAMERA,
                    primary?.id,
                    allowFallback = false
                )
            }
        } catch (error: IllegalStateException) {
            toast("Камера занята другим приложением")
        }
    }

    private fun configureCameraControls() {
        imageCapture?.flashMode = when (flashMode) {
            FLASH_AUTO -> ImageCapture.FLASH_MODE_AUTO
            FLASH_ON -> ImageCapture.FLASH_MODE_ON
            else -> ImageCapture.FLASH_MODE_OFF
        }
        boundCamera?.cameraControl?.enableTorch(isTorchOn)
    }

    private fun selectLens(lens: Lens) {
        if (lens.id == selectedLensId) return
        bindCamera(lens.selector, lens.id)
    }

    private fun chooseZoom(requested: Float) {
        val state = boundCamera?.cameraInfo?.zoomState?.value ?: return
        val ratio = requested.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        boundCamera?.cameraControl?.setZoomRatio(ratio)
        zoomSeekBar.progress = ((ratio - state.minZoomRatio) /
            (state.maxZoomRatio - state.minZoomRatio).coerceAtLeast(0.01f) *
            SLIDER_STEPS).roundToInt().coerceIn(0, SLIDER_STEPS)
        updateZoomLabel(ratio)
        if (ratio != requested) toast("Зум ограничен возможностями объектива")
    }

    private fun setZoomFromSlider(progress: Int) {
        val state = boundCamera?.cameraInfo?.zoomState?.value ?: return
        val ratio = state.minZoomRatio +
            (state.maxZoomRatio - state.minZoomRatio) * progress / SLIDER_STEPS.toFloat()
        boundCamera?.cameraControl?.setZoomRatio(ratio)
        updateZoomLabel(ratio)
    }

    private fun updateZoomFromCamera() {
        val state = boundCamera?.cameraInfo?.zoomState?.value ?: return
        zoomSeekBar.progress = ((state.zoomRatio - state.minZoomRatio) /
            (state.maxZoomRatio - state.minZoomRatio).coerceAtLeast(0.01f) *
            SLIDER_STEPS).roundToInt().coerceIn(0, SLIDER_STEPS)
        updateZoomLabel(state.zoomRatio)
    }

    private fun updateZoomLabel(zoomRatio: Float) {
        val selectedLens = backLenses.firstOrNull { it.id == selectedLensId }
        val baseFocalLength = backLenses.minByOrNull {
            abs(it.equivalentFocalLength - 24f)
        }?.equivalentFocalLength ?: 24f
        val physicalFocalLength = selectedLens?.equivalentFocalLength ?: baseFocalLength
        zoomValue.text = "${(physicalFocalLength * zoomRatio).roundToInt()} мм"
    }

    private fun setFormat(format: CaptureFormat) {
        selectedFormat = format
        imageCapture?.setCropAspectRatio(format.ratio)
        rebuildFormatControls()
    }

    private fun cycleFlashMode() {
        if (boundCamera?.cameraInfo?.hasFlashUnit() != true) {
            toast("На этой камере нет вспышки")
            return
        }
        if (isTorchOn) {
            isTorchOn = false
            flashMode = FLASH_OFF
        } else {
            flashMode = (flashMode + 1) % FLASH_MODE_COUNT
            isTorchOn = flashMode == FLASH_TORCH
        }
        configureCameraControls()
        updateFlashButton()
    }

    private fun updateFlashButton() {
        flashButton.text = when {
            isTorchOn -> "☀"
            flashMode == FLASH_AUTO -> "A"
            flashMode == FLASH_ON -> "⚡"
            else -> "ϟ"
        }
        flashButton.background = roundBackground(
            if (isTorchOn) accent else Color.argb(145, 22, 25, 29), dp(16)
        )
    }

    private fun toggleStabilization() {
        val activeCamera = boundCamera ?: return
        val stabilizationModes = getStabilizationModes(activeCamera)
        val supportsOis = stabilizationModes?.contains(
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
        ) == true
        if (!supportsOis) {
            toast("Оптическая стабилизация недоступна на этом объективе")
            return
        }

        val requestedState = !isStabilizationOn
        val options = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                if (requestedState) CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                else CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
            )
            .build()
        val update = Camera2CameraControl.from(activeCamera.cameraControl)
            .addCaptureRequestOptions(options)
        update.addListener({
            try {
                update.get()
                isStabilizationOn = requestedState
                updateStabilizationButton()
            } catch (error: ExecutionException) {
                toast("Не удалось изменить стабилизацию")
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                toast("Настройка стабилизации прервана")
            } catch (error: CancellationException) {
                toast("Камера изменилась до применения стабилизации")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun updateStabilizationAvailability() {
        val modes = boundCamera?.let(::getStabilizationModes)
        val available = modes?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        stabilizationButton.isEnabled = available
        stabilizationButton.alpha = if (available) 1f else 0.4f
        if (!available) isStabilizationOn = false
        updateStabilizationButton()
    }

    private fun getStabilizationModes(camera: Camera): IntArray? {
        val physicalCameraId = backLenses.firstOrNull { it.id == selectedLensId }?.physicalCameraId
        if (physicalCameraId != null) {
            return getSystemService(android.hardware.camera2.CameraManager::class.java)
                .getCameraCharacteristics(physicalCameraId)
                .get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        }
        return Camera2CameraInfo.from(camera.cameraInfo).getCameraCharacteristic(
            CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION
        )
    }

    private fun updateStabilizationButton() {
        stabilizationButton.text = if (isStabilizationOn) "OIS ✓" else "OIS"
        stabilizationButton.background = roundBackground(
            if (isStabilizationOn) accent else Color.rgb(35, 39, 44), dp(14)
        )
    }

    private fun updateExposureRange() {
        val state = boundCamera?.cameraInfo?.exposureState ?: return
        val range = state.exposureCompensationRange
        exposureSeekBar.max = (range.upper - range.lower).coerceAtLeast(1)
        val index = state.exposureCompensationIndex.coerceIn(range.lower, range.upper)
        exposureSeekBar.progress = index - range.lower
        exposureLabel.text = formatExposure(index)
    }

    private fun setExposure(progress: Int) {
        val state = boundCamera?.cameraInfo?.exposureState ?: return
        val range = state.exposureCompensationRange
        val index = (range.lower + progress).coerceIn(range.lower, range.upper)
        boundCamera?.cameraControl?.setExposureCompensationIndex(index)
        exposureLabel.text = formatExposure(index)
    }

    private fun formatExposure(index: Int) =
        if (index > 0) "+$index" else index.toString()

    private fun normalizeAiInput(file: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("Не удалось прочитать снимок")
        }
        var sampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > 1024) {
            sampleSize *= 2
        }
        val bitmap = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sampleSize }
        ) ?: throw IOException("Не удалось подготовить снимок")
        val orientation = ExifInterface(file.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
        val transform = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> transform.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> transform.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> transform.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                transform.setRotate(90f)
                transform.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> transform.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                transform.setRotate(270f)
                transform.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> transform.setRotate(270f)
        }
        val normalized = if (orientation == ExifInterface.ORIENTATION_NORMAL ||
            orientation == ExifInterface.ORIENTATION_UNDEFINED
        ) {
            bitmap
        } else {
            android.graphics.Bitmap.createBitmap(
                bitmap, 0, 0, bitmap.width, bitmap.height, transform, true
            )
        }
        try {
            FileOutputStream(file, false).use { output ->
                if (!normalized.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, output)) {
                    throw IOException("Не удалось подготовить фото для модели")
                }
            }
        } finally {
            if (normalized !== bitmap) normalized.recycle()
            bitmap.recycle()
        }
    }

    private fun primaryLens() = backLenses.minByOrNull {
        abs(it.equivalentFocalLength - 24f)
    }

    private fun focusAt(x: Float, y: Float) {
        val point = previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        boundCamera?.cameraControl?.startFocusAndMetering(action)
    }

    private fun flipCamera() {
        val currentFacing = boundCamera?.cameraInfo?.let {
            Camera2CameraInfo.from(it).getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
        }
        if (currentFacing == CameraCharacteristics.LENS_FACING_FRONT) {
            val primary = primaryLens()
            if (primary != null) {
                bindCamera(primary.selector, primary.id)
            } else {
                bindCamera(CameraSelector.DEFAULT_BACK_CAMERA, null)
            }
        } else {
            bindCamera(CameraSelector.DEFAULT_FRONT_CAMERA, null)
        }
    }

    private fun toggleCinematic() {
        isCinematicOn = !isCinematicOn
        cinematicOverlay.visibility = if (isCinematicOn) View.VISIBLE else View.GONE
    }

    private fun takePhoto() {
        val capture = imageCapture ?: run {
            toast("Камера ещё запускается")
            return
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_${System.currentTimeMillis()}")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/MyCamera")
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()
        capture.takePicture(options, ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    val uri = result.savedUri
                    if (uri != null) {
                        latestPhotoUri = uri
                        getPreferences(MODE_PRIVATE).edit()
                            .putString(KEY_LATEST_PHOTO, uri.toString())
                            .apply()
                        loadThumbnail(uri)
                        offerLocalEnhancement(uri)
                    } else {
                        toast("Фото сохранено, но не удалось открыть снимок для ИИ")
                    }
                }

                override fun onError(error: ImageCaptureException) {
                    toast("Не удалось сохранить фото: ${error.message}")
                }
            })
    }

    private fun offerLocalEnhancement(photoUri: Uri) {
        val installedModel = sanaModelDownloader.installedModel()
        if (installedModel != null) {
            runLocalEnhancement(photoUri, installedModel)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Офлайн-обработка")
            .setMessage(
                "Чтобы дорисовать детали без интернета, нужно один раз скачать модель " +
                    "Sana 0.6B на несколько гигабайт. Оригинал останется без изменений."
            )
            .setPositiveButton("Скачать и обработать") { _, _ ->
                downloadModelAndEnhance(photoUri)
            }
            .setNegativeButton("Не сейчас", null)
            .show()
    }

    private fun downloadModelAndEnhance(photoUri: Uri) {
        val dialog = ProgressDialog(this).apply {
            setTitle("Скачивание ИИ-модели")
            setMessage("Подключаемся к ModelScope…")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            max = 1000
            setCancelable(true)
            setOnCancelListener { sanaModelDownloader.cancel() }
            show()
        }
        aiProgressDialog = dialog
        sanaModelDownloader.download(object : SanaModelDownloader.Listener {
            override fun onProgress(downloaded: Long, total: Long, currentFile: String) {
                if (isFinishing || isDestroyed) return
                dialog.max = 1000
                dialog.progress = if (total > 0) {
                    (downloaded * 1000 / total).toInt().coerceIn(0, 1000)
                } else {
                    0
                }
                dialog.setMessage(
                    "${(downloaded / 1_000_000)} / ${(total / 1_000_000)} МБ\n" +
                        currentFile.substringAfterLast('/')
                )
            }

            override fun onComplete(modelDirectory: File) {
                if (isFinishing || isDestroyed) return
                dialog.dismiss()
                runLocalEnhancement(photoUri, modelDirectory)
            }

            override fun onCancelled() {
                if (isFinishing || isDestroyed) return
                dialog.dismiss()
                toast("Загрузка модели остановлена")
            }

            override fun onError(message: String) {
                if (isFinishing || isDestroyed) return
                dialog.dismiss()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Не удалось скачать модель")
                    .setMessage(message)
                    .setPositiveButton("OK", null)
                    .show()
            }
        })
    }

    private fun runLocalEnhancement(photoUri: Uri, modelDirectory: File) {
        val dialog = ProgressDialog(this).apply {
            setTitle("ИИ дорисовывает детали")
            setMessage("Обработка идёт полностью на телефоне. Это может занять несколько минут.")
            setProgressStyle(ProgressDialog.STYLE_SPINNER)
            setCancelable(false)
            show()
        }
        aiProgressDialog = dialog
        aiExecutor.execute {
            val input = File(cacheDir, "ai-input-${System.currentTimeMillis()}.jpg")
            val output = File(cacheDir, "ai-output-${System.currentTimeMillis()}.jpg")
            var keepOutput = false
            try {
                val source = contentResolver.openInputStream(photoUri)
                    ?: throw IOException("Не удалось открыть оригинал")
                source.use { inputStream ->
                    input.outputStream().use { outputStream -> inputStream.copyTo(outputStream) }
                }
                normalizeAiInput(input)
                if (!LocalPhotoAi.generate(
                    modelDirectory,
                    input,
                    output,
                    DEFAULT_AI_PROMPT
                ) || !output.isFile || output.length() == 0L) {
                    throw IOException("Модель не смогла обработать это фото")
                }
                keepOutput = true
                runOnUiThread {
                    if (isFinishing || isDestroyed) {
                        output.delete()
                        return@runOnUiThread
                    }
                    dialog.dismiss()
                    showAiResult(photoUri, output)
                }
            } catch (error: Exception) {
                output.delete()
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        dialog.dismiss()
                        AlertDialog.Builder(this)
                            .setTitle("Не удалось обработать фото")
                            .setMessage(
                                "${error.message ?: "Неизвестная ошибка"}\n\n" +
                                    "Проверь, что на устройстве достаточно свободной памяти."
                            )
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
            } finally {
                input.delete()
                if (!keepOutput) output.delete()
            }
        }
    }

    private fun showAiResult(originalUri: Uri, generatedFile: File) {
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.rgb(12, 14, 17))
            setImageBitmap(BitmapFactory.decodeFile(generatedFile.absolutePath))
            layoutParams = LinearLayout.LayoutParams(-1, dp(420))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("ИИ-версия · исходник сохранён")
            .setView(image)
            .setPositiveButton("Сохранить ИИ-версию", null)
            .setNegativeButton("Готово") { _, _ -> generatedFile.delete() }
            .setNeutralButton("Оригинал", null)
            .create()
        var showingOriginal = false
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                try {
                    showingOriginal = !showingOriginal
                    val bitmap = if (showingOriginal) {
                        contentResolver.loadThumbnail(originalUri, Size(dp(900), dp(900)), null)
                    } else {
                        BitmapFactory.decodeFile(generatedFile.absolutePath)
                    }
                    image.setImageBitmap(bitmap)
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).text =
                        if (showingOriginal) "ИИ-версия" else "Оригинал"
                } catch (error: IOException) {
                    toast("Не удалось показать оригинал: ${error.message}")
                }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                saveAiResult(generatedFile)
                dialog.dismiss()
            }
        }
        dialog.setOnDismissListener { generatedFile.delete() }
        dialog.show()
    }

    private fun saveAiResult(generatedFile: File) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "AI_${System.currentTimeMillis()}.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/MyCamera")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: run {
                toast("Не удалось сохранить ИИ-версию")
                return
            }
        try {
            val destination = contentResolver.openOutputStream(uri)
                ?: throw IOException("Не удалось открыть файл для записи")
            FileInputStream(generatedFile).use { input ->
                destination.use { output -> input.copyTo(output) }
            }
            latestPhotoUri = uri
            getPreferences(MODE_PRIVATE).edit().putString(KEY_LATEST_PHOTO, uri.toString()).apply()
            loadThumbnail(uri)
            toast("ИИ-версия сохранена рядом с оригиналом")
        } catch (error: IOException) {
            contentResolver.delete(uri, null, null)
            toast("Не удалось сохранить ИИ-версию: ${error.message}")
        }
    }

    private fun loadThumbnail(uri: Uri) {
        thumbnailExecutor.execute {
            try {
                val thumbnail = contentResolver.loadThumbnail(uri, Size(dp(64), dp(64)), null)
                runOnUiThread { galleryButton.setImageBitmap(thumbnail) }
            } catch (error: IOException) {
                android.util.Log.w(TAG, "Не удалось загрузить превью фотографии", error)
            }
        }
    }

    private fun openLatestPhoto() {
        val uri = latestPhotoUri ?: run {
            photoPicker.launch("image/*")
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "image/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (error: ActivityNotFoundException) {
            photoPicker.launch("image/*")
        }
    }

    private fun toolButton(text: String, action: () -> Unit) =
        label(text, 10f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = roundBackground(Color.rgb(35, 39, 44), dp(14))
            setOnClickListener { action() }
        }

    private fun iconButton(text: String, description: String, action: () -> Unit) =
        label(text, 17f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            contentDescription = description
            background = roundBackground(Color.argb(145, 22, 25, 29), dp(16))
            setOnClickListener { action() }
        }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
        }

    private fun roundBackground(color: Int, radius: Int) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius.toFloat()
        }

    private fun formatFactor(factor: Float) =
        if (abs(factor - factor.roundToInt()) < 0.08f) factor.roundToInt().toString()
        else String.format(java.util.Locale.US, "%.1f", factor)

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private inner class GridOverlay : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(155, 255, 255, 255)
            strokeWidth = dp(1).toFloat()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            for (division in 1..2) {
                val x = width * division / 3f
                val y = height * division / 3f
                canvas.drawLine(x, 0f, x, height.toFloat(), paint)
                canvas.drawLine(0f, y, width.toFloat(), y, paint)
            }
        }
    }

    private data class Lens(
        val id: String,
        val physicalCameraId: String?,
        val equivalentFocalLength: Float,
        val selector: CameraSelector
    )

    private enum class CaptureFormat(val label: String, val ratio: Rational) {
        SIXTEEN_NINE("16:9", Rational(16, 9)),
        FOUR_THREE("4:3", Rational(4, 3)),
        SQUARE("1:1", Rational(1, 1)),
        THREE_TWO("3:2", Rational(3, 2)),
        TWO_ONE("2:1", Rational(2, 1))
    }

    private companion object {
        const val SLIDER_STEPS = 1000
        const val KEY_LATEST_PHOTO = "latest_photo_uri"
        const val FLASH_OFF = 0
        const val FLASH_AUTO = 1
        const val FLASH_ON = 2
        const val FLASH_TORCH = 3
        const val FLASH_MODE_COUNT = 4
        const val TAG = "MainActivity"
        const val DEFAULT_AI_PROMPT =
            "Enhance this original photograph with realistic fine details and natural texture. " +
                "Preserve the subject identity, composition, colors, and lighting. Do not add or remove objects."
        val accent = Color.rgb(126, 181, 220)
        val secondaryText = Color.rgb(151, 158, 165)
    }
}
