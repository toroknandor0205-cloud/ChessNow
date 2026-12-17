package com.chessnow.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.chessnow.app.databinding.ActivityToolsBinding

class ToolsActivity : AppCompatActivity(), ChessBoardView.Listener {

    private lateinit var binding: ActivityToolsBinding
    private val handler = Handler(Looper.getMainLooper())
    private var whiteMs = 5 * 60_000L
    private var blackMs = 5 * 60_000L
    private var whiteTurn = true
    private var running = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (whiteTurn) {
                whiteMs = (whiteMs - 100).coerceAtLeast(0)
            } else {
                blackMs = (blackMs - 100).coerceAtLeast(0)
            }
            updateClock()
            if (whiteMs == 0L || blackMs == 0L) {
                running = false
                Toast.makeText(this@ToolsActivity, "Flag!", Toast.LENGTH_SHORT).show()
            } else {
                handler.postDelayed(this, 100)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityToolsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        overridePendingTransition(R.anim.fade_slide_in, R.anim.fade_out)

        binding.boardView.listener = this
        syncFenField()

        binding.btnBack.setOnClickListener {
            finish()
            overridePendingTransition(R.anim.fade_in, R.anim.fade_slide_out)
        }
        binding.btnApplyFen.setOnClickListener {
            val fen = binding.etFen.text?.toString().orEmpty().trim()
            if (fen.isBlank()) return@setOnClickListener
            try {
                binding.boardView.setFen(fen)
                syncFenField()
                Toast.makeText(this, "FEN applied", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(this, "Invalid FEN", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnCopyFen.setOnClickListener {
            val fen = binding.boardView.getFen()
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("fen", fen))
            Toast.makeText(this, "FEN copied", Toast.LENGTH_SHORT).show()
        }
        binding.btnStart.setOnClickListener {
            binding.boardView.resetStart()
            syncFenField()
        }
        binding.btnFlip.setOnClickListener { binding.boardView.flipBoard() }
        binding.btnSide.setOnClickListener {
            binding.boardView.flipSideToMove()
            syncFenField()
        }

        binding.btnClockStart.setOnClickListener {
            running = !running
            if (running) handler.post(tick)
        }
        binding.btnClockReset.setOnClickListener {
            running = false
            whiteMs = 5 * 60_000L
            blackMs = 5 * 60_000L
            whiteTurn = true
            updateClock()
        }
        binding.btnClockSwitch.setOnClickListener {
            whiteTurn = !whiteTurn
            updateClock()
        }

        binding.btnOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } else {
                startService(Intent(this, OverlayService::class.java))
                Toast.makeText(this, "Overlay started", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnStopOverlay.setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
            Toast.makeText(this, "Overlay stopped", Toast.LENGTH_SHORT).show()
        }

        updateClock()
    }

    private fun syncFenField() {
        binding.etFen.setText(binding.boardView.getFen())
    }

    private fun updateClock() {
        fun fmt(ms: Long): String {
            val s = (ms / 1000).toInt()
            return "%02d:%02d".format(s / 60, s % 60)
        }
        val marker = if (whiteTurn) "●" else "○"
        binding.tvClock.text = "${fmt(whiteMs)} $marker ${fmt(blackMs)}"
    }

    override fun onPositionChanged(fen: String, lastSan: String?) {
        binding.etFen.setText(fen)
    }

    override fun onSelectionChanged() {}

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(tick)
        super.onDestroy()
    }
}
