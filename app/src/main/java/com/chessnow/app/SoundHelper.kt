package com.chessnow.app

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Chess.com-style SFX families using ToneGenerator profiles.
 * Packs: Default, Classic, Wood, Metal, Silent.
 */
object SoundHelper {
    private var tone: ToneGenerator? = null
    private val main = Handler(Looper.getMainLooper())

    private fun tg(): ToneGenerator {
        if (tone == null) {
            try { tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80) } catch (_: Exception) {}
        }
        return tone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 80).also { tone = it }
    }

    private fun pack(ctx: Context) = AppPrefs.soundPack(ctx)

    private fun beep(toneType: Int, ms: Int) {
        try { tg().startTone(toneType, ms) } catch (_: Exception) {}
    }

    private fun sequence(vararg steps: Pair<Int, Int>) {
        var delay = 0L
        steps.forEach { (type, dur) ->
            main.postDelayed({ beep(type, dur) }, delay)
            delay += dur.toLong() + 15L
        }
    }

    fun playMove(ctx: Context) {
        if (!AppPrefs.soundEnabled(ctx)) return
        when (pack(ctx)) {
            AppPrefs.SoundPack.SILENT -> {}
            AppPrefs.SoundPack.CLASSIC -> beep(ToneGenerator.TONE_PROP_BEEP, 35)
            AppPrefs.SoundPack.WOOD -> beep(ToneGenerator.TONE_DTMF_1, 45)
            AppPrefs.SoundPack.METAL -> beep(ToneGenerator.TONE_CDMA_PIP, 30)
            AppPrefs.SoundPack.DEFAULT -> beep(ToneGenerator.TONE_PROP_BEEP, 40)
        }
        haptic(ctx, 10)
    }

    fun playCapture(ctx: Context) {
        if (!AppPrefs.soundEnabled(ctx)) return
        when (pack(ctx)) {
            AppPrefs.SoundPack.SILENT -> {}
            AppPrefs.SoundPack.CLASSIC -> sequence(
                ToneGenerator.TONE_PROP_ACK to 40,
                ToneGenerator.TONE_PROP_BEEP to 25
            )
            AppPrefs.SoundPack.WOOD -> sequence(
                ToneGenerator.TONE_DTMF_5 to 50,
                ToneGenerator.TONE_DTMF_1 to 30
            )
            AppPrefs.SoundPack.METAL -> sequence(
                ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD to 40,
                ToneGenerator.TONE_CDMA_PIP to 25
            )
            AppPrefs.SoundPack.DEFAULT -> beep(ToneGenerator.TONE_PROP_ACK, 55)
        }
        haptic(ctx, 22)
    }

    fun playCheck(ctx: Context) {
        if (!AppPrefs.soundEnabled(ctx)) return
        when (pack(ctx)) {
            AppPrefs.SoundPack.SILENT -> {}
            AppPrefs.SoundPack.CLASSIC -> sequence(
                ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD to 80,
                ToneGenerator.TONE_PROP_BEEP to 40
            )
            AppPrefs.SoundPack.WOOD -> sequence(
                ToneGenerator.TONE_DTMF_9 to 70,
                ToneGenerator.TONE_DTMF_7 to 50
            )
            AppPrefs.SoundPack.METAL -> sequence(
                ToneGenerator.TONE_CDMA_HIGH_L to 60,
                ToneGenerator.TONE_CDMA_PIP to 40
            )
            AppPrefs.SoundPack.DEFAULT -> beep(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 110)
        }
        haptic(ctx, 40)
    }

    fun playCastle(ctx: Context) {
        if (!AppPrefs.soundEnabled(ctx)) return
        when (pack(ctx)) {
            AppPrefs.SoundPack.SILENT -> {}
            AppPrefs.SoundPack.CLASSIC -> sequence(
                ToneGenerator.TONE_PROP_BEEP to 30,
                ToneGenerator.TONE_PROP_BEEP to 30
            )
            AppPrefs.SoundPack.WOOD -> sequence(
                ToneGenerator.TONE_DTMF_1 to 35,
                ToneGenerator.TONE_DTMF_2 to 35
            )
            AppPrefs.SoundPack.METAL -> sequence(
                ToneGenerator.TONE_CDMA_PIP to 25,
                ToneGenerator.TONE_CDMA_PIP to 25
            )
            AppPrefs.SoundPack.DEFAULT -> sequence(
                ToneGenerator.TONE_PROP_BEEP to 30,
                ToneGenerator.TONE_PROP_BEEP to 30
            )
        }
        haptic(ctx, 18)
    }

    fun playPromote(ctx: Context) {
        if (!AppPrefs.soundEnabled(ctx)) return
        when (pack(ctx)) {
            AppPrefs.SoundPack.SILENT -> {}
            else -> sequence(
                ToneGenerator.TONE_PROP_PROMPT to 50,
                ToneGenerator.TONE_PROP_ACK to 40
            )
        }
        haptic(ctx, 30)
    }

    fun playGameEnd(ctx: Context) {
        if (!AppPrefs.soundEnabled(ctx)) return
        when (pack(ctx)) {
            AppPrefs.SoundPack.SILENT -> {}
            AppPrefs.SoundPack.CLASSIC -> sequence(
                ToneGenerator.TONE_CDMA_CONFIRM to 120,
                ToneGenerator.TONE_PROP_ACK to 80
            )
            AppPrefs.SoundPack.WOOD -> sequence(
                ToneGenerator.TONE_DTMF_0 to 80,
                ToneGenerator.TONE_DTMF_5 to 60,
                ToneGenerator.TONE_DTMF_9 to 80
            )
            AppPrefs.SoundPack.METAL -> sequence(
                ToneGenerator.TONE_CDMA_HIGH_L to 70,
                ToneGenerator.TONE_CDMA_HIGH_L to 70,
                ToneGenerator.TONE_CDMA_CONFIRM to 100
            )
            AppPrefs.SoundPack.DEFAULT -> beep(ToneGenerator.TONE_CDMA_CONFIRM, 180)
        }
        haptic(ctx, 55)
    }

    fun playIllegal(ctx: Context) {
        if (!AppPrefs.soundEnabled(ctx)) return
        if (pack(ctx) == AppPrefs.SoundPack.SILENT) return
        beep(ToneGenerator.TONE_PROP_NACK, 60)
        haptic(ctx, 15)
    }

    fun previewPack(ctx: Context, pack: AppPrefs.SoundPack) {
        val prev = AppPrefs.soundPack(ctx)
        val wasOn = AppPrefs.soundEnabled(ctx)
        AppPrefs.setSoundPack(ctx, pack)
        AppPrefs.setSoundEnabled(ctx, true)
        playMove(ctx)
        main.postDelayed({
            playCapture(ctx)
            main.postDelayed({
                AppPrefs.setSoundPack(ctx, prev)
                AppPrefs.setSoundEnabled(ctx, wasOn)
            }, 200)
        }, 120)
    }

    private fun haptic(ctx: Context, ms: Long) {
        if (!AppPrefs.hapticEnabled(ctx)) return
        try {
            val v = if (Build.VERSION.SDK_INT >= 31) {
                ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(ms)
            }
        } catch (_: Exception) {
        }
    }
}
