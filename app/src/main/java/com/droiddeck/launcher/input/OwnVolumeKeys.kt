package com.droiddeck.launcher.input

import android.content.Context
import android.media.AudioManager
import android.util.Log
import android.view.KeyEvent
import com.droiddeck.launcher.session.SessionPrefs

// On the AYN Thor a volume press past either end of Android's media volume moves the firmware's Bottom Screen
// volume, which then scales DroidDeck's game audio. While a session runs, DroidDeck keeps its own game volume
// instead and leaves Android's media volume away from its ends.
object OwnVolumeKeys {
    private const val TAG = "OwnVolumeKeys"

    @Volatile var level: Int = -1
        private set
    @Volatile var muted: Boolean = false
        private set
    @Volatile var maximum: Int = 15
        private set
    @Volatile var listener: (() -> Unit)? = null

    fun active(context: Context): Boolean = SessionPrefs.ownVolume(context) && SessionPrefs.ownVolumeDefault

    fun ensureLevel(context: Context) {
        if (level >= 0) return
        val audio = context.getSystemService(AudioManager::class.java)
        maximum = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val saved = SessionPrefs.gameVolume(context)
        level = (if (saved >= 0) saved else audio.getStreamVolume(AudioManager.STREAM_MUSIC)).coerceIn(0, maximum)
        parkMedia(audio)
    }

    // Returns true when the key was taken; onChange gets the new level for the on-screen indicator.
    fun onKey(context: Context, event: KeyEvent, onChange: (Int, Int, Boolean) -> Unit): Boolean {
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_MUTE) return false
        if (event.action != KeyEvent.ACTION_DOWN) return event.action == KeyEvent.ACTION_UP
        ensureLevel(context)
        val audio = context.getSystemService(AudioManager::class.java)
        when (code) {
            KeyEvent.KEYCODE_VOLUME_UP -> { if (muted) muted = false else level = (level + 1).coerceAtMost(maximum) }
            KeyEvent.KEYCODE_VOLUME_DOWN -> { level = (level - 1).coerceAtLeast(0) }
            KeyEvent.KEYCODE_VOLUME_MUTE -> { if (event.repeatCount == 0) muted = !muted }
        }
        SessionPrefs.setGameVolume(context, level)
        parkMedia(audio)
        Log.i(TAG, "game volume $level/$maximum muted=$muted (key ${KeyEvent.keyCodeToString(code)} repeat=${event.repeatCount}), " +
            "Android media volume ${audio.getStreamVolume(AudioManager.STREAM_MUSIC)}")
        listener?.invoke()
        onChange(level, maximum, muted)
        return true
    }

    // Steam's volume slider on the Linux side; the sink only ever sees full volume while DroidDeck keeps its own.
    fun setFromLinux(context: Context, requested: Int? = null, mute: Boolean? = null) {
        ensureLevel(context)
        if (requested != null) level = requested.coerceIn(0, maximum)
        if (mute != null) muted = mute
        SessionPrefs.setGameVolume(context, level)
        Log.i(TAG, "game volume $level/$maximum muted=$muted (asked by the Linux side)")
        listener?.invoke()
    }

    private fun parkMedia(audio: AudioManager) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (max < 2 || (now in 1 until max && !audio.isStreamMute(AudioManager.STREAM_MUSIC))) return
        try {
            if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, max / 2, 0)
            Log.i(TAG, "Android media volume was $now/$max, parked at ${max / 2}")
        } catch (e: Exception) {
            Log.w(TAG, "Could not park Android media volume", e)
        }
    }
}
