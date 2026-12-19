package com.chessnow.app

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

object SoundHelper {
    private var tone: ToneGenerator? = null

    private fun tg(): ToneGenerator {
        if (tone == null) {
            try {
                tone = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
            } catch (_: Exception) {
            }
        }
        return tone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 70).also { tone = it }
    }

    fun playMove(ctx: Context) {
        if (!AppPrefs.soundEnabled(ctx)) return
        try { tg().startTone(ToneGenerator.TONE_PROP_BEEP, 40) } catch (_: Exception) {}
        haptic(ctx, 12)
    }

    fun playCapture(ctx: Context) {
        if (!AppPrefs.soundEnabled(ctx)) return
        try { tg().startTone(ToneGenerator.TONE_PROP_ACK, 60) } catch (_: Exception) {}
        haptic(ctx, 20)
    }

    fun playCheck(ctx: Context) {
        if (!AppPrefs.soundEnabled(ctx)) return
        try { tg().startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 120) } catch (_: Exception) {}
        haptic(ctx, 40)
    }

    fun playGameEnd(ctx: Context) {
        if (!AppPrefs.soundEnabled(ctx)) return
        try { tg().startTone(ToneGenerator.TONE_CDMA_CONFIRM, 200) } catch (_: Exception) {}
        haptic(ctx, 60)
    }

    private fun haptic(ctx: Context, ms: Long) {
        if (!AppPrefs.hapticEnabled(ctx)) return
        try {
            val v = if (Build.VERSION.SDK_INT >= 31) {
                val vm = ctx.getSystemService(VibratorManager::class.java)
                vm?.defaultVibrator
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
