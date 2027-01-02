package org.unifiedhub.truly_music

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.MethodChannel

/**
 * All In One's Music player on Android (the user asked, 2026-10-15;
 * lib/services/music_player.dart): one MediaPlayer for the process, so the
 * songs keep playing while windows come and go, with the phone's equalizer
 * and a loudness boost ("Amplify") on its audio session, which audioplayers
 * does not give. On several outputs at once: MusicOutputs.
 *
 * Notifications while it plays:
 *   - "Lower Volume on Notifications" on: Android lowers the music for a
 *     notification's sound (audio focus, ducking); off: the music keeps its
 *     volume (it pauses only for a call, which takes the focus outright).
 *   - "Silence all notifications when playing": Do Not Disturb (alarms
 *     only) while a song plays, the phone's own setting put back after.
 *     Needs Do Not Disturb access (the Settings switch asks for it).
 *
 * Dart is told on `trulysuite/music`: `completed` when a song ends,
 * `paused` {focus: true} when the phone took the sound away.
 */
object MusicPlayback {
    private var player: MediaPlayer? = null
    private var effects: SongEffects? = null
    private var focus: AudioFocusRequest? = null

    /** Paused by a short loss of the sound (a notification, a call): play again when it comes back. */
    private var resumeOnGain = false
    private val main = Handler(Looper.getMainLooper())

    /** The channel of the window holding the engine now (MusicChannel.register). */
    var channel: MethodChannel? = null

    // The settings, kept for the next song's session.
    private var eqOn = false
    private var eqLevels: List<Int> = emptyList()
    private var amplifyMb = 0
    private var duckOnNotifications = true
    private var silenceNotifications = false

    /**
     * "Silence all notifications when playing": Do Not Disturb at alarms
     * only while a song plays, through truly_ringtones' DndHold (what it
     * was kept in prefs, not memory, and on Android 15+ only our own mode
     * "Do Not Disturb (<app>)" switched, and always off again). The user,
     * 2026-11-22, found that mode left on with nothing playing: a call (or
     * anything taking the sound) paused the song without putting it back,
     * as did the end of the queue, an error, or the process dying.
     */
    private val quiet = com.trulysuite.truly_ringtones.DndHold(
        "truly_music", "dndBefore", NotificationManager.INTERRUPTION_FILTER_ALARMS,
    )

    /** The app's context, for what happens with no call from Dart (focus, completion). */
    private var app: Context? = null

    /** Whether a song is loaded (playing or paused). */
    val loaded: Boolean get() = player != null

    val isPlaying: Boolean
        get() = try { player?.isPlaying == true } catch (e: IllegalStateException) { false }

    val positionMs: Long
        get() = try { (player?.currentPosition ?: 0).toLong() } catch (e: IllegalStateException) { 0L }

    private fun audio(context: Context) = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun play(context: Context, path: String?, uri: String?, result: MethodChannel.Result) {
        release()
        val app = context.applicationContext
        this.app = app
        val mp = MediaPlayer()
        val setSource = { to: MediaPlayer ->
            if (path != null && java.io.File(path).canRead()) {
                to.setDataSource(path)
            } else if (uri != null) {
                to.setDataSource(app, Uri.parse(uri))
            } else {
                throw IllegalArgumentException("nothing to play")
            }
        }
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            setSource(mp)
            mp.setOnCompletionListener {
                main.post {
                    val dart = channel
                    if (dart != null) dart.invokeMethod("completed", null) else MusicService.follow(app)
                    // Dart plays the next one at once, if there is one;
                    // nothing playing a moment later (the end of the
                    // queue), Do Not Disturb is put back.
                    main.postDelayed({ if (!isPlaying) silence(app, false) }, 2000)
                }
            }
            mp.setOnErrorListener { _, what, extra ->
                main.post {
                    silence(app, false)
                    val dart = channel
                    if (dart != null) {
                        dart.invokeMethod("error", mapOf("what" to what, "extra" to extra))
                    } else {
                        MusicService.follow(app)
                    }
                }
                true
            }
            mp.prepare()
            player = mp
            applyEffects()
            MusicOutputs.loaded(app, mp, setSource, ::applyTo)
            if (!askFocus(app)) {
                silence(app, false)
                result.success(mapOf("duration" to mp.duration, "playing" to false))
                return
            }
            mp.start()
            MusicOutputs.follow()
            silence(app, true)
            result.success(mapOf("duration" to mp.duration, "playing" to true))
        } catch (e: Exception) {
            MusicOutputs.unloaded()
            mp.release()
            player = null
            silence(app, false)
            result.error("music", e.message ?: e.javaClass.simpleName, null)
        }
    }

    fun pause(context: Context) {
        // Paused by the user: stays paused when the sound comes back.
        resumeOnGain = false
        player?.takeIf { it.isPlaying }?.pause()
        MusicOutputs.follow()
        silence(context.applicationContext, false)
    }

    fun resume(context: Context) {
        val mp = player ?: return
        app = context.applicationContext
        if (!askFocus(context.applicationContext)) return
        mp.start()
        MusicOutputs.follow()
        silence(context.applicationContext, true)
    }

    fun stop(context: Context) {
        resumeOnGain = false
        release()
        dropFocus(context.applicationContext)
        silence(context.applicationContext, false)
    }

    fun seek(ms: Int) {
        player?.seekTo(ms)
        MusicOutputs.seek(ms)
    }

    fun state(): Map<String, Any?> {
        val mp = player ?: return mapOf("playing" to false, "position" to 0, "duration" to 0)
        return try {
            mapOf("playing" to mp.isPlaying, "position" to mp.currentPosition, "duration" to mp.duration)
        } catch (e: IllegalStateException) {
            mapOf("playing" to false, "position" to 0, "duration" to 0)
        }
    }

    private fun release() {
        MusicOutputs.unloaded()
        effects?.release()
        effects = null
        player?.release()
        player = null
    }

    // ------------------------------------------------------------ effects

    /** A player made only to read the equalizer from, when nothing plays. */
    private fun <T> withSpareEqualizer(read: (Equalizer) -> T, otherwise: T): T {
        val spare = MediaPlayer()
        return try {
            val eq = Equalizer(0, spare.audioSessionId)
            try { read(eq) } finally { eq.release() }
        } catch (e: Exception) {
            otherwise
        } finally {
            spare.release()
        }
    }

    /** The equalizer's bands and presets. */
    fun bands(): Map<String, Any?> {
        val playing = effects?.equalizer
        if (playing == null) return withSpareEqualizer({ describe(it) }, mapOf("available" to false))
        return describe(playing)
    }

    private fun describe(eq: Equalizer): Map<String, Any?> {
        return try {
            val range = eq.bandLevelRange
            mapOf(
                "available" to true,
                "min" to range[0].toInt(),
                "max" to range[1].toInt(),
                "bands" to (0 until eq.numberOfBands).map { eq.getCenterFreq(it.toShort()) / 1000 },
                "presets" to (0 until eq.numberOfPresets).map { eq.getPresetName(it.toShort()) },
            )
        } catch (e: Exception) {
            mapOf("available" to false)
        }
    }

    /** The levels a preset sets, in millibels, band by band. */
    fun preset(index: Int): List<Int> = withSpareEqualizer({ eq ->
        eq.usePreset(index.toShort())
        (0 until eq.numberOfBands).map { eq.getBandLevel(it.toShort()).toInt() }
    }, emptyList())

    fun setEqualizer(on: Boolean, levels: List<Int>) {
        eqOn = on
        eqLevels = levels
        applyEffects()
    }

    fun setAmplify(mb: Int) {
        amplifyMb = mb.coerceIn(0, 2000)
        applyEffects()
    }

    private fun applyTo(sound: SongEffects) = sound.apply(eqOn, eqLevels, amplifyMb)

    private fun applyEffects() {
        val mp = player ?: return
        applyTo(effects ?: SongEffects(mp.audioSessionId).also { effects = it })
        MusicOutputs.effectsChanged()
    }

    // ------------------------------------------------------ notifications

    fun setNotifications(context: Context, duck: Boolean, silence: Boolean) {
        duckOnNotifications = duck
        val was = silenceNotifications
        silenceNotifications = silence
        val app = context.applicationContext
        if (player?.isPlaying == true) {
            // Asked again, so the ducking choice takes effect now.
            focus?.let { if (Build.VERSION.SDK_INT >= 26) audio(app).abandonAudioFocusRequest(it) }
            focus = null
            askFocus(app)
            if (silence != was) silence(app, silence)
        }
    }

    fun hasDndAccess(context: Context): Boolean =
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .isNotificationPolicyAccessGranted

    private fun silence(context: Context, playing: Boolean) {
        if (playing && silenceNotifications) {
            quiet.hold(context)
        } else if (quiet.holding(context)) {
            // Only when we held it: on Android 15+ a restore always sets
            // "all", which would make our own mode appear in the phone's
            // Modes list for someone who never used the setting.
            quiet.restore(context)
        }
    }

    /**
     * A fresh start (the engine, or the service from a notification button,
     * in a new process): nothing is loaded, so nothing should be silencing
     * the phone. A hold a killed run left on is put back; on Android 15+
     * our own mode is switched off whenever Do Not Disturb access is
     * given, as one left on before the hold was kept in prefs (the user's,
     * 2026-11-22) has no record of it.
     */
    fun tidy(context: Context) {
        if (loaded) return
        val app = context.applicationContext
        if (quiet.holding(app) ||
            (com.trulysuite.truly_ringtones.DndHold.ownModeOnly(app) && hasDndAccess(app))
        ) {
            quiet.restore(app)
        }
    }

    private val focusChanged = AudioManager.OnAudioFocusChangeListener { change ->
        val mp = player ?: return@OnAudioFocusChangeListener
        when (change) {
            // A call, or another app's sound: paused, and Do Not Disturb put
            // back (it stayed on through and after the call, 2026-11-22).
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                // Only a short loss gives the sound back; another music
                // app taking it for good stays paused.
                resumeOnGain = mp.isPlaying && change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                if (mp.isPlaying) {
                    mp.pause()
                    MusicOutputs.follow()
                    app?.let { silence(it, false) }
                    val dart = channel
                    if (dart != null) {
                        dart.invokeMethod("paused", mapOf("focus" to true))
                    } else {
                        app?.let { MusicService.follow(it) }
                    }
                }
            }
            // A notification's sound: lowered when asked for, else kept.
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                val to = if (duckOnNotifications) 0.25f else 1f
                mp.setVolume(to, to)
                MusicOutputs.setVolume(to)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                mp.setVolume(1f, 1f)
                MusicOutputs.setVolume(1f)
                if (resumeOnGain && !mp.isPlaying) {
                    resumeOnGain = false
                    mp.start()
                    MusicOutputs.follow()
                    app?.let { silence(it, true) }
                    val dart = channel
                    if (dart != null) {
                        dart.invokeMethod("resumed", null)
                    } else {
                        app?.let { MusicService.follow(it) }
                    }
                }
            }
        }
    }

    private fun askFocus(context: Context): Boolean {
        val am = audio(context)
        if (Build.VERSION.SDK_INT >= 26) {
            val request = focus ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                // Ducking is ours to do (focusChanged), so it can be turned off.
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(focusChanged, main)
                .build()
                .also { focus = it }
            return am.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        @Suppress("DEPRECATION")
        return am.requestAudioFocus(focusChanged, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) ==
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun dropFocus(context: Context) {
        val am = audio(context)
        if (Build.VERSION.SDK_INT >= 26) {
            focus?.let { am.abandonAudioFocusRequest(it) }
            focus = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(focusChanged)
        }
    }
}
