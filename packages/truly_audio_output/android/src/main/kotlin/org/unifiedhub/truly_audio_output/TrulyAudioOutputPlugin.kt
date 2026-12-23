package org.unifiedhub.truly_audio_output

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Where the sound plays (2026-12-22, the user: "Let user select where to
 * route to, do this on all platforms."): Android's own output switcher, the
 * one the media controls open, listing the phone's speaker, wired and
 * Bluetooth headphones, a car and cast devices, for THIS app's sound.
 *
 * Channel "trulysuite/audio_output", method "pick" answers what opened:
 *  - "switcher": Android 14+ MediaRouter2.showSystemOutputSwitcher(), or on
 *    Android 11 to 13 the System UI's output dialog (its broadcast, or on
 *    11 the Settings panel), both for this app's package;
 *  - "bluetooth": the phone's Bluetooth settings, where nothing else opens;
 *  - "none": nothing could be opened.
 * No permission.
 */
class TrulyAudioOutputPlugin : FlutterPlugin, ActivityAware, MethodChannel.MethodCallHandler {
    private var channel: MethodChannel? = null
    private var context: Context? = null
    private var activity: Activity? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        context = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, "trulysuite/audio_output").also {
            it.setMethodCallHandler(this)
        }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel?.setMethodCallHandler(null)
        channel = null
        context = null
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivityForConfigChanges() {
        activity = null
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivity() {
        activity = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "pick" -> result.success(pick())
            else -> result.notImplemented()
        }
    }

    private fun pick(): String {
        val app = context ?: return "none"
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                if (MediaRouter2.getInstance(app).showSystemOutputSwitcher()) return "switcher"
            } catch (_: Throwable) {
                // A phone maker's build without it: the older ways below.
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                val intent = Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG")
                    .setPackage("com.android.systemui")
                    .putExtra("package_name", app.packageName)
                app.sendBroadcast(intent)
                return "switcher"
            } catch (_: Throwable) {
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val panel = Intent("com.android.settings.panel.action.MEDIA_OUTPUT")
                .putExtra("com.android.settings.panel.extra.PACKAGE_NAME", app.packageName)
            if (start(app, panel)) return "switcher"
        }
        return if (start(app, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))) "bluetooth" else "none"
    }

    private fun start(app: Context, intent: Intent): Boolean {
        val from = activity
        return try {
            if (from != null) {
                from.startActivity(intent)
            } else {
                app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            true
        } catch (_: Throwable) {
            false
        }
    }
}
