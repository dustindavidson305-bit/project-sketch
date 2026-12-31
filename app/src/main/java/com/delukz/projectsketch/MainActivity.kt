package com.delukz.projectsketch

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : ComponentActivity() {

    private lateinit var textureView: TextureView
    private lateinit var frozenView: ImageView
    private lateinit var overlayView: OverlayView
    private lateinit var hint: TextView
    private lateinit var panel: ScrollView
    private lateinit var lockBtn: Button
    private lateinit var torchBtn: Button
    private lateinit var freezeBtn: Button
    private lateinit var rotationSeek: SeekBar
    private lateinit var cropContainer: FrameLayout

    private var fullBitmap: Bitmap? = null      // as picked (EXIF-rotated)
    private var sourceBitmap: Bitmap? = null    // after crop, before filters
    private var settings = Filters.Settings()
    private var cropFractions: FloatArray? = null
    private val filterExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var filterGeneration = 0

    // Camera
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var previewSize: Size = Size(1280, 720)
    private var flashAvailable = false
    private var torchOn = false
    private var frozen = false

    private val prefs by lazy { getSharedPreferences("projectsketch", MODE_PRIVATE) }

    private val pickPhoto = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) { }
            loadPhoto(uri, resetCrop = true)
        }
    }

    private val cameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCameraIfReady()
        else toast("Camera permission denied — you can still pick a photo, but tracing needs the camera. Grant it in Settings > Apps > Project Sketch.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        loadSettings()
        buildUi()
        restoreLastPhoto()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) cameraPermission.launch(Manifest.permission.CAMERA)
    }

    override fun onResume() {
        super.onResume()
        startCameraThread()
        if (textureView.isAvailable) startCameraIfReady()
    }

    override fun onPause() {
        closeCamera()
        stopCameraThread()
        saveSettings()
        super.onPause()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // ---------- UI ----------

    private fun bigButton(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text; textSize = 16f
        setPadding(dp(6), dp(14), dp(6), dp(14))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            .apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
        setOnClickListener { onClick() }
    }

    private fun sliderRow(
        label: String, min: Int, max: Int, initial: Int, format: (Int) -> String,
        onChange: (Int) -> Unit
    ): LinearLayout {
        val valueText = TextView(this).apply {
            text = format(initial); setTextColor(Color.WHITE); textSize = 15f
            gravity = Gravity.END; layoutParams = LinearLayout.LayoutParams(dp(64), -2)
        }
        val seek = SeekBar(this).apply {
            this.max = max - min; progress = initial - min
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = p + min; valueText.text = format(v)
                    if (fromUser) onChange(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) { saveSettings() }
            })
        }
        if (label == "Rotation") rotationSeek = seek
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(6), dp(4), dp(6))
            addView(TextView(context).apply {
                text = label; setTextColor(Color.WHITE); textSize = 15f
                layoutParams = LinearLayout.LayoutParams(dp(118), -2)
            })
            addView(seek); addView(valueText)
        }
    }

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        textureView = TextureView(this).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) =
                    startCameraIfReady()
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) =
                    configureTransform(w, h)
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
        root.addView(textureView)

        frozenView = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            scaleType = ImageView.ScaleType.FIT_XY; visibility = View.GONE
        }
        root.addView(frozenView)

        overlayView = OverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            opacity = prefs.getFloat("opacity", 0.55f)
            gridOn = prefs.getBoolean("grid", false)
            centerX = prefs.getFloat("cx", -1f); centerY = prefs.getFloat("cy", -1f)
            scale = prefs.getFloat("scale", 1f); rotationDeg = prefs.getFloat("rot", 0f)
            flipH = prefs.getBoolean("flipH", false); flipV = prefs.getBoolean("flipV", false)
            onTransformChanged = {
                if (::rotationSeek.isInitialized) {
                    val r = ((rotationDeg + 180f) % 360f + 360f) % 360f - 180f
                    rotationSeek.progress = (r.toInt() + 180).coerceIn(0, 360)
                }
            }
        }
        root.addView(overlayView)

        hint = TextView(this).apply {
            text = "Tap 📷 Photo, pick a picture, hold the phone over your paper and trace.\nDrag = move · pinch = resize · two fingers twist = rotate"
            setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(150, 0, 0, 0)); setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.TOP)
        }
        root.addView(hint)

        // Bottom controls
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(200, 18, 18, 18))
            setPadding(dp(6), dp(6), dp(6), dp(10))
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(bigButton("📷 Photo") { pickPhoto.launch(arrayOf("image/*")) })
        lockBtn = bigButton("🔓 Lock") { toggleLock() }
        row.addView(lockBtn)
        torchBtn = bigButton("🔦 Torch") { toggleTorch() }
        row.addView(torchBtn)
        row.addView(bigButton("⚙ Controls") {
            panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        })
        bottom.addView(row)

        panel = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(360))
            visibility = View.GONE
        }
        val panelInner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(12))
        }
        panelInner.addView(TextView(this).apply {
            text = "Filter"; setTextColor(Color.WHITE); textSize = 16f
            setPadding(dp(4), dp(8), 0, dp(2))
        })
        val modes = Filters.Mode.values()
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                modes.map { it.label }
            )
            setSelection(modes.indexOf(settings.mode).coerceAtLeast(0))
            layoutParams = LinearLayout.LayoutParams(-1, dp(56))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (settings.mode != modes[pos]) {
                        settings = settings.copy(mode = modes[pos]); applyFilters()
                    }
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        panelInner.addView(spinner)

        panelInner.addView(sliderRow("Opacity", 5, 100, (overlayView.opacity * 100).toInt(),
            { "$it%" }) { overlayView.opacity = it / 100f })
        panelInner.addView(sliderRow("Stencil level", 0, 255, settings.threshold,
            { "$it" }) { settings = settings.copy(threshold = it); applyFilters() })
        panelInner.addView(sliderRow("Shading levels", 2, 8, settings.shadingLevels,
            { "$it" }) { settings = settings.copy(shadingLevels = it); applyFilters() })
        panelInner.addView(sliderRow("Lightness", -100, 100, settings.lightness,
            { "$it" }) { settings = settings.copy(lightness = it); applyFilters() })
        panelInner.addView(sliderRow("Brightness", -100, 100, settings.brightness,
            { "$it" }) { settings = settings.copy(brightness = it); applyFilters() })
        panelInner.addView(sliderRow("Darkness / contrast", -100, 100, settings.contrast,
            { "$it" }) { settings = settings.copy(contrast = it); applyFilters() })
        panelInner.addView(sliderRow("Rotation", -180, 180,
            overlayView.rotationDeg.toInt().coerceIn(-180, 180), { "$it°" }) {
            overlayView.rotationDeg = it.toFloat(); overlayView.invalidate()
        })

        val checks = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        checks.addView(CheckBox(this).apply {
            text = "Invert"; setTextColor(Color.WHITE); textSize = 16f
            isChecked = settings.invert
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
            setOnCheckedChangeListener { _, c ->
                settings = settings.copy(invert = c); applyFilters()
            }
        })
        checks.addView(CheckBox(this).apply {
            text = "Grid"; setTextColor(Color.WHITE); textSize = 16f
            isChecked = overlayView.gridOn
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
            setOnCheckedChangeListener { _, c -> overlayView.gridOn = c }
        })
        panelInner.addView(checks)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(bigButton("✂ Crop") { openCrop() })
        row2.addView(bigButton("⇋ Flip H") {
            overlayView.flipH = !overlayView.flipH; overlayView.invalidate(); saveSettings()
        })
        row2.addView(bigButton("⇵ Flip V") {
            overlayView.flipV = !overlayView.flipV; overlayView.invalidate(); saveSettings()
        })
        panelInner.addView(row2)

        val row3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row3.addView(bigButton("⟳ Rotate 90°") {
            overlayView.rotationDeg = (overlayView.rotationDeg + 90f) % 360f
            overlayView.invalidate(); overlayView.onTransformChanged?.invoke(); saveSettings()
        })
        freezeBtn = bigButton("❄ Freeze") { toggleFreeze() }
        row3.addView(freezeBtn)
        row3.addView(bigButton("⌂ Reset") {
            overlayView.resetTransform(); saveSettings(); toast("Picture centred and reset.")
        })
        panelInner.addView(row3)

        panelInner.addView(TextView(this).apply {
            text = "Tip: Stencil or Outline + opacity around 50% traces cleanest. " +
                "Lock it before you start drawing so your hand can't shift it. " +
                "Torch helps on dim paper."
            setTextColor(Color.LTGRAY); textSize = 14f; setPadding(dp(4), dp(10), dp(4), 0)
        })
        panel.addView(panelInner)
        bottom.addView(panel)
        root.addView(bottom)

        cropContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            visibility = View.GONE; setBackgroundColor(Color.BLACK)
        }
        root.addView(cropContainer)

        // Keep controls clear of status/nav bars
        root.setOnApplyWindowInsetsListener { _, insets ->
            val top = insets.systemWindowInsetTop
            val bottomInset = insets.systemWindowInsetBottom
            (hint.layoutParams as FrameLayout.LayoutParams).topMargin = top
            bottom.setPadding(dp(6), dp(6), dp(6), dp(10) + bottomInset)
            insets
        }
        setContentView(root)
    }

    private fun toggleLock() {
        overlayView.locked = !overlayView.locked
        lockBtn.text = if (overlayView.locked) "🔒 Locked" else "🔓 Lock"
        hint.visibility = if (overlayView.locked) View.GONE else View.VISIBLE
        if (overlayView.locked) {
            panel.visibility = View.GONE
            toast("Locked — touching the screen won't move the picture. Tap Locked to unlock.")
        }
    }

    private fun toggleFreeze() {
        if (!frozen) {
            val bmp = if (textureView.isAvailable) textureView.bitmap else null
            if (bmp == null) { toast("No camera picture to freeze yet."); return }
            frozenView.setImageBitmap(bmp); frozenView.visibility = View.VISIBLE
            frozen = true; freezeBtn.text = "▶ Unfreeze"
        } else {
            frozenView.visibility = View.GONE; frozen = false; freezeBtn.text = "❄ Freeze"
        }
    }

    // ---------- Photo + filters ----------

    private fun restoreLastPhoto() {
        val uriStr = prefs.getString("photoUri", null) ?: return
        val cf = prefs.getString("crop", null)
        if (cf != null) cropFractions = cf.split(",").mapNotNull { it.toFloatOrNull() }
            .takeIf { it.size == 4 }?.toFloatArray()
        loadPhoto(Uri.parse(uriStr), resetCrop = false, quiet = true)
    }

    private fun loadPhoto(uri: Uri, resetCrop: Boolean, quiet: Boolean = false) {
        filterExecutor.execute {
            try {
                val bmp = decodePhoto(uri) ?: throw IllegalStateException("could not decode")
                runOnUiThread {
                    fullBitmap = bmp
                    if (resetCrop) { cropFractions = null; overlayView.resetTransform() }
                    applyCrop()
                    prefs.edit().putString("photoUri", uri.toString()).apply()
                    if (!quiet) toast("Picture loaded — drag / pinch to line it up over your paper.")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (!quiet) toast("Couldn't open that picture: ${e.message}")
                }
            }
        }
    }

    private fun decodePhoto(uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null
        // EXIF rotation
        try {
            val exif = contentResolver.openInputStream(uri)?.use { ExifInterface(it) }
            val orient = exif?.getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
            ) ?: ExifInterface.ORIENTATION_NORMAL
            val deg = when (orient) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (deg != 0f) {
                val m = Matrix().apply { postRotate(deg) }
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            }
        } catch (_: Exception) { }
        return bmp
    }

    private fun applyCrop() {
        val full = fullBitmap ?: return
        val cf = cropFractions
        sourceBitmap = if (cf == null) full else {
            val r = Filters.cropRect(full.width, full.height, cf[0], cf[1], cf[2], cf[3])
            Bitmap.createBitmap(full, r[0], r[1], r[2], r[3])
        }
        applyFilters()
    }

    private fun applyFilters() {
        val src = sourceBitmap ?: return
        val s = settings
        val gen = ++filterGeneration
        filterExecutor.execute {
            val w = src.width; val h = src.height
            val pixels = IntArray(w * h)
            src.getPixels(pixels, 0, w, 0, 0, w, h)
            val out = Filters.apply(pixels, w, h, s)
            val bmp = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
            runOnUiThread {
                if (gen == filterGeneration) {
                    overlayView.bitmap = bmp
                    hint.visibility = if (overlayView.locked) View.GONE else View.VISIBLE
                }
            }
        }
        saveSettings()
    }

    private fun openCrop() {
        val full = fullBitmap
        if (full == null) { toast("Pick a photo first, then crop it."); return }
        cropContainer.removeAllViews()
        val cropView = CropView(this, full).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        cropContainer.addView(cropView)
        cropContainer.addView(TextView(this).apply {
            text = "Drag the corners / edges to crop"
            setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(150, 0, 0, 0)); setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.TOP)
        })
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.argb(220, 18, 18, 18)); setPadding(dp(6), dp(6), dp(6), dp(16))
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        }
        buttons.addView(bigButton("✂ Apply crop") {
            cropFractions = cropView.cropFractions()
            cropContainer.visibility = View.GONE
            applyCrop(); saveSettings()
        })
        buttons.addView(bigButton("Full picture") {
            cropFractions = null
            cropContainer.visibility = View.GONE
            applyCrop(); saveSettings()
        })
        buttons.addView(bigButton("Cancel") { cropContainer.visibility = View.GONE })
        cropContainer.addView(buttons)
        cropContainer.visibility = View.VISIBLE
    }

    // ---------- Settings persistence ----------

    private fun loadSettings() {
        settings = Filters.Settings(
            mode = try {
                Filters.Mode.valueOf(prefs.getString("mode", "NONE") ?: "NONE")
            } catch (_: Exception) { Filters.Mode.NONE },
            threshold = prefs.getInt("threshold", 128),
            lightness = prefs.getInt("lightness", 0),
            brightness = prefs.getInt("brightness", 0),
            contrast = prefs.getInt("contrast", 0),
            invert = prefs.getBoolean("invert", false),
            shadingLevels = prefs.getInt("shadingLevels", 5)
        )
    }

    private fun saveSettings() {
        if (!::overlayView.isInitialized) return
        prefs.edit()
            .putString("mode", settings.mode.name)
            .putInt("threshold", settings.threshold)
            .putInt("lightness", settings.lightness)
            .putInt("brightness", settings.brightness)
            .putInt("contrast", settings.contrast)
            .putBoolean("invert", settings.invert)
            .putInt("shadingLevels", settings.shadingLevels)
            .putFloat("opacity", overlayView.opacity)
            .putBoolean("grid", overlayView.gridOn)
            .putFloat("cx", overlayView.centerX).putFloat("cy", overlayView.centerY)
            .putFloat("scale", overlayView.scale).putFloat("rot", overlayView.rotationDeg)
            .putBoolean("flipH", overlayView.flipH).putBoolean("flipV", overlayView.flipV)
            .putString("crop", cropFractions?.joinToString(","))
            .apply()
    }

    // ---------- Camera2 ----------

    private fun startCameraThread() {
        if (cameraThread != null) return
        cameraThread = HandlerThread("camera").also { it.start() }
        cameraHandler = Handler(cameraThread!!.looper)
    }

    private fun stopCameraThread() {
        cameraThread?.quitSafely()
        try { cameraThread?.join(500) } catch (_: Exception) { }
        cameraThread = null; cameraHandler = null
    }

    private fun startCameraIfReady() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) return
        if (!::textureView.isInitialized || !textureView.isAvailable) return
        if (cameraDevice != null) return
        val manager = getSystemService(CameraManager::class.java) ?: return
        try {
            val cameraId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull() ?: return
            val chars = manager.getCameraCharacteristics(cameraId)
            flashAvailable = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList() ?: emptyList()
            previewSize = choosePreviewSize(sizes)
            textureView.surfaceTexture?.setDefaultBufferSize(previewSize.width, previewSize.height)
            configureTransform(textureView.width, textureView.height)
            @Suppress("MissingPermission")
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera; createPreviewSession()
                }
                override fun onDisconnected(camera: CameraDevice) {
                    camera.close(); if (cameraDevice == camera) cameraDevice = null
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close(); if (cameraDevice == camera) cameraDevice = null
                    runOnUiThread { toast("Camera error $error — close other camera apps and reopen Project Sketch.") }
                }
            }, cameraHandler)
        } catch (e: Exception) {
            toast("Couldn't start camera: ${e.message}")
        }
    }

    private fun choosePreviewSize(sizes: List<Size>): Size {
        if (sizes.isEmpty()) return Size(1280, 720)
        // Prefer ~16:9, at most 1920 wide, largest that fits (sharp paper view, sane power)
        val targetRatio = 16f / 9f
        return sizes.filter { it.width <= 1920 && it.height <= 1920 }
            .minWithOrNull(compareBy<Size> {
                abs(it.width.toFloat() / it.height - targetRatio)
            }.thenByDescending { it.width * it.height })
            ?: sizes.maxByOrNull { it.width * it.height }!!
    }

    private fun createPreviewSession() {
        val camera = cameraDevice ?: return
        val texture = textureView.surfaceTexture ?: return
        texture.setDefaultBufferSize(previewSize.width, previewSize.height)
        val surface = Surface(texture)
        try {
            previewBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.FLASH_MODE,
                    if (torchOn) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
            }
            @Suppress("DEPRECATION")
            camera.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    try {
                        previewBuilder?.build()?.let {
                            session.setRepeatingRequest(it, null, cameraHandler)
                        }
                    } catch (_: Exception) { }
                }
                override fun onConfigureFailed(session: CameraCaptureSession) {
                    runOnUiThread { toast("Camera preview failed to start.") }
                }
            }, cameraHandler)
        } catch (e: Exception) {
            runOnUiThread { toast("Camera preview error: ${e.message}") }
        }
    }

    private fun toggleTorch() {
        if (!flashAvailable) { toast("This camera has no torch/flash."); return }
        torchOn = !torchOn
        torchBtn.text = if (torchOn) "🔦 Torch ON" else "🔦 Torch"
        val session = captureSession; val builder = previewBuilder
        if (session != null && builder != null) {
            try {
                builder.set(CaptureRequest.FLASH_MODE,
                    if (torchOn) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
                session.setRepeatingRequest(builder.build(), null, cameraHandler)
            } catch (_: Exception) { }
        }
    }

    private fun closeCamera() {
        try { captureSession?.close() } catch (_: Exception) { }
        captureSession = null
        try { cameraDevice?.close() } catch (_: Exception) { }
        cameraDevice = null
        previewBuilder = null
    }

    /** Fill-crop transform so the preview isn't stretched (standard Camera2 TextureView math). */
    private fun configureTransform(viewWidth: Int, viewHeight: Int) {
        if (viewWidth == 0 || viewHeight == 0 || !::textureView.isInitialized) return
        val rotation = windowManager.defaultDisplay.rotation
        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())
        val centerX = viewRect.centerX(); val centerY = viewRect.centerY()
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            val bufferRect = RectF(0f, 0f, previewSize.height.toFloat(), previewSize.width.toFloat())
            bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY())
            matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
            val scale = maxOf(
                viewHeight.toFloat() / previewSize.height,
                viewWidth.toFloat() / previewSize.width
            )
            matrix.postScale(scale, scale, centerX, centerY)
            matrix.postRotate((90 * (rotation - 2)).toFloat(), centerX, centerY)
        } else {
            // Portrait: preview buffer is landscape; scale to fill height, crop sides
            val bufferRatio = previewSize.width.toFloat() / previewSize.height
            val viewRatio = viewHeight.toFloat() / viewWidth  // rotated buffer ratio on screen
            if (abs(bufferRatio - viewRatio) > 0.01f) {
                val scaleX = viewRatio / bufferRatio
                if (scaleX > 1f) matrix.postScale(scaleX, 1f, centerX, centerY)
                else matrix.postScale(1f, 1f / scaleX, centerX, centerY)
            }
        }
        textureView.setTransform(matrix)
    }
}
