package org.unifiedhub.truly_music

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.PluginRegistry

/**
 * The music player's Android side as a plugin of its own (the user asked,
 * 2026-10-21: the music player as a library, packages/truly_music, used by
 * Truly Suite Media Player and, later, All In One). What All In One's
 * MainActivity does for it is done here: the channel is made with the
 * activity once one is attached, and Android's answers (a delete's
 * consent, a permission question) are passed to it.
 *
 *   trulysuite/music   MusicChannel.kt (the songs), MusicPlayback.kt (the
 *                      player), MusicService.kt (the notification)
 *
 * The same channel name and calls as All In One's, so the Dart is
 * unchanged. An app must not register both this plugin and its own copy.
 */
class TrulyMusicPlugin :
    FlutterPlugin,
    ActivityAware,
    PluginRegistry.ActivityResultListener,
    PluginRegistry.RequestPermissionsResultListener,
    PluginRegistry.NewIntentListener {

    private var messenger: BinaryMessenger? = null
    private var binding: ActivityPluginBinding? = null
    private var permissions: Permissions? = null
    private var openings: MusicOpenings? = null

    override fun onAttachedToEngine(engine: FlutterPlugin.FlutterPluginBinding) {
        messenger = engine.binaryMessenger
        // A fresh start: a Do Not Disturb hold a killed run left on goes.
        MusicPlayback.tidy(engine.applicationContext)
    }

    override fun onDetachedFromEngine(engine: FlutterPlugin.FlutterPluginBinding) {
        messenger = null
        // Dart is gone: the notification's buttons work the player
        // themselves (MusicService.send), never a channel to a dead engine.
        MusicPlayback.channel = null
        // A new engine's Dart asks for the opening file itself.
        MusicOpenings.taken = false
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) = attach(binding)

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) = attach(binding)

    override fun onDetachedFromActivityForConfigChanges() = detach()

    override fun onDetachedFromActivity() = detach()

    private fun attach(binding: ActivityPluginBinding) {
        this.binding = binding
        binding.addActivityResultListener(this)
        binding.addRequestPermissionsResultListener(this)
        binding.addOnNewIntentListener(this)
        val messenger = messenger ?: return
        val asks = Permissions(binding.activity).also { permissions = it }
        // The phone's songs, the player and its notification.
        MusicChannel(binding.activity) { wanted, then -> asks.withPermissions(wanted, then) }
            .register(messenger)
        // Songs and videos opened from other apps (MusicOpenings.kt).
        openings?.dispose()
        openings = MusicOpenings(binding.activity, messenger)
    }

    private fun detach() {
        binding?.removeActivityResultListener(this)
        binding?.removeRequestPermissionsResultListener(this)
        binding?.removeOnNewIntentListener(this)
        binding = null
        permissions = null
    }

    override fun onNewIntent(intent: Intent): Boolean = openings?.onNewIntent(intent) ?: false

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean =
        MusicDeletes.onActivityResult(requestCode, resultCode)

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ): Boolean = this.permissions?.onResult(requestCode) ?: false
}

/**
 * Android's permission question for the channel, one at a time, as All In
 * One's PhoneChannel.withPermissions: [then] runs once it is answered (or
 * at once, when everything is allowed already); the caller checks what was
 * granted.
 */
internal class Permissions(private val activity: Activity) {
    companion object {
        const val CODE = 7432
    }

    private var pending: (() -> Unit)? = null

    fun withPermissions(wanted: Array<String>, then: () -> Unit) {
        val askable = wanted.filter {
            ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED
        }
        if (askable.isEmpty() || pending != null) {
            then()
            return
        }
        pending = then
        ActivityCompat.requestPermissions(activity, askable.toTypedArray(), CODE)
    }

    /** True when the answer was ours. */
    fun onResult(requestCode: Int): Boolean {
        if (requestCode != CODE) return false
        val waiting = pending
        pending = null
        waiting?.invoke()
        return true
    }
}
