package org.unifiedhub.truly_music

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder

/**
 * The song playing in All In One's Music place, in the notifications and on
 * the lock screen (the user asked, 2026-10-15): its title and artist, and
 * Previous, Play/Pause and Next, through a MediaSession, so headphones,
 * Bluetooth and the phone's media controls work it too. A foreground
 * service while a song plays, so Android keeps the music going with the app
 * out of sight; once paused it stays as an ordinary notification that can
 * be swiped away, which stops the music.
 *
 * Dart says what plays (MusicChannel `nowPlaying`); a button pressed here
 * goes to Dart as `command` {action: toggle|next|previous|stop|seek}, as
 * the queue is Dart's (lib/services/music_player.dart).
 */
class MusicService : Service() {
    companion object {
        private const val CHANNEL_ID = "music"
        private const val NOTIFICATION_ID = 6611
        private const val ACTION = "org.unifiedhub.truly_music.ACTION"
        private const val EXTRA_ACTION = "action"

        private var session: MediaSession? = null

        // What plays now, from Dart.
        private var title = ""
        private var artist = ""
        private var durationMs = 0L
        private var positionMs = 0L
        private var playing = false

        /** The song's cover, shown large in the notification and as the session's album art. */
        private var art: android.graphics.Bitmap? = null

        /** What plays changed: the notification and the session follow. */
        fun nowPlaying(
            context: Context,
            title: String,
            artist: String,
            durationMs: Long,
            positionMs: Long,
            playing: Boolean,
            art: ByteArray? = null,
        ) {
            this.art = try {
                art?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
            } catch (e: Exception) {
                null
            }
            this.title = title
            this.artist = artist
            this.durationMs = durationMs
            this.positionMs = positionMs
            this.playing = playing
            val app = context.applicationContext
            val intent = Intent(app, MusicService::class.java)
            try {
                if (playing && Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
            } catch (e: Exception) {
                // Not allowed to start from the background just now: the
                // notification alone, without the service.
                show(app, null)
            }
        }

        /** Nothing plays any more: the notification goes. */
        fun clear(context: Context) {
            playing = false
            val app = context.applicationContext
            session?.isActive = false
            (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
            app.stopService(Intent(app, MusicService::class.java))
        }

        /**
         * A button (notification, quick settings' media card, lock screen,
         * headphones) to Dart, whose queue it is. With no Dart to tell (its
         * engine gone: the app closed before TrulyMusicActivity kept it, or
         * the process started again by a button), the player is worked
         * here as far as it can be without the queue, so pause always
         * pauses (the user, 2026-11-22: "I closed the media player app -
         * now I cant pause it from this screen").
         */
        private fun send(context: Context, action: String, args: Map<String, Any?> = emptyMap()) {
            val dart = MusicPlayback.channel
            if (dart != null) {
                dart.invokeMethod("command", mapOf("action" to action) + args)
                return
            }
            val app = context.applicationContext
            if (!MusicPlayback.loaded) {
                // Nothing left to play (a notification a killed run left).
                clear(app)
                return
            }
            when (action) {
                "toggle" -> if (MusicPlayback.isPlaying) MusicPlayback.pause(app) else MusicPlayback.resume(app)
                "stop" -> {
                    MusicPlayback.stop(app)
                    clear(app)
                    return
                }
                "seek" -> MusicPlayback.seek(((args["ms"] as? Number) ?: 0).toInt())
                // Back to the start; the song before is the queue's, Dart's.
                "previous" -> MusicPlayback.seek(0)
                // The next song is the queue's: nothing to go on to here.
            }
            follow(app)
        }

        /** The notification and session follow the player itself (no Dart to say what plays). */
        fun follow(context: Context) {
            val app = context.applicationContext
            if (!MusicPlayback.loaded) {
                clear(app)
                return
            }
            playing = MusicPlayback.isPlaying
            positionMs = MusicPlayback.positionMs
            val intent = Intent(app, MusicService::class.java)
            try {
                if (playing && Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
            } catch (e: Exception) {
                show(app, null)
            }
        }

        private fun sessionFor(context: Context): MediaSession {
            session?.let { return it }
            val app = context.applicationContext
            val made = MediaSession(app, "TrulyMusic").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPlay() = send(app, "toggle")
                    override fun onPause() = send(app, "toggle")
                    override fun onSkipToNext() = send(app, "next")
                    override fun onSkipToPrevious() = send(app, "previous")
                    override fun onStop() = send(app, "stop")
                    override fun onSeekTo(pos: Long) = send(app, "seek", mapOf("ms" to pos))
                })
            }
            session = made
            return made
        }

        private fun channel(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Music playing", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "The song playing in Truly Suite Music, with its controls"
                    setShowBadge(false)
                },
            )
        }

        private fun icon(context: Context, id: Int) = android.graphics.drawable.Icon.createWithResource(context, id)

        private fun button(context: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getService(
                context,
                code,
                Intent(context, MusicService::class.java).setAction(ACTION).putExtra(EXTRA_ACTION, action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        /** The notification as things are; posted, or handed to [service] to be its foreground one. */
        private fun show(context: Context, service: Service?) {
            channel(context)
            val s = sessionFor(context)
            s.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                    .build(),
            )
            s.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
                            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or
                            PlaybackState.ACTION_STOP,
                    )
                    .setState(
                        if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                        positionMs,
                        if (playing) 1f else 0f,
                    )
                    .build(),
            )
            s.isActive = true

            // A tap opens the app the player is in (truly_music, the user asked
            // 2026-10-21: All In One or Truly Suite Media Player): its launch
            // screen, which shows the player where it was.
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?: Intent().setPackage(context.packageName)
            val open = PendingIntent.getActivity(
                context,
                0,
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            @Suppress("DEPRECATION")
            val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, CHANNEL_ID) else Notification.Builder(context)
            val notification = builder
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setLargeIcon(art)
                .setContentTitle(title)
                .setContentText(artist)
                .setContentIntent(open)
                .setDeleteIntent(button(context, "stop", 4))
                .setOngoing(playing)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(Notification.Action.Builder(icon(context, android.R.drawable.ic_media_previous), "Previous", button(context, "previous", 1)).build())
                .addAction(
                    Notification.Action.Builder(
                        icon(context, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),
                        if (playing) "Pause" else "Play",
                        button(context, "toggle", 2),
                    ).build(),
                )
                .addAction(Notification.Action.Builder(icon(context, android.R.drawable.ic_media_next), "Next", button(context, "next", 3)).build())
                .setStyle(
                    Notification.MediaStyle()
                        .setMediaSession(s.sessionToken)
                        .setShowActionsInCompactView(0, 1, 2),
                )
                .build()
            if (service != null) {
                if (Build.VERSION.SDK_INT >= 29) {
                    service.startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                } else {
                    service.startForeground(NOTIFICATION_ID, notification)
                }
                if (!playing) {
                    // Paused: an ordinary notification, which can be swiped away.
                    if (Build.VERSION.SDK_INT >= 24) service.stopForeground(Service.STOP_FOREGROUND_DETACH)
                    else @Suppress("DEPRECATION") service.stopForeground(false)
                }
            } else {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                    .notify(NOTIFICATION_ID, notification)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION) {
            // A button: the song stays shown as it is until Dart says what changed.
            show(this, this)
            send(this, intent.getStringExtra(EXTRA_ACTION) ?: "toggle")
            return START_NOT_STICKY
        }
        show(this, this)
        return START_NOT_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        // Started in a fresh process by a button: a Do Not Disturb hold a
        // killed run left on is put back (MusicPlayback.tidy).
        MusicPlayback.tidy(this)
    }

    override fun onDestroy() {
        session?.isActive = false
        // The service gone with nothing playing: never leave the phone silenced.
        if (!MusicPlayback.isPlaying) MusicPlayback.tidy(this)
        super.onDestroy()
    }
}
