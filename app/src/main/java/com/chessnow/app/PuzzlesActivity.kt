package com.chessnow.app

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.chessnow.app.databinding.ActivityPuzzlesBinding

class PuzzlesActivity : AppCompatActivity(), ChessBoardView.Listener {
    private lateinit var binding: ActivityPuzzlesBinding
    private var puzzle: Puzzle = PuzzleBank.daily()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPuzzlesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.boardView.listener = this
        binding.btnBack.setOnClickListener { finish() }
        binding.btnDaily.setOnClickListener { load(PuzzleBank.daily()) }
        binding.btnNext.setOnClickListener {
            val list = PuzzleBank.all
            val i = (list.indexOfFirst { it.id == puzzle.id } + 1) % list.size
            load(list[i])
        }
        load(puzzle)
    }

    private fun load(p: Puzzle) {
        puzzle = p
        binding.boardView.setFen(p.fen)
        binding.tvInfo.text = "Puzzle ${p.id} · ${p.themes} · ~${p.rating}"
        binding.tvStatus.text = "Find the best move"
    }

    override fun onPositionChanged(fen: String, lastSan: String?) {
        if (lastSan == null) return
        val expected = puzzle.solutionUci.firstOrNull() ?: return
        val b = ChessEngine.Board.fromFen(puzzle.fen)
        val m = b.generateLegalMoves().find { it.toUci() == expected || it.toUci().startsWith(expected.take(4)) }
        if (m != null) {
            // Check if user played the solution by comparing resulting fen
            val copy = b.copy()
            copy.makeMove(m)
            if (copy.toFen().split(" ").first() == fen.split(" ").first()) {
                Toast.makeText(this, "Correct!", Toast.LENGTH_SHORT).show()
                binding.tvStatus.text = "Solved ✓"
            } else {
                Toast.makeText(this, "Try again", Toast.LENGTH_SHORT).show()
                binding.boardView.setFen(puzzle.fen)
                binding.tvStatus.text = "Not that move"
            }
        } else {
            binding.boardView.setFen(puzzle.fen)
            binding.tvStatus.text = "Try again"
        }
    }

    override fun onSelectionChanged() {}
}
