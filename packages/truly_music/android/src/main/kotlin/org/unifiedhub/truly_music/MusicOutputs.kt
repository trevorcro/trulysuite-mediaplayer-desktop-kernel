package org.unifiedhub.truly_music

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi
import org.unifiedhub.truly_audio_output.SoundOutputs
import kotlin.math.abs

/**
 * A song on several outputs at once (the user, 2026-12-29: "enable multiple
 * outputs if possible", as Truly calls have). Android gives a player ONE
 * output, so MusicPlayback's own player is held to the first, and the same
 * song is played by another player on each of the others.
 *
 * **In step:** each player says when its sound is really heard (its
 * timestamp, which counts what Bluetooth adds, as far as the headphones
 * tell Android). Twice a second every other player is compared with the
 * first: far apart, it jumps there; a little, it plays up to 4% faster or
 * slower (the pitch kept) until they meet. One is silent until it is near.
 *
 * Kept from song to song, until one output is picked, one of two goes away
 * (headphones switched off) or the app's process ends. Android 9 and up.
 * Everything here runs on the main thread. No permission.
 */
object MusicOutputs {
    private const val LOOK_EVERY_MS = 500L

    /** Nearer than this is in step. */
    private const val IN_STEP_MS = 12L

    /** Further apart than this is heard as an echo: silent meanwhile. */
    private const val NEAR_MS = 60L

    /** Further apart than this: jump, rather than catch up slowly. */
    private const val JUMP_MS = 250L

    val supported: Boolean get() = Build.VERSION.SDK_INT >= 28

    private val main = Handler(Looper.getMainLooper())

    /** The outputs asked for (SoundOutputs' keys), or none. */
    private var wanted: List<String> = emptyList()
    private var app: Context? = null

    /** MusicPlayback's own player, prepared, and which output it is held to. */
    private var first: MediaPlayer? = null
    private var firstKey: String? = null
    private var firstDevice: AudioDeviceInfo? = null
    private var source: ((MediaPlayer) -> Unit)? = null
    private var dress: ((SongEffects) -> Unit)? = null
    private var volume = 1f

    private val others = LinkedHashMap<String, Other>()

    /** Plays on every one of [keys] (two or more; fewer: as usual, one). */
    fun playOn(context: Context, keys: List<String>): Map<String, String> {
        app = context.applicationContext
        wanted = if (supported && keys.distinct().size > 1) keys.distinct() else emptyList()
        open()
        return states()
    }

    /**
     * Each output's state: "playing", "waiting", "refused" (Android sends it
     * elsewhere). None when the sound plays on one output as usual.
     */
    fun states(): Map<String, String> {
        if (!supported || wanted.isEmpty()) return emptyMap()
        return wanted.associateWith { key ->
            if (key == firstKey) stateOf(first, firstDevice) else others[key]?.state() ?: "waiting"
        }
    }

    /**
     * A new song is prepared in [player] and not started yet: [setSource]
     * gives another player the same song, [effects] the same sound settings.
     */
    fun loaded(
        context: Context,
        player: MediaPlayer,
        setSource: (MediaPlayer) -> Unit,
        effects: (SongEffects) -> Unit,
    ) {
        app = context.applicationContext
        first = player
        source = setSource
        dress = effects
        volume = 1f
        open()
    }

    /** The song's player is about to be released. */
    fun unloaded() {
        main.removeCallbacks(look)
        close()
        first = null
        source = null
        dress = null
    }

    /** The song was started or paused: the others do the same. */
    fun follow() {
        if (others.isEmpty()) return
        main.removeCallbacks(look)
        look.run()
    }

    fun seek(ms: Int) {
        if (Build.VERSION.SDK_INT < 28) return
        for (other in others.values) other.jumpTo(ms.toLong())
    }

    fun setVolume(to: Float) {
        volume = to
        if (Build.VERSION.SDK_INT < 28) return
        for (other in others.values) other.loudness()
    }

    fun effectsChanged() {
        for (other in others.values) dress?.invoke(other.effects)
    }

    private val look = object : Runnable {
        override fun run() {
            if (Build.VERSION.SDK_INT < 28) return
            val player = first ?: return
            if (letGoOfGone()) return
            val playing = isPlaying(player)
            for (other in others.values) other.keepUp(player, playing)
            // Paused: nothing to compare until it plays on.
            if (playing && others.isNotEmpty()) main.postDelayed(this, LOOK_EVERY_MS)
        }
    }

    private fun open() {
        main.removeCallbacks(look)
        close()
        if (Build.VERSION.SDK_INT < 28) return
        val player = first ?: return
        val context = app ?: return
        val connected = SoundOutputs.connected(context)
        val here = wanted.filter { it in connected }
        if (here.size < 2) {
            // Kept in mind no longer: back to the phone's own choice.
            wanted = emptyList()
            player.setPreferredDevice(null)
            return
        }
        wanted = here
        // The speaker follows: it is the quickest to come into step.
        val own = here.firstOrNull { it != "speaker" } ?: here.first()
        firstKey = own
        firstDevice = connected[own]
        player.setPreferredDevice(connected[own])
        val from = source ?: return
        for (key in here) {
            val device = connected[key]
            if (key != own && device != null) {
                others[key] = Other(device, from).also { dress?.invoke(it.effects) }
            }
        }
        look.run()
    }

    private fun close() {
        firstKey = null
        firstDevice = null
        if (Build.VERSION.SDK_INT >= 28) for (other in others.values) other.end()
        others.clear()
    }

    /** An output that went away (headphones switched off): on with the rest. */
    private fun letGoOfGone(): Boolean {
        val context = app ?: return false
        if (wanted.isEmpty()) return false
        val connected = SoundOutputs.connected(context)
        if (wanted.all { it in connected }) return false
        open()
        return true
    }

    private fun isPlaying(player: MediaPlayer): Boolean =
        try { player.isPlaying } catch (_: IllegalStateException) { false }

    private fun stateOf(player: MediaPlayer?, device: AudioDeviceInfo?): String {
        if (Build.VERSION.SDK_INT < 28 || player == null || device == null) return "waiting"
        val where = try { player.routedDevice } catch (_: Exception) { null } ?: return "waiting"
        return if (where.id == device.id) "playing" else "refused"
    }

    /** Where in the song [player] is HEARD now, in ms, or null when it cannot say. */
    private fun heardAt(player: MediaPlayer): Double? = try {
        player.timestamp?.takeIf { it.anchorMediaTimeUs >= 0 && it.mediaClockRate > 0f }?.let {
            // The old name, misspelt by Android, is the one every version has.
            @Suppress("DEPRECATION")
            val since = System.nanoTime() - it.anchorSytemNanoTime
            it.anchorMediaTimeUs / 1000.0 + since / 1_000_000.0 * it.mediaClockRate
        }
    } catch (_: Exception) {
        null
    }

    /** The song on one further output. */
    @RequiresApi(28)
    private class Other(val device: AudioDeviceInfo, setSource: (MediaPlayer) -> Unit) {
        private val player = MediaPlayer()
        val effects = SongEffects(player.audioSessionId)
        private var ready = false
        private var failed = false
        private var near = false
        private var speed = 1f

        /** How long a jump takes, learned from the last: aimed that far ahead. */
        private var ahead = 0.0
        private var jumped = false

        /** Not compared before this: a start or a jump takes a moment. */
        private var settledAt = 0L
        private var wrongPlace = 0

        init {
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                setSource(player)
                player.setPreferredDevice(device)
                player.setVolume(0f, 0f)
                player.setOnPreparedListener {
                    ready = true
                    follow()
                }
                player.setOnErrorListener { _, _, _ ->
                    failed = true
                    true
                }
                player.prepareAsync()
            } catch (_: Exception) {
                failed = true
            }
        }

        fun state(): String = when {
            failed || wrongPlace >= 4 -> "refused"
            !ready || !near -> "waiting"
            else -> stateOf(player, device)
        }

        fun keepUp(first: MediaPlayer, playing: Boolean) {
            if (!ready || failed) return
            try {
                if (!playing) {
                    if (player.isPlaying) player.pause()
                    return
                }
                if (!player.isPlaying) {
                    // Past its own end: the first is about to end too.
                    if (first.currentPosition >= player.duration - 500) return
                    if (abs(player.currentPosition - first.currentPosition) > NEAR_MS) {
                        jumpTo(first.currentPosition + ahead.toLong())
                    }
                    player.start()
                    settle()
                    return
                }
                if (SystemClock.elapsedRealtime() < settledAt) return
                val where = player.routedDevice
                if (where != null && where.id != device.id) {
                    // Somewhere else, on top of another player: silent.
                    wrongPlace++
                    near = false
                    loudness()
                    return
                }
                wrongPlace = 0
                val its = heardAt(first) ?: return
                val mine = heardAt(player) ?: return
                val late = its - mine
                if (abs(late) > JUMP_MS) {
                    if (jumped) ahead = (ahead + late).coerceIn(0.0, 2000.0)
                    near = false
                    loudness()
                    jumpTo((first.currentPosition + ahead).toLong())
                    jumped = true
                    return
                }
                jumped = false
                near = abs(late) < NEAR_MS
                loudness()
                playAt(
                    if (abs(late) <= IN_STEP_MS) 1f
                    else 1f + (late / 2000.0).coerceIn(-0.04, 0.04).toFloat(),
                )
            } catch (_: IllegalStateException) {
                failed = true
            }
        }

        fun jumpTo(ms: Long) {
            if (!ready || failed) return
            try {
                player.seekTo(ms.coerceIn(0L, player.duration.toLong()), MediaPlayer.SEEK_CLOSEST)
                settle()
            } catch (_: Exception) {
                failed = true
            }
        }

        private fun settle() {
            settledAt = SystemClock.elapsedRealtime() + 700
        }

        fun loudness() {
            val now = if (near) volume else 0f
            try { player.setVolume(now, now) } catch (_: IllegalStateException) {}
        }

        /** Only while it plays: a speed also starts a paused player. */
        private fun playAt(to: Float) {
            if (abs(to - speed) < 0.002f) return
            try {
                player.playbackParams = PlaybackParams().setSpeed(to).setPitch(1f)
                speed = to
            } catch (_: Exception) {
                // This song's kind cannot change speed: jumps alone then.
            }
        }

        fun end() {
            effects.release()
            player.release()
        }
    }
}
