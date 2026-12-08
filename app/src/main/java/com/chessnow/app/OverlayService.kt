package com.chessnow.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.chessnow.app.databinding.OverlayPanelBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

/**
 * Chess Reviewer replica UI:
 *   White to move
 *   Best: Pawn e2 → e4 (e2e4)
 *   Eval (White): +0.30
 *
 * Learn = lock START FEN once, then continuous auto analysis.
 * Panel is draggable. No arrows on the board.
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var bubbleView: View? = null
    private var panelView: View? = null
    private var panelBinding: OverlayPanelBinding? = null
    private var isPanelVisible = false

    private var currentFen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
    private var lastAnalyzedFen: String? = null
    private var flipped = false
    private var whiteToMove = true
    private var autoMode = false
    private var analyzing = false

    private val eloTiers = listOf(800, 1200, 1600, 2000, 2400)
    private var eloIndex = 4

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureReady = false

    private val serviceJob = Job()
    private val scope = CoroutineScope(Dispatchers.Main + serviceJob)
    private var autoJob: Job? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var bubbleX = 0
    private var bubbleY = 0

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
        ).toInt()

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        bubbleX = dp(16)
        bubbleY = dp(120)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            createNotificationChannel()
            startForeground(NOTIFICATION_ID, buildNotification())
        } catch (e: Exception) {
            e.printStackTrace()
        }

        if (intent?.action == ACTION_PROJECTION_RESULT) {
            val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            val data = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_RESULT_DATA)
            }
            if (code == Activity.RESULT_OK && data != null) {
                setupProjectionOnce(code, data)
                Toast.makeText(this, "Screen OK \u2014 put START position, tap Learn", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "Screen permission denied", Toast.LENGTH_SHORT).show()
            }
        }

        if (bubbleView == null) showBubble()
        return START_STICKY
    }

    private fun setupProjectionOnce(resultCode: Int, data: Intent) {
        teardownCapture()
        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null
        captureReady = false

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = try {
            mpm.getMediaProjection(resultCode, data)
        } catch (e: Exception) {
            Toast.makeText(this, "Permission expired \u2014 Learn again", Toast.LENGTH_LONG).show()
            return
        } ?: return

        mediaProjection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post {
                    stopAuto()
                    teardownCapture()
                    mediaProjection = null
                    captureReady = false
                }
            }
        }, mainHandler)

        val metrics = resources.displayMetrics
        captureWidth = metrics.widthPixels
        captureHeight = metrics.heightPixels
        val density = metrics.densityDpi

        imageReader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 3)
        virtualDisplay = try {
            mp.createVirtualDisplay(
                "ChessNowCapture",
                captureWidth, captureHeight, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader!!.surface, null, mainHandler
            )
        } catch (e: Exception) {
            Toast.makeText(this, "Capture failed to start", Toast.LENGTH_SHORT).show()
            teardownCapture()
            mediaProjection = null
            return
        }
        captureReady = true
    }

    private fun ensureProjectionOrRequest() {
        if (mediaProjection != null && captureReady) return
        val i = Intent(this, CapturePermissionActivity::class.java)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    }

    private fun captureScreen(): Bitmap? {
        if (!captureReady || imageReader == null || mediaProjection == null) return null
        var image: Image? = null
        try {
            var attempts = 0
            while (attempts < 8) {
                image?.close()
                image = imageReader!!.acquireLatestImage()
                if (image != null) break
                Thread.sleep(40)
                attempts++
            }
            if (image == null) return null

            val plane = image.planes[0]
            val buffer: ByteBuffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * captureWidth
            val bitmap = Bitmap.createBitmap(
                captureWidth + rowPadding / pixelStride,
                captureHeight,
                Bitmap.Config.ARGB_8888
            )
            buffer.rewind()
            bitmap.copyPixelsFromBuffer(buffer)
            return Bitmap.createBitmap(bitmap, 0, 0, captureWidth, captureHeight)
        } catch (e: Exception) {
            e.printStackTrace()
            return null
        } finally {
            image?.close()
        }
    }

    private fun isMostlyBlack(bmp: Bitmap): Boolean {
        val stepX = (bmp.width / 12).coerceAtLeast(1)
        val stepY = (bmp.height / 12).coerceAtLeast(1)
        var dark = 0
        var total = 0
        var y = bmp.height / 8
        while (y < bmp.height * 7 / 8) {
            var x = bmp.width / 8
            while (x < bmp.width * 7 / 8) {
                val c = bmp.getPixel(x, y)
                val lum = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)).toInt()
                if (lum < 18) dark++
                total++
                x += stepX
            }
            y += stepY
        }
        return total > 0 && dark.toFloat() / total > 0.85f
    }

    private fun teardownCapture() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        captureReady = false
    }

    private fun showBubble() {
        if (bubbleView != null) return
        try {
            val size = dp(56)
            val params = WindowManager.LayoutParams(
                size, size, overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = bubbleX
                y = bubbleY
            }

            val container = FrameLayout(this)
            val bubble = ImageView(this).apply {
                setImageResource(android.R.drawable.ic_menu_compass)
                setBackgroundResource(R.drawable.bubble_bg)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                setColorFilter(0xFFFFFFFF.toInt())
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            container.addView(bubble, FrameLayout.LayoutParams(size, size))

            var ix = 0; var iy = 0; var itx = 0f; var ity = 0f; var moved = false
            container.setOnTouchListener { _, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        ix = params.x; iy = params.y
                        itx = e.rawX; ity = e.rawY
                        moved = false; true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (e.rawX - itx).toInt()
                        val dy = (e.rawY - ity).toInt()
                        if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) moved = true
                        params.x = ix + dx; params.y = iy + dy
                        bubbleX = params.x; bubbleY = params.y
                        try { windowManager.updateViewLayout(bubbleView, params) } catch (_: Exception) {}
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) togglePanel()
                        true
                    }
                    else -> false
                }
            }

            bubbleView = container
            windowManager.addView(container, params)
        } catch (e: Exception) {
            Toast.makeText(this, "Overlay error: ${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
        }
    }

    private fun togglePanel() {
        if (isPanelVisible) hidePanel() else showPanel()
    }

    private fun showPanel() {
        if (panelView != null) return
        try {
            panelBinding = OverlayPanelBinding.inflate(LayoutInflater.from(this))
            val root = panelBinding!!.root
            panelView = root

            panelBinding!!.btnAnalyze.setOnClickListener { onLearn() }
            panelBinding!!.btnFlip.setOnClickListener {
                flipped = !flipped
                BoardVision.resetLearn()
                Toast.makeText(
                    this,
                    if (flipped) "Flip ON \u2014 Learn again on START" else "Flip OFF \u2014 Learn again on START",
                    Toast.LENGTH_SHORT
                ).show()
                stopAuto()
                panelBinding!!.tvHint.text = "START position \u2192 Learn"
            }
            panelBinding!!.btnTurn.setOnClickListener {
                whiteToMove = !whiteToMove
                currentFen = updateFenSide(currentFen, whiteToMove)
                panelBinding!!.tvHint.text = if (whiteToMove) "White to move" else "Black to move"
                if (autoMode) runOneAnalysis()
            }
            panelBinding!!.btnElo.setOnClickListener {
                eloIndex = (eloIndex + 1) % eloTiers.size
                Toast.makeText(this, "Elo ~${eloTiers[eloIndex]}", Toast.LENGTH_SHORT).show()
                if (autoMode) runOneAnalysis()
            }
            panelBinding!!.btnSave.setOnClickListener { saveDebugScreenshot() }
            panelBinding!!.btnStop.setOnClickListener { hidePanel() }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = dp(8)
            }

            // Drag entire panel like Chess Reviewer
            var pIx = 0; var pIy = 0; var pItx = 0f; var pIty = 0f; var pMoved = false
            root.setOnTouchListener { _, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        pIx = params.x; pIy = params.y
                        pItx = e.rawX; pIty = e.rawY
                        pMoved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (e.rawX - pItx).toInt()
                        val dy = (e.rawY - pIty).toInt()
                        if (kotlin.math.abs(dx) > 6 || kotlin.math.abs(dy) > 6) pMoved = true
                        params.x = pIx + dx
                        params.y = pIy + dy
                        try { windowManager.updateViewLayout(root, params) } catch (_: Exception) {}
                        true
                    }
                    MotionEvent.ACTION_UP -> true
                    else -> false
                }
            }

            windowManager.addView(root, params)
            isPanelVisible = true
            panelBinding!!.tvHint.text =
                if (BoardVision.isLearned()) {
                    if (whiteToMove) "White to move" else "Black to move"
                } else {
                    "START position \u2192 Learn (once)"
                }
            panelBinding!!.tvResult.text = "Best: \u2014"
            panelBinding!!.tvEval.text = "Eval: \u2014"
        } catch (e: Exception) {
            Toast.makeText(this, "Panel error: ${e.message}", Toast.LENGTH_LONG).show()
            e.printStackTrace()
        }
    }

    private fun hidePanel() {
        panelView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        panelView = null
        panelBinding = null
        isPanelVisible = false
    }

    private fun onLearn() {
        if (mediaProjection == null || !captureReady) {
            panelBinding?.tvHint?.text = "Need screen permission\u2026"
            ensureProjectionOrRequest()
            return
        }
        panelBinding?.tvHint?.text = "Learning piece set\u2026"
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { captureScreen() }
            if (bmp == null) {
                panelBinding?.tvHint?.text = "Capture error \u2014 try again"
                ensureProjectionOrRequest()
                return@launch
            }
            if (isMostlyBlack(bmp)) {
                panelBinding?.tvHint?.text = "Black screen (rated)"
                panelBinding?.tvEval?.text = "Install Shizuku for rated games"
                return@launch
            }
            // Always lock START FEN \u2014 Learn never fails on board detect
            withContext(Dispatchers.Default) {
                BoardVision.learnFromStart(bmp, flipped)
            }
            Toast.makeText(this@OverlayService, "Piece set learned", Toast.LENGTH_SHORT).show()
            autoMode = true
            panelBinding?.tvHint?.text = "Thinking\u2026"
            runOneAnalysis()
            startAutoLoop()
        }
    }

    private fun startAutoLoop() {
        autoJob?.cancel()
        autoJob = scope.launch {
            while (isActive && autoMode) {
                delay(1200)
                if (!analyzing && autoMode) runOneAnalysis()
            }
        }
    }

    private fun stopAuto() {
        autoMode = false
        autoJob?.cancel()
        autoJob = null
    }

    private fun runOneAnalysis() {
        if (analyzing) return
        if (mediaProjection == null || !captureReady) return
        if (!BoardVision.isLearned()) {
            panelBinding?.tvHint?.text = "START position \u2192 Learn first"
            return
        }
        analyzing = true

        scope.launch {
            try {
                val bmp = withContext(Dispatchers.IO) { captureScreen() }
                if (bmp == null) {
                    panelBinding?.tvHint?.text = "Capture error \u2014 Learn again"
                    stopAuto()
                    teardownCapture()
                    try { mediaProjection?.stop() } catch (_: Exception) {}
                    mediaProjection = null
                    ensureProjectionOrRequest()
                    return@launch
                }

                if (isMostlyBlack(bmp)) {
                    panelBinding?.tvHint?.text = "Black screen (rated / FLAG_SECURE)"
                    panelBinding?.tvResult?.text = "Best: \u2014"
                    panelBinding?.tvEval?.text =
                        "Rated games block capture. Use Shizuku or unrated."
                    return@launch
                }

                val vision = withContext(Dispatchers.Default) {
                    BoardVision.analyzeScreenshot(bmp, flipped)
                }
                if (vision == null) {
                    panelBinding?.tvHint?.text = "Board not found"
                    return@launch
                }

                val fen = updateFenSide(vision.fen, whiteToMove)
                currentFen = fen

                if (fen == lastAnalyzedFen && panelBinding?.tvResult?.text?.startsWith("Best:") == true
                    && panelBinding?.tvResult?.text != "Best: \u2014"
                ) {
                    panelBinding?.tvHint?.text =
                        if (whiteToMove) "White to move" else "Black to move"
                    return@launch
                }
                lastAnalyzedFen = fen

                val result = withContext(Dispatchers.Default) {
                    ChessEngine.analyze(fen)
                }

                val suggestions = applyEloFilter(result.suggestions)
                val best = suggestions.firstOrNull()
                val bestText = if (best != null) {
                    "Best: ${ChessEngine.formatBest(best)}"
                } else {
                    "Best: \u2014"
                }

                panelBinding?.tvHint?.text =
                    if (whiteToMove) "White to move" else "Black to move"
                panelBinding?.tvResult?.text = bestText
                panelBinding?.tvEval?.text = result.evalText
            } catch (e: Exception) {
                panelBinding?.tvHint?.text = "Error: ${e.message?.take(40)}"
            } finally {
                analyzing = false
            }
        }
    }

    private fun applyEloFilter(list: List<ChessEngine.MoveSuggestion>): List<ChessEngine.MoveSuggestion> {
        if (list.isEmpty()) return list
        val elo = eloTiers[eloIndex]
        return when {
            elo >= 2400 -> list
            elo >= 2000 -> list.take(2)
            else -> list.take(1)
        }
    }

    private fun saveDebugScreenshot() {
        if (mediaProjection == null || !captureReady) {
            Toast.makeText(this, "No capture", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { captureScreen() }
            if (bmp == null) {
                Toast.makeText(this@OverlayService, "Capture failed", Toast.LENGTH_SHORT).show()
                return@launch
            }
            withContext(Dispatchers.IO) {
                try {
                    val name = "ChessNow_${System.currentTimeMillis()}.png"
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        if (Build.VERSION.SDK_INT >= 29) {
                            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ChessNow")
                        }
                    }
                    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
            Toast.makeText(this@OverlayService, "Saved: Pictures/ChessNow", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateFenSide(fen: String, white: Boolean): String {
        val parts = fen.trim().split("\\s+".toRegex()).toMutableList()
        if (parts.size >= 2) {
            parts[1] = if (white) "w" else "b"
            return parts.joinToString(" ")
        }
        return fen
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pending)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAuto()
        hidePanel()
        bubbleView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        bubbleView = null
        teardownCapture()
        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null
        BoardVision.resetLearn()
        serviceJob.cancel()
    }

    companion object {
        const val ACTION_PROJECTION_RESULT = "com.chessnow.app.PROJECTION_RESULT"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_RESULT_DATA = "resultData"
        private const val CHANNEL_ID = "chessnow_overlay"
        private const val NOTIFICATION_ID = 1001
    }
}
