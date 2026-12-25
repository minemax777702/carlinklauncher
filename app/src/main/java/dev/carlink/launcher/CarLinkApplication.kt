package dev.carlink.launcher

import android.app.Application
import android.media.AudioManager
import android.util.Log

class CarLinkApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val preferences = getSharedPreferences("wireless", MODE_PRIVATE)
        if (!preferences.getBoolean("pcmMuteRecoveryPending", false)) return

        runCatching {
            val audioManager = getSystemService(AudioManager::class.java)
            val stream = AudioManager.STREAM_MUSIC
            if (audioManager.isStreamMute(stream)) {
                audioManager.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
            }
            if (!audioManager.isStreamMute(stream)) {
                preferences.edit().remove("pcmMuteRecoveryPending").commit()
                Log.i("CarLinkAudio", "Recovered media mute after interrupted capture")
            }
        }.onFailure {
            Log.w("CarLinkAudio", "Could not recover media mute", it)
        }
    }
}
