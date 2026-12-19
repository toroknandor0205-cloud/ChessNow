package com.chessnow.app

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.chessnow.app.databinding.ActivityPuzzlesBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PuzzlesActivity : AppCompatActivity(), ChessBoardView.Listener {
    private lateinit var binding: ActivityPuzzlesBinding
    private var puzzle: Puzzle = PuzzleBank.daily()
    private var solutionIndex = 0
    private var currentFen: String = ""
    private var solved = false
    private var isDaily = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPuzzlesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.boardView.listener = this
        binding.boardView.applyTheme(AppPrefs.boardTheme(this))
        binding.btnBack.setOnClickListener { finish() }
        binding.btnDaily.setOnClickListener {
            isDaily = true
            ensureDailyDay()
            load(PuzzleBank.daily())
        }
        binding.btnNext.setOnClickListener {
            isDaily = false
            val list = PuzzleBank.all
            val i = (list.indexOfFirst { it.id == puzzle.id } + 1) % list.size
            load(list[i])
        }
        ensureDailyDay()
        load(puzzle)
        refreshStreakLabel()
    }

    private fun today(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun ensureDailyDay() {
        val d = today()
        if (AppPrefs.lastDailyPuzzleDay(this) != d) {
            AppPrefs.setLastDailyPuzzleDay(this, d)
            AppPrefs.setDailyPuzzleSolved(this, false)
        }
    }

    private fun refreshStreakLabel() {
        val streak = AppPrefs.puzzleStreak(this)
        val best = AppPrefs.puzzleBestStreak(this)
        binding.tvInfo.text = "Puzzle ${puzzle.id} · ${puzzle.themes} · ~${puzzle.rating}\nStreak $streak (best $best)"
    }

    private fun load(p: Puzzle) {
        puzzle = p
        solutionIndex = 0
        solved = false
        currentFen = ChessBoardView.normalizeFen(p.fen)
        binding.boardView.setFen(currentFen)
        refreshStreakLabel()
        binding.tvStatus.text = "Find the best move (${p.solutionUci.size} ply)"
    }

    private fun onSolved() {
        if (solved) return
        solved = true
        SoundHelper.playGameEnd(this)
        val streak = AppPrefs.puzzleStreak(this) + 1
        AppPrefs.setPuzzleStreak(this, streak)
        AppPrefs.setPuzzleBestStreak(this, streak)
        if (isDaily) AppPrefs.setDailyPuzzleSolved(this, true)
        binding.tvStatus.text = "Solved ✓  ${puzzle.themes}"
        refreshStreakLabel()
        Toast.makeText(this, "Correct! Streak $streak", Toast.LENGTH_SHORT).show()
    }

    private fun onFail() {
        AppPrefs.setPuzzleStreak(this, 0)
        refreshStreakLabel()
    }

    override fun onPositionChanged(fen: String, lastSan: String?) {
        if (lastSan == null || solved) return

        val expected = puzzle.solutionUci.getOrNull(solutionIndex)
        if (expected == null) {
            onSolved()
            return
        }

        val board = try {
            ChessEngine.Board.fromFen(currentFen)
        } catch (_: Exception) {
            binding.boardView.setFen(currentFen)
            return
        }

        val played = board.generateLegalMoves().find { m ->
            val after = board.copy()
            after.makeMove(m)
            after.toFen().split(" ").first() == fen.split(" ").first()
        }

        if (played == null) {
            Toast.makeText(this, "Illegal — try again", Toast.LENGTH_SHORT).show()
            binding.boardView.setFen(currentFen)
            binding.tvStatus.text = "Illegal move"
            return
        }

        val playedUci = played.toUci()
        val ok = playedUci == expected ||
            playedUci.take(4) == expected.take(4) ||
            (expected.length >= 4 && playedUci.startsWith(expected.take(4)))

        if (!ok) {
            onFail()
            Toast.makeText(this, "Not the solution", Toast.LENGTH_SHORT).show()
            binding.boardView.setFen(currentFen)
            binding.tvStatus.text = "Wrong — try again"
            return
        }

        SoundHelper.playMove(this)
        board.makeMove(played)
        currentFen = board.toFen()
        solutionIndex++
        binding.boardView.setFen(currentFen)

        if (solutionIndex >= puzzle.solutionUci.size) {
            onSolved()
        } else {
            val reply = puzzle.solutionUci.getOrNull(solutionIndex)
            if (reply != null) {
                val replyMove = board.generateLegalMoves().find {
                    it.toUci() == reply || it.toUci().take(4) == reply.take(4)
                }
                if (replyMove != null) {
                    board.makeMove(replyMove)
                    currentFen = board.toFen()
                    solutionIndex++
                    binding.boardView.setFen(currentFen)
                }
            }
            if (solutionIndex >= puzzle.solutionUci.size) {
                onSolved()
            } else {
                binding.tvStatus.text = "Good — continue (${solutionIndex}/${puzzle.solutionUci.size})"
            }
        }
    }

    override fun onSelectionChanged() {}
}
