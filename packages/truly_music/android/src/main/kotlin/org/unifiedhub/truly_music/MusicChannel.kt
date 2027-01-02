package org.unifiedhub.truly_music

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContentUris
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors

/**
 * All In One's Music place (the user asked, 2026-10-15; lib/services/
 * music_player.dart): the phone's songs, from MediaStore. Read only.
 *
 * Channel `trulysuite/music`:
 *   `allowed` -> whether the songs may be read;
 *   `ask` -> asks for it (READ_MEDIA_AUDIO, or storage before Android 13);
 *   `songs` -> every song, each {id, uri (content), path (the file, when
 *   MediaStore still gives it), title, artist, album, albumId, duration
 *   (ms), added (s since 1970), track}.
 */
/** Used by TrulyMusicPlugin's activity result. */
object MusicDeletes {
    fun onActivityResult(requestCode: Int, resultCode: Int): Boolean =
        MusicChannel.current?.handleResult(requestCode, resultCode) ?: false
}

class MusicChannel(
    private val activity: Activity,
    private val withPermissions: (Array<String>, () -> Unit) -> Unit,
) {
    companion object {
        var current: MusicChannel? = null
        const val DELETE_CODE = 7421
    }

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private val permission: String
        get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    // The phone's videos are listed only up to Android 12, where the songs'
    // READ_EXTERNAL_STORAGE reads them too. No READ_MEDIA_VIDEO since
    // 2026-12-19 (the user: removed so Google Play needs no photo and video
    // declaration); on Android 13 and up the Videos tab holds the videos
    // other apps open in the player.
    private fun videosAllowed(): Boolean = Build.VERSION.SDK_INT < 33 && allowed()

    /** Every video on the phone (the Videos tab, the user asked, 2026-10-18), its id "v<id>". */
    @Suppress("DEPRECATION")
    private fun videos(): List<Map<String, Any?>> {
        if (!videosAllowed()) return emptyList()
        val collection = if (Build.VERSION.SDK_INT >= 29) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val columns = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.TITLE,
            MediaStore.Video.Media.ARTIST,
            MediaStore.Video.Media.ALBUM,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DATA,
        )
        val out = mutableListOf<Map<String, Any?>>()
        try {
            activity.contentResolver.query(collection, columns, null, null,
                "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { c ->
                while (c.moveToNext()) {
                    val vid = c.getLong(0)
                    out += mapOf(
                        "id" to "v$vid",
                        "uri" to ContentUris.withAppendedId(collection, vid).toString(),
                        "path" to c.getString(6),
                        "title" to c.getString(1),
                        "artist" to c.getString(2)?.takeIf { it != MediaStore.UNKNOWN_STRING },
                        "album" to c.getString(3),
                        "duration" to c.getLong(4),
                        "added" to c.getLong(5),
                        "track" to 0,
                        "video" to true,
                    )
                }
            }
        } catch (e: Exception) {
            // No videos, rather than no songs.
        }
        return out
    }

    private fun allowed(): Boolean =
        ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED

    fun register(messenger: BinaryMessenger) {
        current = this
        val channel = MethodChannel(messenger, "trulysuite/music")
        MusicPlayback.channel = channel
        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                // The player (MusicPlayback.kt).
                "play" -> MusicPlayback.play(activity, call.argument<String>("path"), call.argument<String>("uri"), result)
                "pause" -> { MusicPlayback.pause(activity); result.success(null) }
                "resume" -> { MusicPlayback.resume(activity); result.success(null) }
                "stop" -> { MusicPlayback.stop(activity); result.success(null) }
                "seek" -> { MusicPlayback.seek(call.argument<Int>("ms") ?: 0); result.success(null) }
                "state" -> result.success(MusicPlayback.state())
                // Several outputs at once (MusicOutputs.kt).
                "playOnOutputs" -> result.success(
                    MusicOutputs.playOn(activity, call.argument<List<String>>("ids") ?: emptyList()),
                )
                "outputStates" -> result.success(MusicOutputs.states())
                // The notification and lock screen (MusicService.kt).
                "nowPlaying" -> {
                    MusicService.nowPlaying(
                        activity,
                        call.argument<String>("title") ?: "",
                        call.argument<String>("artist") ?: "",
                        (call.argument<Number>("duration") ?: 0).toLong(),
                        (call.argument<Number>("position") ?: 0).toLong(),
                        call.argument<Boolean>("playing") == true,
                        call.argument<ByteArray>("art"),
                    )
                    result.success(null)
                }
                "clearNowPlaying" -> { MusicService.clear(activity); result.success(null) }
                // Deletes a song's file (the user asked, 2026-10-16): Android
                // 11 and later ask the user to confirm; earlier, the file goes.
                "delete" -> deleteSong(call.argument<String>("uri"), call.argument<String>("path"), result)
                // The picture inside a song's file, shrunk (the user asked,
                // 2026-10-16: cover art in the list, the player, the notification).
                "art" -> {
                    val path = call.argument<String>("path")
                    val uri = call.argument<String>("uri")
                    val size = call.argument<Int>("size") ?: 256
                    io.execute {
                        val bytes = try { MusicArt.read(activity, path, uri, size) } catch (e: Exception) { null }
                        main.post { result.success(bytes) }
                    }
                }
                "bands" -> result.success(MusicPlayback.bands())
                "preset" -> result.success(MusicPlayback.preset(call.argument<Int>("index") ?: 0))
                "equalizer" -> {
                    MusicPlayback.setEqualizer(
                        call.argument<Boolean>("on") == true,
                        call.argument<List<Int>>("levels") ?: emptyList(),
                    )
                    result.success(null)
                }
                "amplify" -> { MusicPlayback.setAmplify(call.argument<Int>("mb") ?: 0); result.success(null) }
                "notifications" -> {
                    MusicPlayback.setNotifications(
                        activity,
                        duck = call.argument<Boolean>("duck") != false,
                        silence = call.argument<Boolean>("silence") == true,
                    )
                    result.success(null)
                }
                "hasDndAccess" -> result.success(MusicPlayback.hasDndAccess(activity))
                "askDndAccess" -> {
                    try {
                        activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    } catch (_: Exception) {}
                    result.success(null)
                }
                "allowed" -> result.success(allowed())
                // The songs' permission only (READ_MEDIA_VIDEO went, 2026-12-19).
                "ask" -> if (allowed()) result.success(true) else withPermissions(arrayOf(permission)) {
                    result.success(allowed())
                }
                "songs" -> {
                    if (!allowed()) {
                        result.success(emptyList<Any>())
                        return@setMethodCallHandler
                    }
                    io.execute {
                        val answer = try {
                            Result.success(songs() + videos())
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                        main.post {
                            answer.fold(
                                { result.success(it) },
                                { result.error("music", it.message ?: it.javaClass.simpleName, null) },
                            )
                        }
                    }
                }
                else -> result.notImplemented()
            }
        }
    }

    private var pendingDelete: MethodChannel.Result? = null
    private var pendingUri: android.net.Uri? = null

    private fun deleteSong(uriText: String?, path: String?, result: MethodChannel.Result) {
        val uri = uriText?.let { android.net.Uri.parse(it) }
        if (uri == null) {
            result.success(path != null && java.io.File(path).delete())
            return
        }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val request = MediaStore.createDeleteRequest(activity.contentResolver, listOf(uri))
                pendingDelete = result
                activity.startIntentSenderForResult(request.intentSender, DELETE_CODE, null, 0, 0, 0)
            } catch (e: Exception) {
                result.success(false)
            }
            return
        }
        try {
            result.success(activity.contentResolver.delete(uri, null, null) > 0)
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 29 && e is android.app.RecoverableSecurityException) {
                try {
                    pendingDelete = result
                    pendingUri = uri
                    activity.startIntentSenderForResult(e.userAction.actionIntent.intentSender, DELETE_CODE, null, 0, 0, 0)
                } catch (x: Exception) {
                    pendingDelete = null
                    result.success(false)
                }
            } else {
                result.success(false)
            }
        }
    }

    /** The user's answer to Android's delete question. */
    fun handleResult(requestCode: Int, resultCode: Int): Boolean {
        if (requestCode != DELETE_CODE) return false
        val result = pendingDelete ?: return true
        pendingDelete = null
        val uri = pendingUri
        pendingUri = null
        if (resultCode != Activity.RESULT_OK) {
            result.success(false)
        } else if (Build.VERSION.SDK_INT < 30 && uri != null) {
            result.success(try { activity.contentResolver.delete(uri, null, null) > 0 } catch (e: Exception) { false })
        } else {
            result.success(true)
        }
        return true
    }

    @Suppress("DEPRECATION") // DATA: the file's path, which plays without a content resolver.
    private fun songs(): List<Map<String, Any?>> {
        val collection = if (Build.VERSION.SDK_INT >= 29) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val columns = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.IS_MUSIC,
            MediaStore.Audio.Media.IS_NOTIFICATION,
            MediaStore.Audio.Media.IS_ALARM,
            MediaStore.Audio.Media.IS_RINGTONE,
            MediaStore.Audio.Media.IS_PODCAST,
        ) + (if (Build.VERSION.SDK_INT >= 29) arrayOf(MediaStore.Audio.Media.IS_AUDIOBOOK) else emptyArray()) +
            (if (Build.VERSION.SDK_INT >= 31) arrayOf(MediaStore.Audio.Media.IS_RECORDING) else emptyArray())
        val out = mutableListOf<Map<String, Any?>>()
        activity.contentResolver.query(
            collection,
            columns,
            // Everything that plays; each is marked a song or not (the user
            // asked, 2026-10-16: the others go in Sounds).
            null,
            null,
            "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC",
        )?.use { c ->
            val id = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val title = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val album = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val albumId = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val duration = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val added = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val track = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
            // The release year and the file's size, for the queue's Sort
            // (2026-12-10).
            val year = c.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
            val size = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val data = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            val flags = listOf(
                MediaStore.Audio.Media.IS_NOTIFICATION,
                MediaStore.Audio.Media.IS_ALARM,
                MediaStore.Audio.Media.IS_RINGTONE,
                MediaStore.Audio.Media.IS_PODCAST,
            ) + (if (Build.VERSION.SDK_INT >= 29) listOf(MediaStore.Audio.Media.IS_AUDIOBOOK) else emptyList()) +
                (if (Build.VERSION.SDK_INT >= 31) listOf(MediaStore.Audio.Media.IS_RECORDING) else emptyList())
            val flagColumns = flags.map { c.getColumnIndexOrThrow(it) }
            val music = c.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_MUSIC)
            while (c.moveToNext()) {
                val songId = c.getLong(id)
                // A song is marked music and none of the rest: a recording,
                // a ringtone, a notification, a podcast or an audiobook is a sound.
                val sound = c.getInt(music) == 0 || flagColumns.any { c.getInt(it) != 0 }
                out += mapOf(
                    "id" to songId.toString(),
                    "uri" to ContentUris.withAppendedId(collection, songId).toString(),
                    "path" to c.getString(data),
                    "title" to c.getString(title),
                    "artist" to c.getString(artist)?.takeIf { it != MediaStore.UNKNOWN_STRING },
                    "album" to c.getString(album),
                    "albumId" to c.getLong(albumId).toString(),
                    "duration" to c.getLong(duration),
                    "added" to c.getLong(added),
                    "track" to c.getInt(track),
                    "year" to c.getInt(year),
                    "size" to c.getLong(size),
                    "sound" to sound,
                )
            }
        }
        return out
    }
}

/** The picture inside a song's file (ID3 APIC, an M4A's covr, a FLAC's), shrunk to [size] pixels a side as JPEG. */
object MusicArt {
    fun read(context: Context, path: String?, uri: String?, size: Int): ByteArray? {
        val retriever = android.media.MediaMetadataRetriever()
        try {
            when {
                path != null && java.io.File(path).canRead() -> retriever.setDataSource(path)
                uri != null -> retriever.setDataSource(context, android.net.Uri.parse(uri))
                else -> return null
            }
            val raw = retriever.embeddedPicture ?: return null
            if (size <= 0) return raw
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= size && bounds.outHeight / (sample * 2) >= size) sample *= 2
            val bitmap = android.graphics.BitmapFactory.decodeByteArray(
                raw, 0, raw.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return raw
            val out = java.io.ByteArrayOutputStream()
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, out)
            bitmap.recycle()
            return out.toByteArray()
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }
}
