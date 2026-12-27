package com.example.mycamera

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private lateinit var camera: LifecycleCameraController
    private lateinit var zoomValue: TextView
    private lateinit var zoomSeekBar: SeekBar
    private lateinit var flashButton: TextView
    private lateinit var cinematicToggle: TextView
    private lateinit var cinematicOverlay: View
    private lateinit var cinematicBars: LinearLayout
    private lateinit var wideButton: TextView
    private lateinit var mainButton: TextView
    private lateinit var teleButton: TextView
    private lateinit var formatFourThree: TextView
    private lateinit var formatSixteenNine: TextView
    private var isFrontCamera = false
    private var isFlashOn = false
    private var isCinematic = false
    private var isSixteenNine = false

    private val permission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it) {
                camera.bindToLifecycle(this)
                refreshControls()
            } else {
                toast("Нужен доступ к камере")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        camera = LifecycleCameraController(this).apply {
            imageCaptureMode = ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
        }
        setContentView(createCameraScreen())

        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            camera.bindToLifecycle(this)
            refreshControls()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun createCameraScreen(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ink)
        }
        val preview = PreviewView(this).apply {
            controller = camera
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        val previewFrame = FrameLayout(this)
        previewFrame.addView(preview, FrameLayout.LayoutParams(-1, -1))

        cinematicOverlay = View(this).apply {
            setBackgroundColor(Color.argb(24, 222, 188, 143))
            visibility = View.GONE
        }
        previewFrame.addView(cinematicOverlay, FrameLayout.LayoutParams(-1, -1))

        cinematicBars = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(View(this@MainActivity).apply { setBackgroundColor(Color.BLACK) },
                LinearLayout.LayoutParams(-1, dp(22)))
            addView(View(this@MainActivity), LinearLayout.LayoutParams(1, 0, 1f))
            addView(View(this@MainActivity).apply { setBackgroundColor(Color.BLACK) },
                LinearLayout.LayoutParams(-1, dp(22)))
        }
        previewFrame.addView(cinematicBars, FrameLayout.LayoutParams(-1, -1))
        previewFrame.addView(createHeader(), FrameLayout.LayoutParams(-1, dp(84), Gravity.TOP))
        root.addView(previewFrame, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(createControls(), LinearLayout.LayoutParams(-1, -2))
        return root
    }

    private fun createHeader(): View {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(8))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(168, 7, 13, 20), Color.TRANSPARENT)
            )
        }
        val title = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        title.addView(label("❄  СЕВЕР", 14f, snow, true))
        title.addView(label("ЗИМНЯЯ КАМЕРА  ·  ФОТО", 10f, whiteMuted))
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        flashButton = pillButton("⚡", "Вспышка") {
            val hasFlash = camera.cameraInfo?.hasFlashUnit() == true
            if (!hasFlash) {
                toast("На этой камере нет вспышки")
            } else {
                isFlashOn = !isFlashOn
                camera.enableTorch(isFlashOn)
                updateFlashButton()
            }
        }
        header.addView(flashButton, LinearLayout.LayoutParams(dp(54), dp(42)))
        return header
    }

    private fun createControls(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(16))
            background = GradientDrawable().apply {
                setColor(panelColor)
                cornerRadii = floatArrayOf(dp(24).toFloat(), dp(24).toFloat(),
                    dp(24).toFloat(), dp(24).toFloat(), 0f, 0f, 0f, 0f)
            }
        }

        val zoomTitle = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        zoomTitle.addView(label("ЭКВИВАЛЕНТ, ММ", 10f, whiteMuted, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        zoomValue = label("24 мм", 20f, snow, true)
        zoomTitle.addView(zoomValue)
        panel.addView(zoomTitle)

        zoomSeekBar = SeekBar(this).apply {
            max = sliderSteps
            progressTintList = ColorStateList.valueOf(snow)
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = ColorStateList.valueOf(Color.rgb(59, 73, 87))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) setZoomFromSlider(progress)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        panel.addView(zoomSeekBar, LinearLayout.LayoutParams(-1, dp(32)))
        panel.addView(ZoomTickMarks(this), LinearLayout.LayoutParams(-1, dp(12)))

        val lensRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(8))
        }
        wideButton = lensButton("0.6×", "ШИРИК") { chooseZoom(0.6f) }
        mainButton = lensButton("1×", "ОСНОВА") { chooseZoom(1f) }
        teleButton = lensButton("2×", "ТЕЛЕ") { chooseZoom(2f) }
        lensRow.addView(wideButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(8)
        })
        lensRow.addView(mainButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(8)
        })
        lensRow.addView(teleButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        panel.addView(lensRow)

        val settingsRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        settingsRow.addView(label("ФОРМАТ", 10f, whiteMuted, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        formatFourThree = formatButton("4:3") { setCaptureFormat(false) }
        formatSixteenNine = formatButton("16:9") { setCaptureFormat(true) }
        settingsRow.addView(formatFourThree, LinearLayout.LayoutParams(dp(64), dp(34)).apply {
            marginEnd = dp(6)
        })
        settingsRow.addView(formatSixteenNine, LinearLayout.LayoutParams(dp(64), dp(34)))
        panel.addView(settingsRow)

        val cinematicRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(8))
            setOnClickListener { setCinematic(!isCinematic) }
        }
        val cinematicCopy = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        cinematicCopy.addView(label("ЭФФЕКТ «КИНО»", 12f, white, true))
        cinematicCopy.addView(label("Тёплый предпросмотр и широкие рамки", 10f, whiteMuted))
        cinematicRow.addView(cinematicCopy, LinearLayout.LayoutParams(0, -2, 1f))
        cinematicToggle = label("КИНО", 10f, white, true).apply {
            gravity = Gravity.CENTER
            background = roundBackground(Color.rgb(44, 54, 66), dp(20))
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        cinematicRow.addView(cinematicToggle)
        panel.addView(cinematicRow)

        val shutterRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
        }
        val flipButton = pillButton("↻", "Камера") { flip() }
        shutterRow.addView(flipButton, LinearLayout.LayoutParams(dp(58), dp(58)))
        shutterRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val shutter = FrameLayout(this).apply {
            background = roundBackground(Color.WHITE, dp(48)).also {
                it.setStroke(dp(3), snow)
            }
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setOnClickListener { takePhoto() }
            contentDescription = "Сделать фото"
        }
        shutter.addView(View(this).apply {
            background = roundBackground(Color.WHITE, dp(40))
            setBackgroundColor(Color.WHITE)
        }, FrameLayout.LayoutParams(-1, -1))
        shutterRow.addView(shutter, LinearLayout.LayoutParams(dp(72), dp(72)))
        shutterRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        shutterRow.addView(label("ТОЛЬКО ФОТО", 9f, whiteMuted, true),
            LinearLayout.LayoutParams(dp(74), -2))
        panel.addView(shutterRow)
        return panel
    }

    private fun lensButton(zoom: String, lens: String, action: () -> Unit) =
        label("$zoom\n$lens", 11f, white).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 0.9f)
            background = roundBackground(Color.rgb(31, 42, 54), dp(16))
            setOnClickListener { action() }
        }

    private fun formatButton(text: String, action: () -> Unit) =
        label(text, 11f, white).apply {
            gravity = Gravity.CENTER
            background = roundBackground(Color.rgb(31, 42, 54), dp(14))
            setOnClickListener { action() }
        }

    private fun pillButton(text: String, description: String, action: () -> Unit) =
        label(text, 18f, white).apply {
            gravity = Gravity.CENTER
            contentDescription = description
            background = roundBackground(Color.argb(140, 27, 38, 51), dp(18))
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

    private fun setZoomFromSlider(progress: Int) {
        val state = camera.zoomState.value ?: return
        val ratio = state.minZoomRatio +
            (state.maxZoomRatio - state.minZoomRatio) * progress / sliderSteps.toFloat()
        camera.setZoomRatio(ratio)
        updateZoomLabels(ratio)
    }

    private fun chooseZoom(requested: Float) {
        val state = camera.zoomState.value ?: return
        val actual = requested.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        camera.setZoomRatio(actual)
        zoomSeekBar.progress = ((actual - state.minZoomRatio) /
            (state.maxZoomRatio - state.minZoomRatio).coerceAtLeast(0.01f) * sliderSteps)
            .roundToInt().coerceIn(0, sliderSteps)
        updateZoomLabels(actual)
        if (actual != requested) toast("Этот объектив недоступен на устройстве")
    }

    private fun updateZoomLabels(ratio: Float) {
        zoomValue.text = "${(24f * ratio).roundToInt()} мм"
        val selected = when {
            ratio < 0.82f -> 0
            ratio < 1.5f -> 1
            else -> 2
        }
        setLensSelected(wideButton, selected == 0)
        setLensSelected(mainButton, selected == 1)
        setLensSelected(teleButton, selected == 2)
    }

    private fun setLensSelected(button: TextView, selected: Boolean) {
        button.background = roundBackground(
            if (selected) Color.rgb(45, 80, 101) else Color.rgb(31, 42, 54),
            dp(16)
        ).also {
            if (selected) it.setStroke(dp(1), snow)
        }
    }

    private fun setCaptureFormat(wide: Boolean) {
        isSixteenNine = wide
        camera.imageCaptureResolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(
                if (wide) AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
                else AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            )
            .build()
        updateFormatButtons()
        toast(if (wide) "Формат фото 16:9" else "Формат фото 4:3")
    }

    private fun updateFormatButtons() {
        formatFourThree.background = roundBackground(
            if (!isSixteenNine) Color.rgb(45, 80, 101) else Color.rgb(31, 42, 54), dp(14)
        )
        formatSixteenNine.background = roundBackground(
            if (isSixteenNine) Color.rgb(45, 80, 101) else Color.rgb(31, 42, 54), dp(14)
        )
    }

    private fun setCinematic(enabled: Boolean) {
        isCinematic = enabled
        cinematicOverlay.visibility = if (enabled) View.VISIBLE else View.GONE
        cinematicBars.visibility = if (enabled) View.VISIBLE else View.GONE
        cinematicToggle.apply {
            text = if (enabled) "ВКЛ" else "КИНО"
            background = roundBackground(
                if (enabled) Color.rgb(117, 79, 48) else Color.rgb(44, 54, 66),
                dp(20)
            )
        }
        toast(if (enabled) "Кинематографичный вид включён" else "Киноэффект выключен")
    }

    private fun updateFlashButton() {
        flashButton.text = if (isFlashOn) "⚡" else "✧"
        flashButton.background = roundBackground(
            if (isFlashOn) Color.rgb(117, 79, 48) else Color.argb(140, 27, 38, 51),
            dp(18)
        )
    }

    private fun refreshControls() {
        camera.zoomState.observe(this) { state ->
            zoomSeekBar.progress = ((state.zoomRatio - state.minZoomRatio) /
                (state.maxZoomRatio - state.minZoomRatio).coerceAtLeast(0.01f) * sliderSteps)
                .roundToInt().coerceIn(0, sliderSteps)
            updateZoomLabels(state.zoomRatio)
        }
        updateFlashButton()
        updateFormatButtons()
    }

    private fun flip() {
        isFrontCamera = !isFrontCamera
        camera.cameraSelector = if (isFrontCamera) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        isFlashOn = false
        camera.enableTorch(false)
        updateFlashButton()
    }

    private fun takePhoto() {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_${System.currentTimeMillis()}")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/MyCamera")
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()
        camera.takePicture(options, mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) = toast("Фото сохранено")
            override fun onError(e: ImageCaptureException) = toast("Ошибка фото: ${e.message}")
        })
    }

    private fun roundBackground(color: Int, radius: Int) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius.toFloat()
        }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun toast(text: String) =
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private inner class ZoomTickMarks(context: android.content.Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(105, 127, 145)
            strokeWidth = dp(1).toFloat()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val step = width / 30f
            for (index in 0..30) {
                val height = if (index % 5 == 0) dp(8).toFloat() else dp(4).toFloat()
                val x = index * step
                canvas.drawLine(x, 0f, x, height, paint)
            }
        }
    }

    private companion object {
        const val sliderSteps = 1000
        val ink = Color.rgb(7, 12, 18)
        val panelColor = Color.rgb(15, 23, 33)
        val white = Color.rgb(245, 248, 250)
        val whiteMuted = Color.rgb(153, 170, 184)
        val snow = Color.rgb(170, 222, 247)
    }
}
