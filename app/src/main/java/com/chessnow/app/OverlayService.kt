package com.chessnow.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var bubbleView: View? = null
    private var panelView: View? = null
    private var panelBinding: OverlayPanelBinding? = null
    private var arrowView: ArrowOverlayView? = null
    private var isPanelVisible = false

    private var currentFen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
    private var flipped = false
    private var whiteToMove = true
    private var lastBoardRect: Rect? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureReady = false

    private val serviceJob = Job()
    private val scope = CoroutineScope(Dispatchers.Main + serviceJob)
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
                // Only call getMediaProjection ONCE with this resultData
                setupProjectionOnce(code, data)
                Toast.makeText(this, "Képernyő OK – nyomj Learn-t", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Képernyő engedély elutasítva", Toast.LENGTH_SHORT).show()
            }
        }

        if (bubbleView == null) showBubble()
        return START_STICKY
    }

    private fun setupProjectionOnce(resultCode: Int, data: Intent) {
        // Tear down any previous session fully
        teardownCapture()
        try {
            mediaProjection?.stop()
        } catch (_: Exception) {}
        mediaProjection = null
        captureReady = false

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = try {
            mpm.getMediaProjection(resultCode, data)
        } catch (e: Exception) {
            Toast.makeText(this, "Engedély lejárt – kérd újra Learn-nel", Toast.LENGTH_LONG).show()
            return
        } ?: return

        mediaProjection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post {
                    teardownCapture()
                    mediaProjection = null
                    captureReady = false
                }
            }
        }, mainHandler)

        // Create VirtualDisplay exactly once for this projection instance
        val metrics = resources.displayMetrics
        captureWidth = metrics.widthPixels
        captureHeight = metrics.heightPixels
        val density = metrics.densityDpi

        imageReader = ImageReader.newInstance(
            captureWidth, captureHeight, PixelFormat.RGBA_8888, 3
        )

        virtualDisplay = try {
            mp.createVirtualDisplay(
                "ChessNowCapture",
                captureWidth,
                captureHeight,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader!!.surface,
                null,
                mainHandler
            )
        } catch (e: Exception) {
            Toast.makeText(this, "Rögzítés indítása sikertelen", Toast.LENGTH_SHORT).show()
            teardownCapture()
            mediaProjection = null
            return
        }

        captureReady = true
    }

    private fun ensureProjectionOrRequest() {
        if (mediaProjection != null && captureReady) return
        // Need a fresh permission dialog – never reuse old resultData
        val i = Intent(this, CapturePermissionActivity::class.java)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    }

    /** Grab one frame from the already-running VirtualDisplay. */
    private fun captureScreen(): Bitmap? {
        if (!captureReady || imageReader == null || mediaProjection == null) return null

        // Drain older frames, keep the newest
        var image: Image? = null
        try {
            // Give the display a moment to produce a frame if needed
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
            Toast.makeText(this, "Overlay hiba: ${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
        }
    }

    private fun ensureArrowOverlay() {
        if (arrowView != null) return
        val v = ArrowOverlayView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        windowManager.addView(v, params)
        arrowView = v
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

            panelBinding!!.btnAnalyze.text = "Learn"
            panelBinding!!.btnAnalyze.setOnClickListener { learnFromScreen() }
            panelBinding!!.btnPaste.setOnClickListener { pasteFenFromClipboard() }
            panelBinding!!.btnFlip.setOnClickListener {
                flipped = !flipped
                arrowView?.flipped = flipped
                arrowView?.invalidate()
                panelBinding!!.tvHint.text =
                    if (flipped) "Flip: ON (fekete alul)" else "Flip: OFF (fehér alul)"
            }
            panelBinding!!.btnTurn.setOnClickListener {
                whiteToMove = !whiteToMove
                currentFen = updateFenSide(currentFen, whiteToMove)
                panelBinding!!.tvHint.text =
                    if (whiteToMove) "White to move" else "Black to move"
            }
            panelBinding!!.btnStop.setOnClickListener { hidePanel() }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(24)
            }

            windowManager.addView(root, params)
            isPanelVisible = true
            panelBinding!!.tvHint.text = "Nyisd a chess.com-ot, majd Learn."
        } catch (e: Exception) {
            Toast.makeText(this, "Panel hiba: ${e.message}", Toast.LENGTH_LONG).show()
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

    private fun learnFromScreen() {
        if (mediaProjection == null || !captureReady) {
            panelBinding?.tvHint?.text = "Képernyő engedély kell…"
            panelBinding?.tvResult?.text = ""
            panelBinding?.tvEval?.text = ""
            ensureProjectionOrRequest()
            return
        }

        panelBinding?.tvResult?.text = "Elemzés…"
        panelBinding?.tvEval?.text = ""
        panelBinding?.tvHint?.text = "Képernyő olvasása…"

        scope.launch {
            try {
                // Brief delay so UI settles (menu still visible is ok)
                delay(80)
                val bmp = withContext(Dispatchers.IO) { captureScreen() }
                if (bmp == null) {
                    panelBinding?.tvResult?.text = ""
                    panelBinding?.tvEval?.text = ""
                    panelBinding?.tvHint?.text = "Nem sikerült a kép – nyomj Learn-t újra"
                    // Projection may have died – ask for a fresh one
                    teardownCapture()
                    try { mediaProjection?.stop() } catch (_: Exception) {}
                    mediaProjection = null
                    captureReady = false
                    ensureProjectionOrRequest()
                    return@launch
                }

                val vision = withContext(Dispatchers.Default) {
                    BoardVision.analyzeScreenshot(bmp, flipped)
                }
                if (vision == null) {
                    panelBinding?.tvResult?.text = ""
                    panelBinding?.tvEval?.text = ""
                    panelBinding?.tvHint?.text = "Tábla nem látszik – tedd középre"
                    return@launch
                }

                lastBoardRect = vision.board.bounds
                var fen = vision.fen
                fen = updateFenSide(fen, whiteToMove)
                currentFen = fen

                val result = withContext(Dispatchers.Default) {
                    ChessEngine.analyze(fen)
                }

                panelBinding?.tvResult?.text = result.moveText
                panelBinding?.tvEval?.text = result.evalText
                panelBinding?.tvHint?.text = "Nyilak a táblán · Stop = menü elrejtése"

                ensureArrowOverlay()
                arrowView?.boardRect = vision.board.bounds
                arrowView?.flipped = flipped
                arrowView?.arrows = result.suggestions.map {
                    ArrowHint(it.from, it.to, it.percent, it.primary)
                }
            } catch (e: Exception) {
                // Never show raw Android MediaProjection stack traces
                val msg = e.message ?: ""
                val friendly = when {
                    msg.contains("resultData", ignoreCase = true) ||
                        msg.contains("MediaProjection", ignoreCase = true) ||
                        msg.contains("VirtualDisplay", ignoreCase = true) ||
                        msg.contains("timed out", ignoreCase = true) ->
                        "Engedély lejárt – nyomj Learn-t újra"
                    else -> "Próbáld újra Learn-nel"
                }
                panelBinding?.tvResult?.text = ""
                panelBinding?.tvEval?.text = ""
                panelBinding?.tvHint?.text = friendly
                e.printStackTrace()

                // Reset projection so next Learn requests a fresh permission
                teardownCapture()
                try { mediaProjection?.stop() } catch (_: Exception) {}
                mediaProjection = null
                captureReady = false
            }
        }
    }

    private fun pasteFenFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val clip = cm.primaryClip
        if (clip != null && clip.itemCount > 0) {
            val text = clip.getItemAt(0).coerceToText(this).toString().trim()
            if (text.contains("/")) {
                currentFen = text
                whiteToMove = !text.contains(" b ")
                panelBinding?.tvHint?.text = "FEN beillesztve ✓"
                scope.launch {
                    val result = withContext(Dispatchers.Default) { ChessEngine.analyze(currentFen) }
                    panelBinding?.tvResult?.text = result.moveText
                    panelBinding?.tvEval?.text = result.evalText
                    if (lastBoardRect != null) {
                        ensureArrowOverlay()
                        arrowView?.boardRect = lastBoardRect
                        arrowView?.flipped = flipped
                        arrowView?.arrows = result.suggestions.map {
                            ArrowHint(it.from, it.to, it.percent, it.primary)
                        }
                    }
                }
            } else {
                Toast.makeText(this, "A vágólapon nincs FEN", Toast.LENGTH_SHORT).show()
            }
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
        hidePanel()
        arrowView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        arrowView = null
        bubbleView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        bubbleView = null
        teardownCapture()
        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null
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
