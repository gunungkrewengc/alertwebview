package com.xau.monitor

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

object SoundManager {
    private var mediaPlayer: MediaPlayer? = null
    private var remainingPlays = 0

    fun play(
        context: Context,
        uriString: String?,
        useAlarmStream: Boolean,
        vibrateOnly: Boolean,
        repeatCount: Int
    ) {
        stop()
        vibrate(context)
        if (vibrateOnly) return

        val uri: Uri = if (!uriString.isNullOrBlank()) {
            runCatching { Uri.parse(uriString) }.getOrNull() ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        } else {
            RingtoneManager.getDefaultUri(if (useAlarmStream) RingtoneManager.TYPE_ALARM else RingtoneManager.TYPE_NOTIFICATION)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        }

        val loopForever = repeatCount <= 0
        remainingPlays = if (loopForever) 0 else (repeatCount - 1).coerceAtLeast(0)

        runCatching {
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(if (useAlarmStream) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            mp.setDataSource(context.applicationContext, uri)
            mp.isLooping = loopForever
            mp.setOnCompletionListener { player ->
                if (!loopForever) {
                    if (remainingPlays > 0) {
                        remainingPlays--
                        runCatching { player.seekTo(0); player.start() }
                    } else {
                        stop()
                    }
                }
            }
            mp.prepare()
            mp.start()
            mediaPlayer = mp
        }
    }

    private fun vibrate(context: Context) {
        runCatching {
            val pattern = longArrayOf(0, 400, 200, 400, 200, 600)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                val v = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createWaveform(pattern, -1))
            }
        }
    }

    fun stop() {
        remainingPlays = 0
        runCatching { mediaPlayer?.let { if (it.isPlaying) it.stop(); it.release() } }
        mediaPlayer = null
    }
}
