package com.chessnow.app

import android.content.ClipboardManager
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.chessnow.app.databinding.ActivityReviewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ReviewActivity : AppCompatActivity(), ChessBoardView.Listener {

    private lateinit var binding: ActivityReviewBinding
    private val session = GameSession()
    private var analyzeJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.boardView.listener = this
        binding.btnBack.setOnClickListener { finish() }
        binding.btnStart.setOnClickListener { goTo(0) }
        binding.btnPrev.setOnClickListener {
            if (session.canUndo()) goTo(session.cursor() - 1)
        }
        binding.btnNext.setOnClickListener {
            if (session.canRedo()) goTo(session.cursor() + 1)
        }
        binding.btnEnd.setOnClickListener { goTo(session.size()) }
        binding.btnPaste.setOnClickListener {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            if (text.isBlank()) {
                Toast.makeText(this, "Clipboard empty", Toast.LENGTH_SHORT).show()
            } else {
                binding.etPgn.setText(text)
            }
        }
        binding.btnLoad.setOnClickListener { loadPgn(binding.etPgn.text?.toString().orEmpty()) }
        binding.btnAnalyzePos.setOnClickListener { analyzeCurrent() }

        refreshUi()
        lifecycleScope.launch(Dispatchers.IO) {
            try { StockfishEngine.ensureStarted(this@ReviewActivity) } catch (_: Exception) {}
        }
    }

    private fun loadPgn(pgn: String) {
        if (pgn.isBlank()) {
            Toast.makeText(this, "Paste a PGN first", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val parsed = GameSession.parsePgn(pgn) ?: throw IllegalArgumentException("empty")
            val fen = parsed.first
            val plies = parsed.second
            session.load(fen, plies)
            goTo(0)
            Toast.makeText(this, "Loaded ${plies.size} moves", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not parse PGN: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun goTo(index: Int) {
        val fen = session.goToPly(index)
        binding.boardView.setFen(fen)
        binding.boardView.clearArrows()
        refreshUi()
    }

    private fun refreshUi() {
        val moves = session.moveList()
        binding.tvPly.text = "${session.cursor()} / ${session.size()}"
        binding.tvOpening.text = OpeningBook.nameForSession(session)
        if (moves.isEmpty()) {
            binding.tvMoves.text = "Paste a PGN below to review a game."
        } else {
            val sb = StringBuilder()
            var n = 1
            var white = true
            for ((i, p) in moves.withIndex()) {
                if (white) {
                    sb.append("$n. ${p.san} ")
                    white = false
                } else {
                    sb.append("${p.san}  ")
                    white = true
                    n++
                }
                if (i == session.cursor() - 1) sb.append("◀ ")
            }
            binding.tvMoves.text = sb.toString().trim()
        }
        binding.tvEval.text = ""
    }

    private fun analyzeCurrent() {
        analyzeJob?.cancel()
        val fen = session.currentFen()
        binding.tvEval.text = "Analyzing…"
        analyzeJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                ChessEngine.analyze(fen, this@ReviewActivity, 2200)
            }
            val best = result.suggestions.firstOrNull()
            if (best != null) {
                binding.tvEval.text = "Best: ${best.san}  ${result.evalText}"
                binding.boardView.setEngineArrows(
                    result.suggestions.take(3).mapIndexed { i, s ->
                        ChessBoardView.Arrow(s.from, s.to, i)
                    }
                )
            } else {
                binding.tvEval.text = "No move"
                binding.boardView.clearArrows()
            }
        }
    }

    override fun onPositionChanged(fen: String, lastSan: String?) {}
    override fun onSelectionChanged() {}
}
