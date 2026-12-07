package com.chessnow.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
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
    private var isPanelVisible = false

    private var currentFen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
    private var flipped = false
    private var whiteToMove = true

    private val serviceJob = Job()
    private val scope = CoroutineScope(Dispatchers.Main + serviceJob)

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
        if (bubbleView == null) showBubble()
        return START_STICKY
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

    private fun togglePanel() {
        if (isPanelVisible) hidePanel() else showPanel()
    }

    private fun showPanel() {
        if (panelView != null) return
        try {
            // Keep bubble visible – user can still drag it
            panelBinding = OverlayPanelBinding.inflate(LayoutInflater.from(this))
            val root = panelBinding!!.root
            panelView = root

            panelBinding!!.btnAnalyze.setOnClickListener { analyzeCurrent() }
            panelBinding!!.btnPaste.setOnClickListener { pasteFenFromClipboard() }
            panelBinding!!.btnFlip.setOnClickListener {
                flipped = !flipped
                panelBinding!!.tvHint.text =
                    if (flipped) "Flip: ON (fekete alul)" else "Flip: OFF (fehér alul)"
            }
            panelBinding!!.btnTurn.setOnClickListener {
                whiteToMove = !whiteToMove
                currentFen = updateFenSide(currentFen, whiteToMove)
                panelBinding!!.tvHint.text =
                    if (whiteToMove) "White to move" else "Black to move"
            }
            // Stop = only hide the menu bar, keep floating bubble
            panelBinding!!.btnStop.setOnClickListener {
                hidePanel()
            }

            // FLAG_NOT_TOUCH_MODAL = touches OUTSIDE the bar go to chess.com / other apps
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
        // Bubble stays – do not stopSelf()
    }

    private fun pasteFenFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip
        if (clip != null && clip.itemCount > 0) {
            val text = clip.getItemAt(0).coerceToText(this).toString().trim()
            if (text.contains("/")) {
                currentFen = text
                whiteToMove = !text.contains(" b ")
                panelBinding?.tvHint?.text = "FEN beillesztve ✓"
                Toast.makeText(this, "FEN beillesztve", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "A vágólapon nincs FEN", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(this, "Üres a vágólap", Toast.LENGTH_SHORT).show()
        }
    }

    private fun analyzeCurrent() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip
        if (clip != null && clip.itemCount > 0) {
            val text = clip.getItemAt(0).coerceToText(this).toString().trim()
            if (text.contains("/") && text.length > 15) {
                currentFen = text
            }
        }

        panelBinding?.tvResult?.text = "Elemzés…"
        panelBinding?.tvEval?.text = ""

        val fen = currentFen
        scope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    ChessEngine.analyze(fen)
                }
                panelBinding?.tvResult?.text = result.moveText
                panelBinding?.tvEval?.text = result.evalText
                panelBinding?.tvHint?.text = "Te: legjobb lépés felül · ellenfél esélyek alább"
            } catch (e: Exception) {
                panelBinding?.tvResult?.text = "Hiba"
                panelBinding?.tvEval?.text = e.message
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
        bubbleView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        bubbleView = null
        serviceJob.cancel()
    }

    companion object {
        private const val CHANNEL_ID = "chessnow_overlay"
        private const val NOTIFICATION_ID = 1001
    }
}
