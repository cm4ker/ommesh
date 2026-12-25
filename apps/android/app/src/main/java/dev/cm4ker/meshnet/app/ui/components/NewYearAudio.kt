package dev.cm4ker.meshnet.app.ui.components

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

enum class FireworkSoundKind { NORMAL, GRAND, MESH }

/**
 * Checks whether celebratory fireworks sound is allowed right now under system
 * ringer mode, Android Do Not Disturb, Ommesh Quiet Hours, and app sound settings.
 */
fun isFireworkSoundAllowed(
    context: Context,
    prefs: OmmeshAppPrefs,
    nowMs: Long = System.currentTimeMillis()
): Boolean {
    if (prefs.isQuietAt(nowMs)) return false
    val anySignal = prefs.soundDirect != OmmeshAppPrefs.SIGNAL_NONE ||
        prefs.soundChats != OmmeshAppPrefs.SIGNAL_NONE ||
        prefs.soundNodes != OmmeshAppPrefs.SIGNAL_NONE ||
        prefs.soundApps != OmmeshAppPrefs.SIGNAL_NONE
    if (!anySignal) return false

    val ringerNormal = runCatching {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        am == null || am.ringerMode == AudioManager.RINGER_MODE_NORMAL
    }.getOrDefault(true)
    if (!ringerNormal) return false

    val dndOff = runCatching {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (nm == null) {
            true
        } else {
            val filter = nm.currentInterruptionFilter
            filter == NotificationManager.INTERRUPTION_FILTER_ALL ||
                filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }
    }.getOrDefault(true)
    return dndOff
}

/**
 * Soft procedural PCM synthesizer for Android fireworks.
 *
 * Pre-generates tiny 22.05 kHz mono 16-bit PCM bursts on a background executor
 * (zero bundled WAV bloat) and plays them gently through `AudioTrack` without
 * requesting disruptive audio focus.
 */
class AndroidFireworksAudio {
    private val sampleRate = 22_050
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ommesh-newyear-audio").apply { isDaemon = true }
    }
    private val activeTracks = Collections.synchronizedSet(HashSet<AudioTrack>())

    @Volatile
    private var disposed = false

    @Volatile
    private var launchPcm: ShortArray? = null

    @Volatile
    private var normalPcm: ShortArray? = null

    @Volatile
    private var grandPcm: ShortArray? = null

    @Volatile
    private var meshPcm: ShortArray? = null

    init {
        executor.execute {
            if (disposed) return@execute
            launchPcm = synthesizeLaunch()
            normalPcm = synthesizeBurst(FireworkSoundKind.NORMAL)
            grandPcm = synthesizeBurst(FireworkSoundKind.GRAND)
            meshPcm = synthesizeBurst(FireworkSoundKind.MESH)
        }
    }

    fun playLaunch() {
        val pcm = launchPcm ?: return
        playPcm(pcm, volume = 0.22f)
    }

    fun playBurst(kind: FireworkSoundKind) {
        val pcm = when (kind) {
            FireworkSoundKind.NORMAL -> normalPcm
            FireworkSoundKind.GRAND -> grandPcm
            FireworkSoundKind.MESH -> meshPcm
        } ?: return
        playPcm(pcm, volume = if (kind == FireworkSoundKind.GRAND) 0.42f else 0.34f)
    }

    fun dispose() {
        disposed = true
        executor.shutdownNow()
        val snapshot = synchronized(activeTracks) { activeTracks.toList().also { activeTracks.clear() } }
        for (track in snapshot) {
            runCatching {
                track.stop()
                track.release()
            }
        }
    }

    private fun playPcm(pcm: ShortArray, volume: Float) {
        if (disposed) return
        runCatching {
            executor.execute {
                if (disposed) return@execute
                // Prune finished tracks so simultaneous playback stays tidy.
                synchronized(activeTracks) {
                    val it = activeTracks.iterator()
                    while (it.hasNext()) {
                        val t = it.next()
                        if (t.playState != AudioTrack.PLAYSTATE_PLAYING || t.playbackHeadPosition >= pcm.size / 2) {
                            runCatching {
                                if (t.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                    t.release()
                                    it.remove()
                                }
                            }
                        }
                    }
                    // Cap simultaneous voices at 6.
                    if (activeTracks.size >= 6) {
                        val oldest = activeTracks.firstOrNull()
                        if (oldest != null) {
                            runCatching {
                                oldest.stop()
                                oldest.release()
                            }
                            activeTracks.remove(oldest)
                        }
                    }
                }

                runCatching {
                    val byteLen = pcm.size * 2
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    val fmt = AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                    val track = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        AudioTrack.Builder()
                            .setAudioAttributes(attrs)
                            .setAudioFormat(fmt)
                            .setBufferSizeInBytes(byteLen)
                            .setTransferMode(AudioTrack.MODE_STATIC)
                            .build()
                    } else {
                        @Suppress("DEPRECATION")
                        AudioTrack(
                            AudioManager.STREAM_MUSIC,
                            sampleRate,
                            AudioFormat.CHANNEL_OUT_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            byteLen,
                            AudioTrack.MODE_STATIC
                        )
                    }
                    track.write(pcm, 0, pcm.size)
                    track.setVolume(volume.coerceIn(0f, 1f))
                    activeTracks.add(track)
                    track.setNotificationMarkerPosition(pcm.size)
                    track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                        override fun onMarkerReached(t: AudioTrack) {
                            activeTracks.remove(t)
                            runCatching {
                                t.stop()
                                t.release()
                            }
                        }

                        override fun onPeriodicNotification(t: AudioTrack) = Unit
                    })
                    track.play()
                }
            }
        }
    }

    private fun synthesizeLaunch(): ShortArray {
        val dur = 0.30
        val count = (sampleRate * dur).toInt()
        val out = ShortArray(count)
        val rng = Random(2027)
        var phase = 0.0
        var filtered = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val p = t / dur
            val freq = 520.0 + 950.0 * p * p
            phase += 2.0 * PI * freq / sampleRate
            val env = sin(PI * p) * (1.0 - 0.35 * p)
            val noise = rng.nextDouble(-1.0, 1.0)
            filtered = filtered * 0.78 + noise * 0.22
            val sample = (sin(phase) * 0.16 + filtered * 0.32) * env * 0.35
            out[i] = (sample.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private fun synthesizeBurst(kind: FireworkSoundKind): ShortArray {
        val grand = kind == FireworkSoundKind.GRAND
        val dur = if (grand) 0.62 else 0.48
        val count = (sampleRate * dur).toInt()
        val out = ShortArray(count)
        val rng = Random(kind.ordinal * 997 + 2027)

        val chimes = when (kind) {
            FireworkSoundKind.MESH -> doubleArrayOf(880.0, 1318.5, 1760.0)
            FireworkSoundKind.GRAND -> doubleArrayOf(1568.0, 2093.0, 2637.0, 3136.0)
            FireworkSoundKind.NORMAL -> doubleArrayOf(1760.0, 2349.0, 2794.0)
        }
        val chimeOffsets = DoubleArray(chimes.size) { idx ->
            if (kind == FireworkSoundKind.MESH) idx * 0.055 else 0.045 + idx * 0.055
        }

        var thumpPhase = 0.0
        var lp = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val attack = (t / 0.012).coerceAtMost(1.0)

            // 1. Soft warm low thump.
            val fThump = (if (grand) 122.0 else 104.0) * exp(-t * 5.2) + 36.0
            thumpPhase += 2.0 * PI * fThump / sampleRate
            val thump = sin(thumpPhase) * exp(-t * (if (grand) 7.5 else 9.5)) * attack * (if (grand) 0.44 else 0.34)

            // 2. Soft low-pass bloom noise.
            val noise = rng.nextDouble(-1.0, 1.0)
            val alpha = (0.28 * exp(-t * 2.8) + 0.05).coerceIn(0.03, 0.35)
            lp += alpha * (noise - lp)
            val bloom = lp * exp(-t * (if (grand) 4.4 else 5.8)) * attack * (if (grand) 0.50 else 0.38)

            // 3. Delicate sparkle droplets.
            var sparkle = 0.0
            for (c in chimes.indices) {
                val dt = t - chimeOffsets[c]
                if (dt > 0.0) {
                    val cAtk = (dt / 0.008).coerceAtMost(1.0)
                    val cEnv = exp(-dt * 12.0) * cAtk
                    sparkle += sin(2.0 * PI * chimes[c] * dt) * cEnv * (if (kind == FireworkSoundKind.MESH) 0.11 else 0.07)
                }
            }

            val mix = (thump + bloom + sparkle).coerceIn(-0.95, 0.95)
            out[i] = (mix * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }
}
