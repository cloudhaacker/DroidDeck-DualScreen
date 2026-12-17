package com.droiddeck.launcher.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.database.ContentObserver
import android.media.AudioManager
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.droiddeck.launcher.core.SessionPart
import com.droiddeck.launcher.R
import com.droiddeck.launcher.session.SessionHdr
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.session.SessionState
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONObject
import kotlin.math.roundToInt

class DeviceControlsComponent(context: Context, root: File, private val activityVisible: () -> Boolean = { false }) : SessionPart() {
    private val context = context.applicationContext
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val directory = directory(root)
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var permissionNotified = false
    private var previous = ""
    private var revision = 0L
    init { prepareBacklight(context, root) }
    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) { if (running) publish() }
    }
    private val volumeSteps = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { if (running) publishVolume() }
    }
    private val requests = object : FileObserver(directory.path, CLOSE_WRITE or MOVED_TO) {
        override fun onEvent(event: Int, path: String?) {
            if (path in REQUESTS) handler.post { if (running) consume() }
        }
    }
    private val refresh = object : Runnable {
        override fun run() {
            if (!running) return
            consume()
            if (permissionNotified && Settings.System.canWrite(context))
                context.getSystemService(NotificationManager::class.java).cancel(PERMISSION_NOTIFICATION)
            publish()
            handler.postDelayed(this, 250)
        }
    }

    private var lastVolumeState: String? = null

    private fun ownGain(level: Int, maximum: Int, muted: Boolean): Float? {
        if (!com.droiddeck.launcher.session.SessionPrefs.ownVolume(context)) return null
        if (muted || level <= 0) return 0f
        val db = if (android.os.Build.VERSION.SDK_INT >= 28)
            runCatching { audio.getStreamVolumeDb(AudioManager.STREAM_MUSIC, level, outputType()) }.getOrNull() else null
        // Android's speaker curve drops below -35 dB on the lowest steps, which a handheld speaker cannot
        // reproduce; keep each step at least on an even ramp from OWN_VOLUME_FLOOR_DB at step 1 to 0 dB.
        val floorDb = if (maximum <= 1) 0f else OWN_VOLUME_FLOOR_DB * (maximum - level) / (maximum - 1)
        val stepDb = if (db != null && db.isFinite()) maxOf(db, floorDb) else floorDb
        return Math.pow(10.0, stepDb / 20.0).toFloat().coerceIn(0f, 1f)
    }

    private fun outputType(): Int {
        val outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }.toSet()
        return listOf(
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
        ).firstOrNull { it in outputs } ?: android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    }

    private fun publishVolume() {
        try {
            directory.mkdirs()
            val own = com.droiddeck.launcher.input.OwnVolumeKeys
            val takeover = own.active(context)
            if (takeover) own.ensureLevel(context)
            val level = if (takeover) own.level else audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            val maximum = if (takeover) own.maximum else audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val muted = if (takeover) own.muted else audio.isStreamMute(AudioManager.STREAM_MUSIC)
            val gain = ownGain(level, maximum, muted)
            // With the keys taken, Linux sees a fixed full volume so Steam shows no volume overlay of its own; the gain carries the level.
            val shown = if (takeover && gain != null) "$maximum $maximum 0" else "$level $maximum ${if (muted) 1 else 0}"
            val state = shown + (gain?.let { " " + String.format(java.util.Locale.US, "%.6f", it) } ?: "")
            if (state != lastVolumeState) {
                lastVolumeState = state
                Log.i(TAG, "volume: Android media volume $level/$maximum muted=$muted" +
                    (gain?.let { ", DroidDeck applies gain $it itself" } ?: "") +
                    (if (takeover) " (DroidDeck game volume, keys taken)" else "") + ", published to Linux")
            }
            write("volume.state", "$state\n")
        } catch (e: Exception) {
            Log.w(TAG, "Could not publish Android volume", e)
        }
    }

    fun publish(force: Boolean = false) {
        publishVolume()
        try {
            directory.mkdirs()
            val value = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            write("backlight/droiddeck/brightness", "$value\n")
            write("backlight/droiddeck/actual_brightness", "$value\n")
            val controls = JSONObject().put("brightness", (value.coerceIn(1, 255) - 1) / 254.0)
                .put("brightnessWritable", Settings.System.canWrite(context))
            if (SessionState.hdrCapable) controls.put("hdr", SessionState.hdr)
            val state = controls.toString()
            if (force || state != previous) {
                write("state.json", JSONObject(state).put("revision", ++revision).toString())
                previous = state
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not publish Android controls", e)
        }
    }

    override fun start() {
        handler.post {
            REQUESTS.forEach {
                File(directory, it).delete()
                File(directory, "$it.processing").delete()
            }
            running = true
            permissionNotified = false
            com.droiddeck.launcher.input.OwnVolumeKeys.listener = { handler.post { if (running) publishVolume() } }
            context.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
            requests.startWatching()
            val volumeFilter = IntentFilter().apply {
                addAction(VOLUME_CHANGED_ACTION)
                addAction(STREAM_MUTE_CHANGED_ACTION)
            }
            if (android.os.Build.VERSION.SDK_INT >= 33)
                context.registerReceiver(volumeSteps, volumeFilter, null, handler, Context.RECEIVER_NOT_EXPORTED)
            else context.registerReceiver(volumeSteps, volumeFilter, null, handler)
            refresh.run()
        }
    }

    override fun stop() {
        handler.post {
            running = false
            handler.removeCallbacks(refresh)
            com.droiddeck.launcher.input.OwnVolumeKeys.listener = null
            com.droiddeck.launcher.input.OwnVolumeKeys.releaseMedia(context)
            requests.stopWatching()
            try { context.unregisterReceiver(volumeSteps) } catch (e: IllegalArgumentException) { }
            context.contentResolver.unregisterContentObserver(observer)
            context.getSystemService(NotificationManager::class.java).cancel(PERMISSION_NOTIFICATION)
        }
    }

    private fun consume() {
        for (name in REQUESTS) {
            val file = File(directory, name)
            if (!file.isFile) continue
            val claimed = File(directory, "$name.processing")
            try {
                Files.move(file.toPath(), claimed.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                if (claimed.length() > 64) continue
                val text = claimed.readText().trim()
                when (name) {
                    "brightness.request" -> text.toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..1f }?.let(::brightness)
                    "volume.request" -> text.toIntOrNull()?.let {
                        if (com.droiddeck.launcher.input.OwnVolumeKeys.active(context)) {
                            com.droiddeck.launcher.input.OwnVolumeKeys.setFromLinux(context, requested = it)
                            return@let
                        }
                        val before = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC,
                            it.coerceIn(0, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0)
                        Log.i(TAG, "volume: Linux asked for $it, Android media volume $before -> " + audio.getStreamVolume(AudioManager.STREAM_MUSIC))
                    }
                    "hdr.request" -> if (text == "0" || text == "1") {
                        SessionHdr.set(context, SessionPrefs.prefMode(SessionState.mode), text == "1")
                    }
                    "mute.request" -> if ((text == "0" || text == "1") && com.droiddeck.launcher.input.OwnVolumeKeys.active(context)) {
                        com.droiddeck.launcher.input.OwnVolumeKeys.setFromLinux(context, mute = text == "1")
                    } else if (text == "0" || text == "1") {
                        Log.i(TAG, "volume: Linux asked for mute $text")
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                            if (text == "1") AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not apply $name", e)
            } finally {
                publish(force = true)
                claimed.delete()
            }
        }
    }

    private fun brightness(value: Float) {
        if (!Settings.System.canWrite(context)) {
            if (!permissionNotified) {
                permissionNotified = true
                try {
                    val intent = Intent(context, com.droiddeck.launcher.FrontEndActivity::class.java)
                        .setAction(com.droiddeck.launcher.core.SteamIntegration.ACTION_SETUP)
                        .putExtra(com.droiddeck.launcher.core.SteamIntegration.EXTRA_FEATURE, "BRIGHTNESS")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    val manager = context.getSystemService(NotificationManager::class.java)
                    manager.createNotificationChannel(NotificationChannel(PERMISSION_CHANNEL,
                        context.getString(R.string.brightness_permission_title), NotificationManager.IMPORTANCE_DEFAULT))
                    val action = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
                    manager.notify(PERMISSION_NOTIFICATION, Notification.Builder(context, PERMISSION_CHANNEL)
                        .setSmallIcon(R.drawable.ic_stat_session)
                        .setContentTitle(context.getString(R.string.brightness_permission_title))
                        .setContentText(context.getString(R.string.brightness_permission_text))
                        .setContentIntent(action).setOnlyAlertOnce(true).setAutoCancel(true).build())
                    if (activityVisible()) android.widget.Toast.makeText(context, R.string.integration_brightness_needed,
                        android.widget.Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Log.w(TAG, "Could not open brightness permission", e)
                }
            }
            return
        }
        val level = 1 + (value * 254).roundToInt()
        try {
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, level)
        } catch (e: SecurityException) {
            Log.w(TAG, "Brightness permission was revoked", e)
        }
    }

    private fun write(name: String, text: String) {
        val file = File(directory, name)
        if (file.isFile && file.readText() == text) return
        val staged = File(directory, "$name.tmp")
        staged.writeText(text)
        Files.move(staged.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        private const val TAG = "DeviceControls"
        private const val OWN_VOLUME_FLOOR_DB = -30f
        private const val VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"
        private const val STREAM_MUTE_CHANGED_ACTION = "android.media.STREAM_MUTE_CHANGED_ACTION"
        private const val PERMISSION_CHANNEL = "brightness_permission"
        private const val PERMISSION_NOTIFICATION = 0x4442
        private val REQUESTS = setOf("brightness.request", "volume.request", "mute.request", "hdr.request")
        @JvmStatic fun directory(root: File) = File(root, "etc/droiddeck-device-controls")
        @JvmStatic fun prepareBacklight(context: Context, root: File): File {
            val base = File(directory(root), "backlight")
            val panel = File(base, "droiddeck").apply { mkdirs() }
            val value = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            for ((name, text) in mapOf("type" to "raw", "max_brightness" to "255", "brightness" to "$value",
                "actual_brightness" to "$value", "bl_power" to "0", "scale" to "linear")) {
                File(panel, name).writeText("$text\n")
            }
            return base
        }
    }
}
