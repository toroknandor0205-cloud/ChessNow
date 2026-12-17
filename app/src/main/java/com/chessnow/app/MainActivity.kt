package com.chessnow.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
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
    private val session = GameSession()
    private var eloTarget = 2000
    private var analyzeJob: Job? = null
    private var suppressBoardCallback = false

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
                scheduleAnalyze(session.currentFen())
            }
        })

        binding.btnUndo.setOnClickListener {
            val fen = session.undo() ?: return@setOnClickListener
            loadFenQuiet(fen)
            refreshMoveList()
            scheduleAnalyze(fen)
        }
        binding.btnRedo.setOnClickListener {
            val fen = session.redo() ?: return@setOnClickListener
            loadFenQuiet(fen)
            refreshMoveList()
            scheduleAnalyze(fen)
        }
        binding.btnStartPos.setOnClickListener {
            session.reset()
            loadFenQuiet(session.currentFen())
            refreshMoveList()
            scheduleAnalyze(session.currentFen())
        }
        binding.btnFlip.setOnClickListener { binding.boardView.flipBoard() }
        binding.btnPaste.setOnClickListener { pasteClipboard() }
        binding.btnCopyPgn.setOnClickListener {
            val pgn = session.toPgn()
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("pgn", pgn))
            Toast.makeText(this, "PGN copied", Toast.LENGTH_SHORT).show()
        }

        binding.bottomNav.selectedItemId = R.id.nav_analyze
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_analyze -> true
                R.id.nav_play -> { startActivity(Intent(this, PlayActivity::class.java)); true }
                R.id.nav_puzzles -> { startActivity(Intent(this, PuzzlesActivity::class.java)); true }
                R.id.nav_review -> { startActivity(Intent(this, ReviewActivity::class.java)); true }
                R.id.nav_tools -> { startActivity(Intent(this, ToolsActivity::class.java)); true }
                else -> false
            }
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try { StockfishEngine.ensureStarted(this@MainActivity) } catch (_: Exception) {}
        }
        refreshMoveList()
        scheduleAnalyze(session.currentFen())
    }

    override fun onResume() {
        super.onResume()
        binding.bottomNav.selectedItemId = R.id.nav_analyze
    }

    private fun loadFenQuiet(fen: String) {
        suppressBoardCallback = true
        binding.boardView.setFen(fen)
        suppressBoardCallback = false
        updateSide(fen)
    }

    override fun onPositionChanged(fen: String, lastSan: String?) {
        if (suppressBoardCallback) return
        if (lastSan != null) {
            val before = session.currentFen()
            val uci = guessUci(before, fen) ?: "0000"
            session.applyMove(before, fen, lastSan, uci)
        }
        updateSide(fen)
        refreshMoveList()
        scheduleAnalyze(fen)
    }

    override fun onSelectionChanged() {}

    private fun guessUci(before: String, after: String): String? {
        return try {
            val b1 = ChessEngine.Board.fromFen(before)
            b1.generateLegalMoves().find { m ->
                val c = b1.copy()
                c.makeMove(m)
                c.toFen().split(" ").take(2) == after.split(" ").take(2)
            }?.toUci()
        } catch (_: Exception) { null }
    }

    private fun updateSide(fen: String) {
        val side = fen.split(" ").getOrNull(1)
        binding.tvSide.text = if (side == "b") "Black to move" else "White to move"
        binding.tvOpening.text = OpeningBook.nameForSession(session)
    }

    private fun refreshMoveList() {
        val moves = session.moveList()
        if (moves.isEmpty()) {
            binding.tvMoves.text = "Moves: (empty)"
            return
        }
        val sb = StringBuilder("Moves: ")
        var n = 1
        var white = session.startFen().split(" ").getOrNull(1) != "b"
        for (p in moves) {
            if (white) {
                sb.append("$n. ${p.san} ")
                white = false
            } else {
                sb.append("${p.san} ")
                white = true
                n++
            }
        }
        binding.tvMoves.text = sb.toString().trim()
    }

    private fun pasteClipboard() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        if (text.isBlank()) {
            Toast.makeText(this, "Clipboard empty", Toast.LENGTH_SHORT).show()
            return
        }
        if (text.contains("[Event") || Regex("""\d+\.""").containsMatchIn(text)) {
            try {
                val parsed = GameSession.parsePgn(text)
                    ?: throw IllegalArgumentException("empty")
                session.load(parsed.first, parsed.second)
                loadFenQuiet(session.currentFen())
                refreshMoveList()
                scheduleAnalyze(session.currentFen())
                Toast.makeText(this, "PGN loaded (${parsed.second.size} moves)", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "PGN parse failed", Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (text.contains('/')) {
            val fen = text.lines().first { it.contains('/') }.trim()
            session.reset(fen)
            loadFenQuiet(session.currentFen())
            refreshMoveList()
            scheduleAnalyze(session.currentFen())
            Toast.makeText(this, "FEN loaded", Toast.LENGTH_SHORT).show()
        }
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
                else -> "Best: ${result.moveText}"
            }
            binding.tvEval.text = result.evalText
            val whiteToMove = fen.split(" ").getOrNull(1) != "b"
            val cp = Regex("""([+-]?\d+\.\d+)""").find(result.evalText)?.groupValues?.get(1)?.toDoubleOrNull()
            val mate = Regex("""Mate in (\d+)""").find(result.evalText)?.groupValues?.get(1)?.toIntOrNull()
            binding.evalBar.setEvalCp(cp?.let { (it * 100).toInt() }, mate, whiteToMove)
            binding.evalBar.setLabel(cp?.let { "%.1f".format(it) } ?: if (mate != null) "M$mate" else "0")
            binding.boardView.setEngineArrows(
                result.suggestions.take(3).mapIndexed { i, s -> ChessBoardView.Arrow(s.from, s.to, i) }
            )
            binding.tvLines.text = result.suggestions.take(3).mapIndexed { i, s ->
                val mark = listOf("🟢", "🔵", "🟡").getOrElse(i) { "•" }
                "$mark ${s.san}  ${s.uci}"
            }.joinToString("\n").ifBlank { "No lines" }
            binding.tvStatus.text = "Elo $elo"
        }
    }
}
