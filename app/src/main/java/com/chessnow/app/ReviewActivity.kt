package com.chessnow.app

import android.content.ClipboardManager
import android.graphics.Color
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
    private var reviewJob: Job? = null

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
            Toast.makeText(this, "Loaded ${plies.size} moves — reviewing…", Toast.LENGTH_SHORT).show()
            runFullReview()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not parse PGN: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun runFullReview() {
        reviewJob?.cancel()
        val plies = session.allPlies()
        if (plies.isEmpty()) return
        binding.tvEval.text = "Reviewing 0/${plies.size}…"
        reviewJob = lifecycleScope.launch {
            for (i in plies.indices) {
                val ply = plies[i]
                val graded = withContext(Dispatchers.IO) {
                    try {
                        MoveGrader.gradePlayedMove(
                            this@ReviewActivity,
                            ply.fenBefore,
                            ply.uci,
                            ply.san
                        )
                    } catch (_: Exception) {
                        null
                    }
                }
                if (graded != null) {
                    session.setGradeAt(i, graded.grade, graded.bestSan, graded.lossCp)
                }
                binding.tvEval.text = "Reviewing ${i + 1}/${plies.size}…"
                refreshUi()
            }
            val acc = session.accuracyPercent()
            binding.tvEval.text = if (acc != null) "Review done · Accuracy $acc%" else "Review done"
            Toast.makeText(this@ReviewActivity, "Full review complete", Toast.LENGTH_SHORT).show()
            goTo(0)
        }
    }

    private fun goTo(index: Int) {
        val fen = session.goToPly(index)
        binding.boardView.setFen(fen)
        binding.boardView.clearArrows()
        refreshUi()
        // Show grade for current ply if any
        val moves = session.moveList()
        val last = moves.lastOrNull()
        if (last?.grade != null) {
            binding.tvEval.text = "${last.grade!!.label}" +
                (last.bestSan?.let { if (it != last.san) " · best $it" else "" } ?: "") +
                (last.lossCp?.let { " · −${it}cp" } ?: "")
            binding.tvEval.setTextColor(last.grade!!.colorHex.toInt())
        }
    }

    private fun refreshUi() {
        val all = session.allPlies()
        binding.tvPly.text = "${session.cursor()} / ${session.size()}"
        binding.tvOpening.text = OpeningBook.nameForSession(session)
        if (all.isEmpty()) {
            binding.tvMoves.text = "Paste a PGN below, then Load — full review grades every move."
        } else {
            val sb = StringBuilder()
            var n = 1
            var white = true
            for ((i, p) in all.withIndex()) {
                if (white) {
                    sb.append("$n. ")
                    white = false
                } else {
                    white = true
                    n++
                }
                sb.append(p.san)
                p.grade?.let { g ->
                    if (g.short.isNotEmpty()) sb.append(g.short)
                    else sb.append("[${g.label.take(3)}]")
                }
                if (i == session.cursor() - 1) sb.append(" ◀")
                sb.append(' ')
            }
            binding.tvMoves.text = sb.toString().trim()
        }
    }

    private fun analyzeCurrent() {
        analyzeJob?.cancel()
        val fen = session.currentFen()
        binding.tvEval.text = "Analyzing…"
        binding.tvEval.setTextColor(Color.parseColor("#8A8F98"))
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
