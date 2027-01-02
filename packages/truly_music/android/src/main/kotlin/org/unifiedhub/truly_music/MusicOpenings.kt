package org.unifiedhub.truly_music

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel

/**
 * A song or video another app opened with us (the user asked, 2026-11-14:
 * the Media Player in Android's "Open with" for mp3, mp4, avi, opus and the
 * rest). The app's manifest has the VIEW filters (any audio or video type); this
 * hands each such intent to Dart:
 *
 *   trulysuite/music_open
 *     take            -> the file the app was opened with, once, or null
 *     opened {..}     <- one opened while the app runs (singleTask)
 *   each {uri, name, mime}
 *
 * The uri is played as it is (the read grant came with the intent), never
 * copied. An activity brought back from recents carries the old intent
 * again, and is not taken twice.
 */
internal class MusicOpenings(private val activity: Activity, messenger: BinaryMessenger) {
    private val channel = MethodChannel(messenger, "trulysuite/music_open")
    private var pending: Map<String, String?>? = describe(activity.intent)

    init {
        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "take" -> {
                    taken = true
                    result.success(pending)
                    pending = null
                }
                else -> result.notImplemented()
            }
        }
        // A new window on an engine kept running (TrulyMusicActivity): its
        // Dart asked `take` long ago and will not again, so the file this
        // window was opened with is handed over as one opened meanwhile.
        val opened = pending
        if (taken && opened != null) {
            pending = null
            channel.invokeMethod("opened", opened)
        }
    }

    /** One opened while the app is running; true when it was ours. */
    fun onNewIntent(intent: Intent): Boolean {
        val opened = describe(intent) ?: return false
        channel.invokeMethod("opened", opened)
        return true
    }

    fun dispose() = channel.setMethodCallHandler(null)

    private fun describe(intent: Intent?): Map<String, String?>? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        val uri = intent.data ?: return null
        val mime = intent.type ?: activity.contentResolver.getType(uri)
        if (mime != null && !mime.startsWith("audio/") && !mime.startsWith("video/") &&
            mime !in OTHER_TYPES
        ) {
            return null
        }
        return mapOf("uri" to uri.toString(), "name" to nameOf(uri), "mime" to mime)
    }

    private fun nameOf(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return try {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: Exception) {
            null
        } ?: uri.lastPathSegment
    }

    companion object {
        /** Whether this engine's Dart has asked `take` (it does once, at start; cleared when the engine goes). */
        var taken = false

        /** The manifest's other types: Ogg (opus, vorbis) and Matroska. */
        val OTHER_TYPES = setOf("application/ogg", "application/x-ogg", "application/x-matroska")
    }
}
