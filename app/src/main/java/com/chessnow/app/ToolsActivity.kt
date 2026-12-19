package com.chessnow.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.chessnow.app.databinding.ActivityToolsBinding

class ToolsActivity : AppCompatActivity(), ChessBoardView.Listener {

    private lateinit var binding: ActivityToolsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityToolsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        overridePendingTransition(R.anim.fade_slide_in, R.anim.fade_out)

        binding.boardView.listener = this
        binding.boardView.applyTheme(AppPrefs.boardTheme(this))
        syncFenField()
        refreshPrefsSummary()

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

        // Reuse clock buttons as settings shortcuts
        binding.btnClockStart.setOnClickListener { pickTheme() }
        binding.btnClockReset.setOnClickListener {
            val on = !AppPrefs.soundEnabled(this)
            AppPrefs.setSoundEnabled(this, on)
            Toast.makeText(this, if (on) "Sound ON" else "Sound OFF", Toast.LENGTH_SHORT).show()
            refreshPrefsSummary()
        }
        binding.btnClockSwitch.setOnClickListener {
            val on = !AppPrefs.hapticEnabled(this)
            AppPrefs.setHapticEnabled(this, on)
            Toast.makeText(this, if (on) "Haptic ON" else "Haptic OFF", Toast.LENGTH_SHORT).show()
            refreshPrefsSummary()
        }
        binding.tvClock.setOnClickListener { showHistory() }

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
    }

    private fun refreshPrefsSummary() {
        val theme = AppPrefs.boardTheme(this).label
        val sound = if (AppPrefs.soundEnabled(this)) "on" else "off"
        val haptic = if (AppPrefs.hapticEnabled(this)) "on" else "off"
        val games = GameHistory.list(this).size
        binding.tvClock.text = "Theme: $theme · Sound $sound · Haptic $haptic · $games saved\n(tap for history)"
        binding.btnClockStart.text = "Theme"
        binding.btnClockReset.text = "Sound"
        binding.btnClockSwitch.text = "Haptic"
    }

    private fun pickTheme() {
        val themes = AppPrefs.BoardTheme.values()
        AlertDialog.Builder(this)
            .setTitle("Board theme")
            .setItems(themes.map { it.label }.toTypedArray()) { _, which ->
                val t = themes[which]
                AppPrefs.setBoardTheme(this, t)
                binding.boardView.applyTheme(t)
                refreshPrefsSummary()
            }
            .show()
    }

    private fun showHistory() {
        val games = GameHistory.list(this)
        if (games.isEmpty()) {
            Toast.makeText(this, "No saved games yet", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = games.map {
            val d = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                .format(java.util.Date(it.timestamp))
            "$d · ${it.title} · ${it.result}"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Game history")
            .setItems(labels) { _, which ->
                val g = games[which]
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("pgn", g.pgn))
                Toast.makeText(this, "PGN copied: ${g.title}", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Clear all") { _, _ ->
                games.forEach { GameHistory.delete(this, it.id) }
                refreshPrefsSummary()
            }
            .show()
    }

    private fun syncFenField() {
        binding.etFen.setText(binding.boardView.getFen())
    }

    override fun onPositionChanged(fen: String, lastSan: String?) {
        binding.etFen.setText(fen)
    }

    override fun onSelectionChanged() {}
}
