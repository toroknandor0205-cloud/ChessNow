package com.chessnow.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.chessnow.app.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var eloTarget = 2000

    companion object {
        private const val START_FEN =
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

        private val WHITE_GLYPH = mapOf(
            'K' to '♔', 'Q' to '♕', 'R' to '♖', 'B' to '♗', 'N' to '♘', 'P' to '♙'
        )
        private val BLACK_GLYPH = mapOf(
            'k' to '♚', 'q' to '♛', 'r' to '♜', 'b' to '♝', 'n' to '♞', 'p' to '♟'
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ShizukuCapture.init(this)

        binding.etFen.setText(START_FEN)
        renderBoard(START_FEN)
        updateSideLabel(START_FEN)

        binding.seekElo.max = 240
        binding.seekElo.progress = ((eloTarget - 600) / 10).coerceIn(0, 240)
        binding.tvElo.text = eloTarget.toString()
        binding.seekElo.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                eloTarget = 600 + progress * 10
                binding.tvElo.text = eloTarget.toString()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.btnStartPos.setOnClickListener {
            binding.etFen.setText(START_FEN)
            renderBoard(START_FEN)
            updateSideLabel(START_FEN)
            clearResults()
        }

        binding.btnPaste.setOnClickListener { pasteFen() }

        binding.btnFlipSide.setOnClickListener {
            val fen = currentFen()
            val flipped = flipSide(fen)
            binding.etFen.setText(flipped)
            renderBoard(flipped)
            updateSideLabel(flipped)
        }

        binding.btnAnalyze.setOnClickListener { runAnalyze() }

        binding.btnStartOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
                Toast.makeText(this, "Allow overlay, then try again", Toast.LENGTH_LONG).show()
            } else {
                startService(Intent(this, OverlayService::class.java))
                Toast.makeText(this, "Floating panel started", Toast.LENGTH_SHORT).show()
            }
        }

        // Warm up Stockfish in background
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                StockfishEngine.ensureStarted(this@MainActivity)
            } catch (_: Exception) {
            }
        }
    }

    private fun currentFen(): String =
        binding.etFen.text?.toString()?.trim().orEmpty().ifBlank { START_FEN }

    private fun pasteFen() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        if (text.isBlank()) {
            Toast.makeText(this, "Clipboard empty", Toast.LENGTH_SHORT).show()
            return
        }
        // Accept pure FEN or first line that looks like FEN
        val fen = extractFen(text) ?: text.lines().firstOrNull()?.trim().orEmpty()
        if (fen.isBlank() || !fen.contains('/')) {
            Toast.makeText(this, "No FEN found on clipboard", Toast.LENGTH_SHORT).show()
            return
        }
        binding.etFen.setText(fen)
        renderBoard(fen)
        updateSideLabel(fen)
        clearResults()
        Toast.makeText(this, "FEN pasted", Toast.LENGTH_SHORT).show()
    }

    private fun extractFen(raw: String): String? {
        val cleaned = raw.trim()
        if (cleaned.contains('/') && cleaned.split("\\s+".toRegex()).size >= 1) {
            // Prefer a full FEN with side-to-move
            val parts = cleaned.lines().map { it.trim() }.filter { it.contains('/') }
            return parts.firstOrNull { it.split("\\s+".toRegex()).size >= 2 } ?: parts.firstOrNull()
        }
        return null
    }

    private fun flipSide(fen: String): String {
        val parts = fen.trim().split("\\s+".toRegex()).toMutableList()
        if (parts.size >= 2) {
            parts[1] = if (parts[1] == "w") "b" else "w"
            return parts.joinToString(" ")
        }
        return fen
    }

    private fun updateSideLabel(fen: String) {
        val side = fen.trim().split("\\s+".toRegex()).getOrNull(1)
        binding.tvSide.text = when (side) {
            "b" -> "Black to move"
            else -> "White to move"
        }
    }

    private fun clearResults() {
        binding.tvBest.text = "Best: —"
        binding.tvEval.text = "Eval: —"
        binding.tvLines.text = "Lines will appear here"
        binding.tvStatus.text = "Paste a FEN and tap Analyze"
    }

    private fun renderBoard(fen: String) {
        val placement = fen.trim().split("\\s+".toRegex()).firstOrNull() ?: return
        val ranks = placement.split('/')
        if (ranks.size != 8) {
            binding.tvBoard.text = "Invalid FEN"
            return
        }
        val sb = StringBuilder()
        for (rank in ranks) {
            for (ch in rank) {
                when {
                    ch.isDigit() -> repeat(ch - '0') { sb.append('·').append(' ') }
                    WHITE_GLYPH.containsKey(ch) -> sb.append(WHITE_GLYPH[ch]).append(' ')
                    BLACK_GLYPH.containsKey(ch) -> sb.append(BLACK_GLYPH[ch]).append(' ')
                    else -> sb.append('?').append(' ')
                }
            }
            sb.append('\n')
        }
        binding.tvBoard.text = sb.toString().trimEnd()
    }

    private fun runAnalyze() {
        var fen = currentFen()
        // Normalize short FEN (placement only)
        val parts = fen.split("\\s+".toRegex())
        if (parts.size == 1 && fen.contains('/')) {
            fen = "$fen w - - 0 1"
            binding.etFen.setText(fen)
        }
        if (!fen.contains('/')) {
            Toast.makeText(this, "Invalid FEN", Toast.LENGTH_SHORT).show()
            return
        }

        renderBoard(fen)
        updateSideLabel(fen)
        binding.tvStatus.text = "Analyzing…"
        binding.btnAnalyze.isEnabled = false

        val elo = eloTarget
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                ChessEngine.analyze(fen, this@MainActivity, elo)
            }
            binding.btnAnalyze.isEnabled = true

            val best = result.suggestions.firstOrNull()
            binding.tvBest.text = when {
                best != null -> "Best: ${ChessEngine.formatBest(best)}"
                result.moveText.isNotBlank() -> "Best: ${result.moveText}"
                else -> "Best: —"
            }
            binding.tvEval.text = result.evalText.ifBlank { "Eval: —" }

            val lines = result.suggestions.mapIndexed { i, s ->
                val mark = if (s.primary) "★" else " "
                "$mark ${i + 1}. ${s.san}  (${s.uci})  ${s.percent}%"
            }.joinToString("\n").ifBlank { "No lines" }
            binding.tvLines.text = lines
            binding.tvStatus.text = "Done · Elo $elo"
        }
    }
}
