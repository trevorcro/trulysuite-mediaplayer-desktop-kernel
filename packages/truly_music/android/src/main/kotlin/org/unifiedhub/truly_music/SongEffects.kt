package org.unifiedhub.truly_music

import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer

/** The phone's equalizer and a loudness boost ("Amplify") on one player's audio session. */
class SongEffects(private val session: Int) {
    var equalizer: Equalizer? = null
        private set
    private var loudness: LoudnessEnhancer? = null

    fun apply(on: Boolean, levels: List<Int>, amplifyMb: Int) {
        try {
            val eq = equalizer ?: Equalizer(0, session).also { equalizer = it }
            if (on) {
                levels.forEachIndexed { band, level ->
                    if (band < eq.numberOfBands) eq.setBandLevel(band.toShort(), level.toShort())
                }
            }
            eq.enabled = on
        } catch (_: Exception) {
            // No equalizer on this phone: the music plays as it is.
        }
        try {
            val boost = loudness ?: LoudnessEnhancer(session).also { loudness = it }
            boost.setTargetGain(amplifyMb)
            boost.enabled = amplifyMb > 0
        } catch (_: Exception) {
            // No loudness effect on this phone.
        }
    }

    fun release() {
        try { equalizer?.release() } catch (_: Exception) {}
        try { loudness?.release() } catch (_: Exception) {}
        equalizer = null
        loudness = null
    }
}
