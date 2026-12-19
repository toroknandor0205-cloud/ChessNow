package com.chessnow.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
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
    private var gradeJob: Job? = null
    private var suppressBoardCallback = false
    private var assistanceOn = true
    private var passAndPlay = false
    private var clock: GameClock? = null
    private var clockStarted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.boardView.listener = this
        binding.boardView.applyTheme(AppPrefs.boardTheme(this))
        passAndPlay = AppPrefs.passAndPlay(this)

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
                if (assistanceOn) scheduleAnalyze(session.currentFen())
            }
        })

        binding.btnUndo.setOnClickListener {
            val fen = session.undo() ?: return@setOnClickListener
            loadFenQuiet(fen)
            refreshMoveList()
            if (assistanceOn) { binding.tvBest.text = "Best: …"; scheduleAnalyze(fen) }
        }
        binding.btnRedo.setOnClickListener {
            val fen = session.redo() ?: return@setOnClickListener
            loadFenQuiet(fen)
            refreshMoveList()
            if (assistanceOn) scheduleAnalyze(fen)
        }
        binding.btnStartPos.setOnClickListener {
            session.reset()
            loadFenQuiet(session.currentFen())
            refreshMoveList()
            binding.tvBest.text = "Best: —"
            resetClock()
            if (assistanceOn) scheduleAnalyze(session.currentFen())
        }
        binding.btnFlip.setOnClickListener { binding.boardView.flipBoard() }
        binding.btnAssistance.setOnClickListener { toggleAssistance() }
        binding.btnClock.setOnClickListener { pickClock() }
        binding.btnPassPlay.setOnClickListener {
            passAndPlay = !passAndPlay
            AppPrefs.setPassAndPlay(this, passAndPlay)
            binding.btnPassPlay.text = if (passAndPlay) "2P ✓" else "2P"
            Toast.makeText(this, if (passAndPlay) "Pass & Play ON (auto-flip)" else "Pass & Play OFF", Toast.LENGTH_SHORT).show()
        }
        binding.btnPassPlay.text = if (passAndPlay) "2P ✓" else "2P"
        binding.btnDepth.setOnClickListener { cycleDepth() }
        binding.btnDepth.text = AppPrefs.depthMode(this).label
        binding.btnPaste.setOnClickListener { pasteClipboard() }
        binding.btnCopyPgn.setOnClickListener {
            val pgn = session.toAnnotatedPgn()
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("pgn", pgn))
            Toast.makeText(this, "Annotated PGN copied", Toast.LENGTH_SHORT).show()
        }
        binding.btnSave.setOnClickListener {
            val pgn = session.toAnnotatedPgn()
            val title = OpeningBook.nameForSession(session).ifBlank { "Game" }
            GameHistory.save(this, title, pgn)
            Toast.makeText(this, "Saved to history", Toast.LENGTH_SHORT).show()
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

        applyAssistanceUi()
        lifecycleScope.launch(Dispatchers.IO) {
            try { StockfishEngine.ensureStarted(this@MainActivity) } catch (_: Exception) {}
        }
        refreshMoveList()
        scheduleAnalyze(session.currentFen())
    }

    override fun onResume() {
        super.onResume()
        binding.bottomNav.selectedItemId = R.id.nav_analyze
        binding.boardView.applyTheme(AppPrefs.boardTheme(this))
        binding.btnDepth.text = AppPrefs.depthMode(this).label
    }

    override fun onDestroy() {
        clock?.stop()
        super.onDestroy()
    }

    private fun cycleDepth() {
        val modes = AppPrefs.DepthMode.values()
        val cur = AppPrefs.depthMode(this)
        val next = modes[(modes.indexOf(cur) + 1) % modes.size]
        AppPrefs.setDepthMode(this, next)
        binding.btnDepth.text = next.label
        if (assistanceOn) scheduleAnalyze(session.currentFen())
        Toast.makeText(this, "Depth: ${next.label}", Toast.LENGTH_SHORT).show()
    }

    private fun pickClock() {
        val presets = AppPrefs.ClockPreset.values()
        AlertDialog.Builder(this)
            .setTitle("Clock")
            .setItems(presets.map { it.label }.toTypedArray()) { _, which ->
                val p = presets[which]
                AppPrefs.setClockPreset(this, p)
                resetClock()
                Toast.makeText(this, "Clock: ${p.label}", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun resetClock() {
        clock?.stop()
        clockStarted = false
        val p = AppPrefs.clockPreset(this)
        if (p == AppPrefs.ClockPreset.NONE || p.initialMs <= 0L) {
            clock = null
            binding.tvClockWhite.text = "—"
            binding.tvClockBlack.text = "—"
            return
        }
        clock = GameClock(
            whiteMs = p.initialMs,
            blackMs = p.initialMs,
            incrementMs = p.incrementMs,
            onTick = { w, b, activeW ->
                runOnUiThread {
                    binding.tvClockWhite.text = GameClock.format(w)
                    binding.tvClockBlack.text = GameClock.format(b)
                    binding.tvClockWhite.setTextColor(
                        Color.parseColor(if (activeW) "#FF6B1A" else "#F5F5F7")
                    )
                    binding.tvClockBlack.setTextColor(
                        Color.parseColor(if (!activeW) "#FF6B1A" else "#F5F5F7")
                    )
                }
            },
            onFlag = { whiteFlagged ->
                runOnUiThread {
                    SoundHelper.playGameEnd(this)
                    Toast.makeText(
                        this,
                        if (whiteFlagged) "White flagged" else "Black flagged",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        )
        binding.tvClockWhite.text = GameClock.format(p.initialMs)
        binding.tvClockBlack.text = GameClock.format(p.initialMs)
    }

    private fun toggleAssistance() {
        assistanceOn = !assistanceOn
        applyAssistanceUi()
        if (assistanceOn) {
            clock?.stop()
            clockStarted = false
            scheduleAnalyze(session.currentFen())
            Toast.makeText(this, "Assistance ON", Toast.LENGTH_SHORT).show()
        } else {
            analyzeJob?.cancel()
            gradeJob?.cancel()
            binding.boardView.clearArrows()
            binding.tvBest.text = "Assistance off"
            binding.tvEval.text = "Play freely"
            binding.tvLines.text = "No engine help"
            binding.evalBar.setEvalCp(0, null, true)
            binding.evalBar.setLabel("—")
            resetClock()
            Toast.makeText(this, "Assistance OFF — pure game", Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyAssistanceUi() {
        binding.btnAssistance.text = if (assistanceOn) "Assistance ✓" else "Assistance"
        binding.btnAssistance.setTextColor(
            Color.parseColor(if (assistanceOn) "#FF6B1A" else "#9A9AA8")
        )
        val assistVis = if (assistanceOn) View.VISIBLE else View.GONE
        binding.panelAssist.visibility = assistVis
        binding.evalBar.visibility = assistVis
        binding.rowElo.visibility = assistVis
        // Clock only when assistance is OFF
        val clockVis = if (!assistanceOn) View.VISIBLE else View.GONE
        binding.rowClocks.visibility = clockVis
        binding.btnClock.visibility = clockVis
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
            val wasWhite = before.split(" ").getOrNull(1) != "b"
            val capture = before.let {
                try {
                    val b = ChessEngine.Board.fromFen(before)
                    val m = b.generateLegalMoves().find { it.toUci() == uci }
                    m != null && b.pieceAt(m.to) != null
                } catch (_: Exception) { false }
            }
            session.applyMove(before, fen, lastSan, uci)

            // Sound / haptic
            if (capture) SoundHelper.playCapture(this) else SoundHelper.playMove(this)
            try {
                val afterBoard = ChessEngine.Board.fromFen(fen)
                if (afterBoard.isInCheck()) SoundHelper.playCheck(this)
            } catch (_: Exception) {}

            // Clock (assist off only)
            if (!assistanceOn) {
                if (!clockStarted) {
                    clock?.start(wasWhite)
                    clockStarted = true
                }
                clock?.onMovePlayed(wasWhite)
            }

            // Pass & play auto flip
            if (passAndPlay && AppPrefs.autoFlip(this)) {
                val blackToMove = fen.split(" ").getOrNull(1) == "b"
                binding.boardView.setFlipped(blackToMove)
            }

            if (assistanceOn) gradeLastMove(before, uci, lastSan)
        }
        updateSide(fen)
        refreshMoveList()
        if (isCheckmate(fen)) {
            binding.tvStatus.text = "Checkmate"
            binding.tvBest.text = "♛ Checkmate"
            clock?.stop()
            SoundHelper.playGameEnd(this)
            Toast.makeText(this, "Checkmate!", Toast.LENGTH_LONG).show()
            GameHistory.save(this, OpeningBook.nameForSession(session), session.toAnnotatedPgn(), "1-0 or 0-1")
        }
        if (assistanceOn) scheduleAnalyze(fen)
        else binding.boardView.clearArrows()
    }

    override fun onSelectionChanged() {}

    private fun gradeLastMove(fenBefore: String, uci: String, san: String) {
        if (!assistanceOn) return
        gradeJob?.cancel()
        gradeJob = lifecycleScope.launch {
            binding.tvStatus.text = "Grading…"
            val result = withContext(Dispatchers.IO) {
                try { MoveGrader.gradePlayedMove(this@MainActivity, fenBefore, uci, san) } catch (_: Exception) { null }
            }
            if (result != null) {
                val idx = session.size() - 1
                session.setGradeAt(idx, result.grade, result.bestSan, result.lossCp)
                binding.tvStatus.text = result.grade.label
                binding.tvStatus.setTextColor(result.grade.colorHex.toInt())
                refreshMoveList()
            } else {
                binding.tvStatus.text = san
                binding.tvStatus.setTextColor(Color.parseColor("#8A8F98"))
            }
        }
    }

    private fun isCheckmate(fen: String): Boolean {
        return try {
            val b = ChessEngine.Board.fromFen(fen)
            b.generateLegalMoves().isEmpty() && b.isInCheck()
        } catch (_: Exception) { false }
    }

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
        val sb = StringBuilder()
        var n = 1
        var white = session.startFen().split(" ").getOrNull(1) != "b"
        for (p in moves) {
            if (white) { sb.append("$n. "); white = false } else { white = true; n++ }
            sb.append(p.san)
            if (assistanceOn) {
                p.grade?.let { g ->
                    if (g.short.isNotEmpty()) sb.append(g.short) else sb.append(" [${g.label.take(3)}]")
                }
            }
            sb.append(' ')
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
        if (text.contains("[Event") || Regex("\\d+\\.").containsMatchIn(text)) {
            try {
                val parsed = GameSession.parsePgn(text) ?: throw IllegalArgumentException("empty")
                session.load(parsed.first, parsed.second)
                loadFenQuiet(session.currentFen())
                refreshMoveList()
                if (assistanceOn) scheduleAnalyze(session.currentFen())
                Toast.makeText(this, "PGN loaded (${parsed.second.size} moves)", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(this, "PGN parse failed", Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (text.contains('/')) {
            val fen = text.lines().first { it.contains('/') }.trim()
            session.reset(fen)
            loadFenQuiet(session.currentFen())
            refreshMoveList()
            if (assistanceOn) scheduleAnalyze(session.currentFen())
            Toast.makeText(this, "FEN loaded", Toast.LENGTH_SHORT).show()
        }
    }

    private fun scheduleAnalyze(fen: String) {
        if (!assistanceOn) return
        analyzeJob?.cancel()
        analyzeJob = lifecycleScope.launch {
            binding.tvBest.text = "Best: …"
            val elo = eloTarget
            val result = withContext(Dispatchers.IO) {
                ChessEngine.analyze(fen, this@MainActivity, elo)
            }
            if (!assistanceOn) return@launch
            val best = result.suggestions.firstOrNull()
            binding.tvBest.text = when {
                best != null -> "Best: ${ChessEngine.formatBest(best)}"
                else -> "Best: ${result.moveText}"
            }
            binding.tvEval.text = result.evalText
            val whiteToMove = fen.split(" ").getOrNull(1) != "b"
            val cp = Regex("([+-]?\\d+\\.\\d+)").find(result.evalText)?.groupValues?.get(1)?.toDoubleOrNull()
            val mate = Regex("Mate in (\\d+)").find(result.evalText)?.groupValues?.get(1)?.toIntOrNull()
            binding.evalBar.setEvalCp(cp?.let { (it * 100).toInt() }, mate, whiteToMove)
            binding.evalBar.setLabel(cp?.let { "%.1f".format(it) } ?: if (mate != null) "M$mate" else "0")
            binding.boardView.setEngineArrows(
                result.suggestions.take(3).mapIndexed { i, s -> ChessBoardView.Arrow(s.from, s.to, i) }
            )
            binding.tvLines.text = result.suggestions.take(3).mapIndexed { i, s ->
                val mark = listOf("①", "②", "③").getOrElse(i) { "•" }
                "$mark  ${s.san}   ${s.uci}"
            }.joinToString("\n").ifBlank { "No lines" }
        }
    }
}
