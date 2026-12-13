package com.kurumi.assistant

import androidx.activity.ComponentActivity
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Camera is bound only while this explicitly opened Activity is visible.
 * A still frame is analyzed on-device first; upload happens only after explicit capture.
 */
class VisionCameraActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var status: TextView
    private lateinit var captureButton: Button
    private lateinit var cameraExecutor: ExecutorService
    private var cameraController: LifecycleCameraController? = null
    private var analyzing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        buildUi()
        startCamera()
    }

    private fun buildUi() {
        val root = FrameLayout(this)
        previewView = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        root.addView(previewView)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 24, 24, 28)
            setBackgroundColor(0xCC100D1B.toInt())
        }
        status = TextView(this).apply {
            text = "VISÃO DA KURUMI · CÂMERA ATIVA"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(8, 8, 8, 18)
        }
        captureButton = Button(this).apply {
            text = "Capturar e analisar"
            setOnClickListener { captureAndAnalyze() }
        }
        val closeButton = Button(this).apply {
            text = "Desligar câmera"
            setOnClickListener { finish() }
        }
        controls.addView(status, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        controls.addView(captureButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        controls.addView(closeButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        root.addView(controls, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM,
        ))
        setContentView(root)
    }

    private fun startCamera() {
        status.text = "Preparando câmera…"
        try {
            val controller = LifecycleCameraController(this).apply {
                cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
                setEnabledUseCases(CameraController.IMAGE_CAPTURE)
            }
            cameraController = controller
            controller.bindToLifecycle(this)
            previewView.controller = controller
            status.text = "Estou observando. Toque para analisar uma imagem."
        } catch (error: Exception) {
            status.text = "Não consegui iniciar a câmera: ${error.localizedMessage ?: "erro"}"
        }
    }

    private fun captureAndAnalyze() {
        val controller = cameraController ?: return
        if (analyzing) return
        analyzing = true
        captureButton.isEnabled = false
        status.text = "Capturando a cena…"
        val photo = File(cacheDir, "kurumi_vision_${System.currentTimeMillis()}.jpg")
        val options = ImageCapture.OutputFileOptions.Builder(photo).build()
        controller.takePicture(
            options,
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    runOnUiThread { status.text = "Analisando o que estou vendo…" }
                    try {
                        val bitmap = android.graphics.BitmapFactory.decodeFile(photo.absolutePath)
                        if (bitmap == null) {
                            photo.delete()
                            finishAnalysis("Não consegui ler a imagem capturada.")
                            return
                        }
                        val input = InputImage.fromBitmap(bitmap, 0)
                        val labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
                        labeler.process(input)
                            .addOnSuccessListener { labels ->
                                val best = labels.sortedByDescending { it.confidence }
                                    .take(6).filter { it.confidence >= 0.45f }.map { it.text }
                                val description = if (best.isEmpty()) {
                                    "Consegui capturar a imagem, mas não identifiquei objetos com confiança suficiente."
                                } else {
                                    "Na cena, identifiquei: ${best.joinToString(", ")}."
                                }
                                bitmap.recycle()
                                labeler.close()
                                finishAnalysis(description, photo.absolutePath)
                            }
                            .addOnFailureListener { error ->
                                bitmap.recycle()
                                labeler.close()
                                photo.delete()
                                finishAnalysis("A análise visual local falhou: ${error.localizedMessage ?: "erro desconhecido"}.")
                            }
                    } catch (error: Exception) {
                        photo.delete()
                        finishAnalysis("Não consegui analisar essa imagem.")
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    photo.delete()
                    finishAnalysis("Não consegui capturar a imagem: ${exception.message ?: "erro"}.")
                }
            },
        )
    }

    private fun finishAnalysis(description: String, imagePath: String? = null) {
        runOnUiThread {
            val result = intent.putExtra(EXTRA_VISION_DESCRIPTION, description)
            if (imagePath != null) result.putExtra(EXTRA_VISION_IMAGE_PATH, imagePath)
            setResult(RESULT_OK, result)
            status.text = description
            captureButton.isEnabled = true
            analyzing = false
            previewView.postDelayed({ finish() }, 900L)
        }
    }

    override fun onDestroy() {
        previewView.controller = null
        cameraController = null
        if (::cameraExecutor.isInitialized) cameraExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_VISION_DESCRIPTION = "com.kurumi.assistant.VISION_DESCRIPTION"
        const val EXTRA_VISION_IMAGE_PATH = "com.kurumi.assistant.VISION_IMAGE_PATH"
    }
}
