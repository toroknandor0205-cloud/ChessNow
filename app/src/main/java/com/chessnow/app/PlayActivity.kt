package com.chessnow.app

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.chessnow.app.databinding.ActivityPlayBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlayActivity : AppCompatActivity(), ChessBoardView.Listener {
    private lateinit var binding: ActivityPlayBinding
    private var playerWhite = true
    private var elo = 1200
    private var busy = false
    private var lastFenBefore: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.boardView.listener = this
        binding.seekElo.max = 240
        binding.seekElo.progress = ((elo - 600) / 10)
        binding.tvElo.text = elo.toString()
        binding.seekElo.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                elo = 600 + p * 10
                binding.tvElo.text = elo.toString()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        binding.btnNew.setOnClickListener {
            playerWhite = true
            lastFenBefore = ChessBoardView.START_FEN
            binding.boardView.resetStart()
            binding.tvStatus.text = "Your move (White)"
            binding.tvStatus.setTextColor(Color.parseColor("#8A8F98"))
            hideMate()
        }
        binding.btnNewBlack.setOnClickListener {
            playerWhite = false
            lastFenBefore = ChessBoardView.START_FEN
            binding.boardView.resetStart()
            binding.tvStatus.text = "Engine thinking…"
            binding.tvStatus.setTextColor(Color.parseColor("#8A8F98"))
            hideMate()
            engineMove()
        }
        binding.btnBack.setOnClickListener { finish() }
        lastFenBefore = ChessBoardView.START_FEN
    }

    override fun onPositionChanged(fen: String, lastSan: String?) {
        if (lastSan == null || busy) return

        val before = lastFenBefore
        if (before != null) {
            val uci = guessUci(before, fen) ?: ""
            lifecycleScope.launch {
                val g = withContext(Dispatchers.IO) {
                    try {
                        MoveGrader.gradePlayedMove(this@PlayActivity, before, uci, lastSan)
                    } catch (_: Exception) {
                        null
                    }
                }
                if (g != null) {
                    binding.tvStatus.text = "${g.grade.label} · $lastSan"
                    binding.tvStatus.setTextColor(g.grade.colorHex.toInt())
                }
            }
        }

        if (isCheckmate(fen)) {
            binding.tvStatus.text = "Checkmate!"
            binding.tvStatus.setTextColor(Color.parseColor("#00BB7F"))
            showMateWin()
            return
        }

        val whiteToMove = fen.split(" ").getOrNull(1) != "b"
        val playersTurn = (playerWhite && whiteToMove) || (!playerWhite && !whiteToMove)
        if (playersTurn) {
            lastFenBefore = fen
            if (binding.tvStatus.text?.contains("Brilliant") != true &&
                binding.tvStatus.text?.contains("Best") != true &&
                binding.tvStatus.text?.contains("Blunder") != true
            ) {
                binding.tvStatus.text = "Your move"
            }
        } else {
            binding.tvStatus.text = "Engine thinking…"
            binding.tvStatus.setTextColor(Color.parseColor("#8A8F98"))
            engineMove()
        }
    }

    override fun onSelectionChanged() {
        lastFenBefore = binding.boardView.getFen()
    }

    private fun engineMove() {
        if (busy) return
        busy = true
        val fen = binding.boardView.getFen()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                ChessEngine.analyze(fen, this@PlayActivity, elo)
            }
            val best = result.suggestions.firstOrNull()
            if (best != null) {
                try {
                    val board = ChessEngine.Board.fromFen(fen)
                    val move = board.generateLegalMoves().find { it.from == best.from && it.to == best.to }
                    if (move != null) {
                        board.makeMove(move)
                        val after = board.toFen()
                        binding.boardView.setFen(after)
                        if (isCheckmate(after)) {
                            binding.tvStatus.text = "Checkmate — engine"
                            binding.tvStatus.setTextColor(Color.parseColor("#E61B20"))
                            showMateWin()
                        } else {
                            lastFenBefore = after
                            binding.tvStatus.text = "Engine: ${best.san}"
                            binding.tvStatus.setTextColor(Color.parseColor("#8A8F98"))
                        }
                    }
                } catch (_: Exception) {
                    binding.tvStatus.text = "Engine error"
                }
            } else {
                Toast.makeText(this@PlayActivity, "Game over", Toast.LENGTH_SHORT).show()
            }
            busy = false
        }
    }

    private fun isCheckmate(fen: String): Boolean {
        return try {
            val b = ChessEngine.Board.fromFen(fen)
            b.generateLegalMoves().isEmpty() && b.isInCheck()
        } catch (_: Exception) {
            false
        }
    }

    private fun showMateWin() {
        val v = binding.boardView
        val scaleX = ObjectAnimator.ofFloat(v, View.SCALE_X, 1f, 1.06f, 1f)
        val scaleY = ObjectAnimator.ofFloat(v, View.SCALE_Y, 1f, 1.06f, 1f)
        val alpha = ObjectAnimator.ofFloat(v, View.ALPHA, 1f, 0.75f, 1f)
        AnimatorSet().apply {
            playTogether(scaleX, scaleY, alpha)
            duration = 800
            start()
        }
        Toast.makeText(this, "♛ Checkmate!", Toast.LENGTH_LONG).show()
    }

    private fun hideMate() {
        binding.boardView.alpha = 1f
        binding.boardView.scaleX = 1f
        binding.boardView.scaleY = 1f
    }

    private fun guessUci(before: String, after: String): String? {
        return try {
            val b1 = ChessEngine.Board.fromFen(before)
            b1.generateLegalMoves().find { m ->
                val c = b1.copy()
                c.makeMove(m)
                c.toFen().split(" ").take(2) == after.split(" ").take(2)
            }?.toUci()
        } catch (_: Exception) {
            null
        }
    }
}
