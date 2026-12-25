package com.example.mycamera

import android.Manifest
import android.app.AlertDialog
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView

class MainActivity : ComponentActivity() {
    private lateinit var camera: LifecycleCameraController

    private val permission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it) camera.bindToLifecycle(this) else toast("Нужен доступ к камере")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        camera = LifecycleCameraController(this)
        camera.imageCaptureMode = ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
        val preview = PreviewView(this)
        preview.controller = camera

        val zooms = LinearLayout(this)
        zooms.gravity = Gravity.CENTER
        for (z in listOf(0.6f, 1f, 2f)) {
            zooms.addView(textButton("${z}×") { zoom(z) })
        }

        val shutter = Button(this)
        shutter.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            setStroke(12, Color.GRAY)
        }
        shutter.setOnClickListener { takePhoto() }

        val bottom = FrameLayout(this)
        bottom.addView(shutter, FrameLayout.LayoutParams(220, 220, Gravity.CENTER))
        bottom.addView(textButton("ⓘ") { cameraInfo() },
            FrameLayout.LayoutParams(180, 180, Gravity.START or Gravity.CENTER_VERTICAL))
        bottom.addView(textButton("⟲") { flip() },
            FrameLayout.LayoutParams(180, 180, Gravity.END or Gravity.CENTER_VERTICAL))

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.BLACK)
        root.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(zooms, LinearLayout.LayoutParams(-1, 160))
        root.addView(bottom, LinearLayout.LayoutParams(-1, 320))
        setContentView(root)

        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            camera.bindToLifecycle(this)
        else permission.launch(Manifest.permission.CAMERA)
    }

    private fun textButton(label: String, action: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 18f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(45, 25, 45, 25)
        setOnClickListener { action() }
    }

    private fun zoom(value: Float) {
        val state = camera.zoomState.value ?: return
        camera.setZoomRatio(value.coerceIn(state.minZoomRatio, state.maxZoomRatio))
        if (value < state.minZoomRatio) toast("Этот зум недоступен")
    }

    private fun flip() {
        camera.cameraSelector =
            if (camera.cameraSelector == CameraSelector.DEFAULT_BACK_CAMERA)
                CameraSelector.DEFAULT_FRONT_CAMERA
            else CameraSelector.DEFAULT_BACK_CAMERA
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
            override fun onImageSaved(result: ImageCapture.OutputFileResults) = toast("Сохранено")
            override fun onError(e: ImageCaptureException) = toast("Ошибка: ${e.message}")
        })
    }

    private fun cameraInfo() {
        val manager = getSystemService(CameraManager::class.java)
        val key = CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
        val info = StringBuilder()
        for (id in manager.cameraIdList) {
            val c = manager.getCameraCharacteristics(id)
            info.append("Камера $id: ${c.get(key)?.joinToString()}\n")
            for (p in c.physicalCameraIds) {
                val f = manager.getCameraCharacteristics(p).get(key)?.joinToString()
                info.append("   внутри $p: $f\n")
            }
        }
        AlertDialog.Builder(this)
            .setMessage(info).setPositiveButton("OK", null).show()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}
