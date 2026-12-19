package com.pocketstrike.ar

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Tiny procedural sound engine: every effect is synthesised at start-up, no asset files needed. */
class Sfx(context: Context) {

    private val sr = 22050
    private val tracks = HashMap<String, AudioTrack>()

    private val vibrator: Vibrator? = try {
        if (Build.VERSION.SDK_INT >= 31) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    } catch (t: Throwable) {
        null
    }

    init {
        try {
            add("rifle", gen(160) { t, _ -> noise() * exp(-t * 28f) * 0.9f + sin(2f * PI.toFloat() * (140f - 400f * t) * t) * exp(-t * 20f) * 0.8f })
            add("pistol", gen(190) { t, _ -> noise() * exp(-t * 22f) * 0.8f + sin(2f * PI.toFloat() * (220f - 500f * t) * t) * exp(-t * 16f) * 0.7f })
            add("click", gen(35) { t, _ -> noise() * exp(-t * 160f) * 0.6f })
            add("reload", concat(
                gen(60) { t, _ -> noise() * exp(-t * 70f) * 0.5f + sin(2f * PI.toFloat() * 300f * t) * exp(-t * 60f) * 0.4f },
                silence(260),
                gen(70) { t, _ -> noise() * exp(-t * 60f) * 0.6f + sin(2f * PI.toFloat() * 180f * t) * exp(-t * 50f) * 0.5f }
            ))
            add("swap", gen(90) { t, _ -> noise() * exp(-t * 45f) * 0.4f + sin(2f * PI.toFloat() * 260f * t) * exp(-t * 35f) * 0.3f })
            add("hit", gen(70) { t, _ -> sin(2f * PI.toFloat() * 900f * t) * exp(-t * 45f) * 0.6f })
            add("kill", concat(
                gen(80) { t, _ -> sin(2f * PI.toFloat() * 700f * t) * exp(-t * 25f) * 0.6f },
                gen(140) { t, _ -> sin(2f * PI.toFloat() * 450f * t) * exp(-t * 18f) * 0.6f }
            ))
            add("hurt", gen(200) { t, _ -> noise() * exp(-t * 18f) * 0.6f + sin(2f * PI.toFloat() * 70f * t) * exp(-t * 14f) * 0.9f })
            add("enemy", gen(130) { t, _ -> noise() * exp(-t * 30f) * 0.5f + sin(2f * PI.toFloat() * (180f - 300f * t) * t) * exp(-t * 22f) * 0.4f })
            add("pickup", concat(
                gen(70) { t, _ -> sin(2f * PI.toFloat() * 520f * t) * exp(-t * 14f) * 0.5f },
                gen(70) { t, _ -> sin(2f * PI.toFloat() * 660f * t) * exp(-t * 14f) * 0.5f },
                gen(140) { t, _ -> sin(2f * PI.toFloat() * 880f * t) * exp(-t * 10f) * 0.5f }
            ))
            add("wave", gen(260) { t, _ -> sin(2f * PI.toFloat() * 330f * t) * exp(-t * 7f) * 0.45f })
        } catch (t: Throwable) {
            // Sound is optional – never crash the game because of audio.
        }
    }

    fun shot(rifle: Boolean) = play(if (rifle) "rifle" else "pistol")
    fun click() = play("click")
    fun reload() = play("reload")
    fun swap() = play("swap")
    fun hit() = play("hit")
    fun kill() = play("kill")
    fun hurt() = play("hurt")
    fun enemyShot() = play("enemy")
    fun pickup() = play("pickup")
    fun wave() = play("wave")

    fun haptic(ms: Long) {
        try {
            val v = vibrator ?: return
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(ms)
            }
        } catch (t: Throwable) {
        }
    }

    fun release() {
        for (t in tracks.values) {
            try {
                t.release()
            } catch (e: Throwable) {
            }
        }
        tracks.clear()
    }

    // ------------------------------------------------------------------ internals

    private fun play(name: String) {
        val t = tracks[name] ?: return
        try {
            t.stop()
            t.setPlaybackHeadPosition(0)
            t.play()
        } catch (e: Throwable) {
        }
    }

    private fun noise(): Float = Random.nextFloat() * 2f - 1f

    private fun gen(ms: Int, f: (Float, Int) -> Float): ShortArray {
        val n = sr * ms / 1000
        return ShortArray(n) { i ->
            val s = f(i / sr.toFloat(), i).coerceIn(-1f, 1f)
            (s * 32767f * 0.9f).toInt().toShort()
        }
    }

    private fun silence(ms: Int) = ShortArray(sr * ms / 1000)

    private fun concat(vararg parts: ShortArray): ShortArray {
        val out = ShortArray(parts.sumOf { it.size })
        var pos = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, pos, p.size)
            pos += p.size
        }
        return out
    }

    private fun add(name: String, data: ShortArray) {
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(data.size * 2)
            .build()
        track.write(data, 0, data.size)
        tracks[name] = track
    }
}
