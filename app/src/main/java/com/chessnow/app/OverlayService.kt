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
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
                setupProjection(code, data)
                Toast.makeText(this, "Képernyő engedély OK – nyomj Learn-t", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Képernyő engedély elutasítva", Toast.LENGTH_SHORT).show()
            }
        }

        if (bubbleView == null) showBubble()
        return START_STICKY
    }

    private fun setupProjection(resultCode: Int, data: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection?.stop()
        mediaProjection = mpm.getMediaProjection(resultCode, data)
        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                teardownCapture()
            }
        }, mainHandler)
    }

    private fun ensureProjectionOrRequest() {
        if (mediaProjection != null) return
        val i = Intent(this, CapturePermissionActivity::class.java)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    }

    private fun captureScreen(): Bitmap? {
        val mp = mediaProjection ?: return null
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

        imageReader?.close()
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        virtualDisplay?.release()
        virtualDisplay = mp.createVirtualDisplay(
            "ChessNowCapture",
            width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface, null, mainHandler
        )

        // Wait briefly for a frame
        Thread.sleep(120)
        val image = imageReader?.acquireLatestImage() ?: return null
        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * width
            val bitmap = Bitmap.createBitmap(
                width + rowPadding / pixelStride,
                height,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)
            return Bitmap.createBitmap(bitmap, 0, 0, width, height)
        } finally {
            image.close()
        }
    }

    private fun teardownCapture() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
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

            // Rename Analyze → Learn in UI text if needed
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
            panelBinding!!.btnStop.setOnClickListener {
                // Only hide menu; keep bubble + arrows
                hidePanel()
            }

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
            panelBinding!!.tvHint.text =
                "Nyisd a chess.com-ot (START állás), majd Learn."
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
        if (mediaProjection == null) {
            panelBinding?.tvHint?.text = "Képernyő engedély kell…"
            ensureProjectionOrRequest()
            return
        }

        panelBinding?.tvResult?.text = "Képernyő elemzése…"
        panelBinding?.tvEval?.text = ""

        scope.launch {
            try {
                val bmp = withContext(Dispatchers.IO) { captureScreen() }
                if (bmp == null) {
                    panelBinding?.tvResult?.text = "Nem sikerült a kép"
                    panelBinding?.tvHint?.text = "Add meg újra a képernyő engedélyt (Learn)"
                    mediaProjection = null
                    ensureProjectionOrRequest()
                    return@launch
                }

                val vision = withContext(Dispatchers.Default) {
                    BoardVision.analyzeScreenshot(bmp, flipped)
                }
                if (vision == null) {
                    panelBinding?.tvResult?.text = "Tábla nem található"
                    panelBinding?.tvHint?.text = "Tedd középre a sakktáblát, majd Learn"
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
                panelBinding?.tvResult?.text = "Hiba"
                panelBinding?.tvEval?.text = e.message
                e.printStackTrace()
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
                panelBinding?.tvHint?.text = "FEN beillesztve ✓ – Analyze/Learn"
                // still run engine + arrows if we have a board rect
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
        mediaProjection?.stop()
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
