package com.chessnow.app

import android.content.ClipboardManager
import android.os.Bundle
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.chessnow.app.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity(), ChessBoardView.Listener {

    private lateinit var binding: ActivityMainBinding
    private var eloTarget = 2000
    private var analyzeJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.boardView.listener = this

        binding.seekElo.max = 240
        binding.seekElo.progress = ((eloTarget - 600) / 10).coerceIn(0, 240)
        binding.tvElo.text = eloTarget.toString()
        binding.seekElo.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                eloTarget = 600 + progress * 10
                binding.tvElo.text = eloTarget.toString()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                scheduleAnalyze(binding.boardView.getFen())
            }
        })

        binding.btnStartPos.setOnClickListener {
            binding.boardView.resetStart()
            binding.tvStatus.text = "Starting position"
        }
        binding.btnFlipBoard.setOnClickListener { binding.boardView.flipBoard() }
        binding.btnTurn.setOnClickListener { binding.boardView.flipSideToMove() }
        binding.btnPaste.setOnClickListener { pasteFen() }

        lifecycleScope.launch(Dispatchers.IO) {
            try { StockfishEngine.ensureStarted(this@MainActivity) } catch (_: Exception) {}
        }
        scheduleAnalyze(ChessBoardView.START_FEN)
    }

    override fun onPositionChanged(fen: String, lastSan: String?) {
        val side = fen.trim().split("\\s+".toRegex()).getOrNull(1)
        binding.tvSide.text = if (side == "b") "Black to move" else "White to move"
        binding.tvStatus.text = if (lastSan != null) "Played $lastSan — analyzing…" else "Analyzing…"
        binding.boardView.clearArrows()
        scheduleAnalyze(fen)
    }

    override fun onSelectionChanged() {}

    private fun pasteFen() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        if (text.isBlank() || !text.contains('/')) {
            Toast.makeText(this, "No FEN on clipboard", Toast.LENGTH_SHORT).show()
            return
        }
        val fen = text.lines().map { it.trim() }.firstOrNull { it.contains('/') } ?: text
        binding.boardView.setFen(fen)
        Toast.makeText(this, "Position loaded", Toast.LENGTH_SHORT).show()
    }

    private fun scheduleAnalyze(fen: String) {
        analyzeJob?.cancel()
        analyzeJob = lifecycleScope.launch {
            binding.tvBest.text = "Best: …"
            val elo = eloTarget
            val result = withContext(Dispatchers.IO) {
                ChessEngine.analyze(fen, this@MainActivity, elo)
            }
            val best = result.suggestions.firstOrNull()
            binding.tvBest.text = when {
                best != null -> "Best: ${ChessEngine.formatBest(best)}"
                result.moveText.isNotBlank() -> "Best: ${result.moveText}"
                else -> "Best: —"
            }
            binding.tvEval.text = result.evalText.ifBlank { "Eval: —" }

            val arrows = result.suggestions.take(3).mapIndexed { i, s ->
                ChessBoardView.Arrow(s.from, s.to, i)
            }
            binding.boardView.setEngineArrows(arrows)

            val lines = buildString {
                result.suggestions.take(3).forEachIndexed { i, s ->
                    val color = when (i) {
                        0 -> "🟢"
                        1 -> "🔵"
                        else -> "🟡"
                    }
                    append("$color ${i + 1}. ${s.san}  ${s.uci}")
                    if (s.percent > 0) append("  ${s.percent}%")
                    append('\n')
                }
            }.trim().ifBlank { "No lines" }
            binding.tvLines.text = lines
            binding.tvStatus.text = "Elo $elo · ${result.suggestions.size} lines"
        }
    }
}
