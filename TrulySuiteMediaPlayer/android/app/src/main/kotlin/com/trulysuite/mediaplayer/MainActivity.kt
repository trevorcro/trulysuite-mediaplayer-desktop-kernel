package com.trulysuite.mediaplayer

import org.unifiedhub.truly_music.TrulyMusicActivity

// truly_music's activity keeps the Flutter engine while a song is loaded,
// so the notification's and quick settings' controls go on working with
// the app closed (the user, 2026-11-22).
class MainActivity : TrulyMusicActivity()
