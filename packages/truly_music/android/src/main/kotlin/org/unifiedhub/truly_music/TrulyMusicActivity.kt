package org.unifiedhub.truly_music

import android.content.Context
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.FlutterEngineCache

/**
 * The activity of an app whose music plays on with the app closed (the
 * user, 2026-11-22: a song played, the Media Player closed, and the
 * notification's and quick settings' Pause did nothing). The song's queue
 * and player state are Dart's (music_player.dart); a plain FlutterActivity
 * destroys its engine with itself, so once it was closed (backed out of,
 * swiped from recents) the music kept playing in MusicPlayback while every
 * button went to a channel nobody answered.
 *
 * Here the engine belongs to the process, not the window: kept while a
 * song is loaded, playing or paused, so the notification, the lock screen,
 * headphones and quick settings' media card go on working the whole queue
 * (next, previous, the end of a song), and opening the app again shows the
 * player where it was. With nothing loaded it is destroyed with the window
 * as before. An app's MainActivity extends this instead of FlutterActivity.
 */
open class TrulyMusicActivity : FlutterActivity() {
    companion object {
        private const val ENGINE = "truly_music"
    }

    override fun provideFlutterEngine(context: Context): FlutterEngine {
        val cache = FlutterEngineCache.getInstance()
        cache.get(ENGINE)?.let { return it }
        // Plugins registered by the engine itself (GeneratedPluginRegistrant);
        // Dart is started by the activity on its first run, as usual.
        return FlutterEngine(context.applicationContext).also { cache.put(ENGINE, it) }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isChangingConfigurations || MusicPlayback.loaded) return
        // Nothing to play on: the engine goes with the window, as before.
        val cache = FlutterEngineCache.getInstance()
        cache.get(ENGINE)?.let {
            cache.remove(ENGINE)
            it.destroy()
        }
    }
}
