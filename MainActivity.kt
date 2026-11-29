package com.fujiretro.booth

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var tvExpCounter: TextView
    private lateinit var tvCountdown: TextView
    private lateinit var tvStatusBanner: TextView
    private lateinit var tvBtInfo: TextView
    private lateinit var flashOverlay: View
    private lateinit var ivStripPreview: ImageView
    private lateinit var btnOpenStrip: Button

    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_FRONT
    private var filterMode = "LINE" // LINE, HIGHKEY, WARM, NORMAL

    private val maxExp = 24
    private val capturedFrames = mutableListOf<Bitmap>()
    private var lastStripBitmap: Bitmap? = null
    private var isBoothRunning = false

    private var selectedBtDevice: BluetoothDevice? = null
    private val sppUuid: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val camOk = grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (camOk) {
            startCameraX()
        } else {
            tvStatusBanner.text = "Izin kamera ditolak. Aktifkan di Pengaturan aplikasi."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        tvExpCounter = findViewById(R.id.tvExpCounter)
        tvCountdown = findViewById(R.id.tvCountdown)
        tvStatusBanner = findViewById(R.id.tvStatusBanner)
        tvBtInfo = findViewById(R.id.tvBtInfo)
        flashOverlay = findViewById(R.id.flashOverlay)
        ivStripPreview = findViewById(R.id.ivStripPreview)
        btnOpenStrip = findViewById(R.id.btnOpenStrip)

        setupFilterButtons()
        setupActionButtons()
        updateCounters()

        ensureCameraAndBtPermissions()
    }

    private fun ensureCameraAndBtPermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_SCAN)
            }
        }

        if (needed.isEmpty()) {
            startCameraX()
        } else {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun startCameraX() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val cameraProvider = providerFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()

            val selector = CameraSelector.Builder()
                .requireLensFacing(lensFacing)
                .build()

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(this, selector, preview, imageCapture)
                tvStatusBanner.text = if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                    "Kamera Depan Aktif (Photobooth)"
                } else {
                    "Kamera Belakang Aktif"
                }
            } catch (e: Exception) {
                tvStatusBanner.text = "Gagal memulai kamera: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun setupFilterButtons() {
        val btnLine = findViewById<Button>(R.id.btnFilterLine)
        val btnHighKey = findViewById<Button>(R.id.btnFilterHighKey)
        val btnWarm = findViewById<Button>(R.id.btnFilterWarm)
        val btnNormal = findViewById<Button>(R.id.btnFilterNormal)
        val all = listOf(btnLine, btnHighKey, btnWarm, btnNormal)

        fun highlight(active: Button, mode: String) {
            filterMode = mode
            all.forEach {
                it.setBackgroundColor(Color.parseColor("#25211D"))
                it.setTextColor(Color.parseColor("#F2EDE4"))
            }
            active.setBackgroundColor(Color.parseColor("#E67E22"))
            active.setTextColor(Color.parseColor("#111111"))
            tvStatusBanner.text = "Filter aktif: $mode"
        }

        btnLine.setOnClickListener { highlight(btnLine, "LINE") }
        btnHighKey.setOnClickListener { highlight(btnHighKey, "HIGHKEY") }
        btnWarm.setOnClickListener { highlight(btnWarm, "WARM") }
        btnNormal.setOnClickListener { highlight(btnNormal, "NORMAL") }
    }

    private fun setupActionButtons() {
        findViewById<Button>(R.id.btnFlipCamera).setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                CameraSelector.LENS_FACING_BACK
            } else {
                CameraSelector.LENS_FACING_FRONT
            }
            startCameraX()
        }

        findViewById<Button>(R.id.btnShutter).setOnClickListener {
            if (!isBoothRunning) {
                captureSinglePhoto { bmp ->
                    capturedFrames.add(bmp)
                    updateCounters()
                    rebuildBoothStrip()
                }
            }
        }

        findViewById<Button>(R.id.btnBooth4x).setOnClickListener {
            if (isBoothRunning) return@setOnClickListener
            lifecycleScope.launch {
                isBoothRunning = true
                for (shotIdx in 1..4) {
                    for (c in 3 downTo 1) {
                        tvCountdown.visibility = View.VISIBLE
                        tvCountdown.text = c.toString()
                        delay(700)
                    }
                    tvCountdown.visibility = View.GONE
                    val bmp = suspendCapturePhoto()
                    if (bmp != null) {
                        capturedFrames.add(bmp)
                        updateCounters()
                        rebuildBoothStrip()
                    }
                    if (shotIdx < 4) delay(450)
                }
                isBoothRunning = false
                tvStatusBanner.text = "Sesi Booth 4x selesai! Siap cetak atau simpan."
            }
        }

        btnOpenStrip.setOnClickListener {
            rebuildBoothStrip()
            lastStripBitmap?.let { bmp ->
                saveStripToGallery(bmp)
                Toast.makeText(this, "Strip disimpan ke Galeri", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnPickBt).setOnClickListener {
            showPairedBluetoothDialog()
        }

        findViewById<Button>(R.id.btnPrintBt).setOnClickListener {
            val strip = lastStripBitmap
            if (strip == null) {
                Toast.makeText(this, "Ambil foto dulu sebelum mencetak", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val dev = selectedBtDevice
            if (dev == null) {
                showPairedBluetoothDialog()
                return@setOnClickListener
            }
            printBitmapToThermalSafe(dev, strip)
        }
    }

    private fun updateCounters() {
        tvExpCounter.text = String.format(Locale.US, "%02d/%02d", capturedFrames.size.coerceAtMost(maxExp), maxExp)
        btnOpenStrip.text = "STRIP (${capturedFrames.size})"
    }

    private suspend fun suspendCapturePhoto(): Bitmap? = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        captureSinglePhoto { bmp ->
            if (cont.isActive) cont.resume(bmp) {}
        }
    }

    private fun captureSinglePhoto(onCaptured: (Bitmap) -> Unit) {
        val capture = imageCapture ?: return
        val tempFile = createTempFile("shot_", ".jpg", cacheDir)
        val outputOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()

        flashOverlay.alpha = 0.85f
        flashOverlay.animate().alpha(0f).setDuration(140).start()

        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    val raw = BitmapFactory.decodeFile(tempFile.absolutePath)
                    tempFile.delete()
                    if (raw != null) {
                        val processed = applySelectedFilter(raw)
                        onCaptured(processed)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    tvStatusBanner.text = "Gagal jepret: ${exception.message}"
                }
            }
        )
    }

    private fun applySelectedFilter(src: Bitmap): Bitmap {
        val scaled = Bitmap.createScaledBitmap(src, 640, 480, true)
        val out = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        when (filterMode) {
            "LINE" -> {
                val gray = toGrayscaleArray(scaled)
                val w = scaled.width
                val h = scaled.height
                val pixels = IntArray(w * h)
                for (y in 1 until h - 1) {
                    for (x in 1 until w - 1) {
                        val tl = gray[(y - 1) * w + (x - 1)]
                        val tc = gray[(y - 1) * w + x]
                        val tr = gray[(y - 1) * w + (x + 1)]
                        val ml = gray[y * w + (x - 1)]
                        val mr = gray[y * w + (x + 1)]
                        val bl = gray[(y + 1) * w + (x - 1)]
                        val bc = gray[(y + 1) * w + x]
                        val br = gray[(y + 1) * w + (x + 1)]

                        val gx = -tl - 2f * ml - bl + tr + 2f * mr + br
                        val gy = -tl - 2f * tc - tr + bl + 2f * bc + br
                        val edge = kotlin.math.hypot(gx.toDouble(), gy.toDouble()).toFloat()

                        val baseTone = (gray[y * w + x] * 0.45f + 140f).coerceIn(0f, 255f)
                        val isLine = edge > 95f
                        val v = if (isLine) 0 else baseTone.toInt()
                        pixels[y * w + x] = Color.rgb(v, v, v)
                    }
                }
                out.setPixels(pixels, 0, w, 0, 0, w, h)
            }
            "HIGHKEY" -> {
                val cm = ColorMatrix().apply {
                    setSaturation(0f)
                }
                val bright = ColorMatrix(
                    floatArrayOf(
                        1.25f, 0f, 0f, 0f, 45f,
                        0f, 1.25f, 0f, 0f, 45f,
                        0f, 0f, 1.25f, 0f, 45f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                cm.postConcat(bright)
                paint.colorFilter = ColorMatrixColorFilter(cm)
                canvas.drawBitmap(scaled, 0f, 0f, paint)
            }
            "WARM" -> {
                val cm = ColorMatrix(
                    floatArrayOf(
                        1.12f, 0f, 0f, 0f, 12f,
                        0f, 1.04f, 0f, 0f, 4f,
                        0f, 0f, 0.90f, 0f, -6f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                paint.colorFilter = ColorMatrixColorFilter(cm)
                canvas.drawBitmap(scaled, 0f, 0f, paint)
            }
            else -> {
                canvas.drawBitmap(scaled, 0f, 0f, paint)
            }
        }
        return out
    }

    private fun toGrayscaleArray(bmp: Bitmap): FloatArray {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val gray = FloatArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            gray[i] = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
        }
        return gray
    }

    private fun rebuildBoothStrip() {
        val width = 384
        val slots = 3
        val pad = 18
        val gap = 10
        val headerH = 36
        val footerH = 42
        val cellW = width - pad * 2
        val cellH = 220
        val totalH = headerH + slots * cellH + (slots - 1) * gap + footerH

        val strip = Bitmap.createBitmap(width, totalH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(strip)
        canvas.drawColor(Color.WHITE)

        val borderPaint = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 2f
            pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f)
        }
        canvas.drawRect(5f, 5f, (width - 5).toFloat(), (totalH - 5).toFloat(), borderPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 15f
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("★ FUJI35 LITE BOOTH ★", width / 2f, 25f, textPaint)

        val recent = capturedFrames.takeLast(slots)
        for (i in 0 until slots) {
            val left = pad
            val top = headerH + i * (cellH + gap)
            val rect = Rect(left, top, left + cellW, top + cellH)
            if (i < recent.size) {
                canvas.drawBitmap(recent[i], null, rect, null)
                val boxPaint = Paint().apply {
                    color = Color.BLACK
                    style = Paint.Style.STROKE
                    strokeWidth = 2f
                }
                canvas.drawRect(rect, boxPaint)
            } else {
                canvas.drawRect(rect, borderPaint)
                canvas.drawText("SLOT ${i + 1}", rect.exactCenterX(), rect.exactCenterY(), textPaint)
            }
        }

        val dateStr = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date())
        canvas.drawText("FUJI35 NATIVE • $dateStr", width / 2f, (totalH - 14).toFloat(), textPaint)

        lastStripBitmap = strip
        ivStripPreview.setImageBitmap(strip)
    }

    private fun saveStripToGallery(bmp: Bitmap) {
        val filename = "FujiBooth_${System.currentTimeMillis()}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/FujiRetroBooth")
            }
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
        contentResolver.openOutputStream(uri)?.use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    private fun showPairedBluetoothDialog() {
        val manager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
        val adapter: BluetoothAdapter? = manager.adapter
        if (adapter == null || !adapter.isEnabled) {
            Toast.makeText(this, "Aktifkan Bluetooth di HP terlebih dahulu", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            ensureCameraAndBtPermissions()
            return
        }

        val paired = adapter.bondedDevices?.toList().orEmpty()
        if (paired.isEmpty()) {
            Toast.makeText(this, "Pair printer thermal di Pengaturan Bluetooth HP dulu", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = paired.map { "${it.name ?: "Printer"} (${it.address})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Pilih Printer Thermal Bluetooth")
            .setItems(labels) { _, which ->
                selectedBtDevice = paired[which]
                tvBtInfo.text = "BT: ${paired[which].name ?: paired[which].address}"
            }
            .show()
    }

    private fun printBitmapToThermalSafe(device: BluetoothDevice, bmp: Bitmap) {
        lifecycleScope.launch(Dispatchers.IO) {
            var socket: BluetoothSocket? = null
            try {
                withContext(Dispatchers.Main) { tvBtInfo.text = "Menghubungkan ke printer..." }
                socket = device.createRfcommSocketToServiceRecord(sppUuid)
                socket.connect()
                val out: OutputStream = socket.outputStream

                // ESC @ (reset) + ESC 7 (heat time/interval ringan agar tidak macet)
                out.write(byteArrayOf(0x1B, 0x40, 0x1B, 0x37, 0x07, 0x50, 0x02))
                out.flush()

                val w = 384
                val scaled = Bitmap.createScaledBitmap(bmp, w, bmp.height, true)
                val h = scaled.height
                val bytesPerRow = (w + 7) / 8
                val px = IntArray(w * h)
                scaled.getPixels(px, 0, w, 0, 0, w, h)

                val bandHeight = 24
                var y = 0
                while (y < h) {
                    val bh = minOf(bandHeight, h - y)
                    val baos = ByteArrayOutputStream()
                    // GS v 0 m xL xH yL yH
                    baos.write(
                        byteArrayOf(
                            0x1D, 0x76, 0x30, 0x00,
                            (bytesPerRow and 0xFF).toByte(),
                            ((bytesPerRow shr 8) and 0xFF).toByte(),
                            (bh and 0xFF).toByte(),
                            ((bh shr 8) and 0xFF).toByte()
                        )
                    )
                    for (row in y until (y + bh)) {
                        for (bx in 0 until bytesPerRow) {
                            var bVal = 0
                            for (bit in 0 until 8) {
                                val x = bx * 8 + bit
                                if (x < w) {
                                    val c = px[row * w + x]
                                    val lum = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)
                                    if (lum < 128.0) {
                                        bVal = bVal or (0x80 ushr bit)
                                    }
                                }
                            }
                            baos.write(bVal)
                        }
                    }
                    out.write(baos.toByteArray())
                    out.flush()
                    delay(140)
                    y += bh
                }

                // Feed kertas 4 baris
                out.write(byteArrayOf(0x1B, 0x64, 0x04))
                out.flush()

                withContext(Dispatchers.Main) {
                    tvBtInfo.text = "Selesai cetak ke ${device.name ?: "Printer"}"
                    Toast.makeText(this@MainActivity, "Berhasil dicetak!", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    tvBtInfo.text = "Gagal cetak: ${e.message}"
                    Toast.makeText(this@MainActivity, "Error BT: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                try { socket?.close() } catch (_: Exception) {}
            }
        }
    }
}
