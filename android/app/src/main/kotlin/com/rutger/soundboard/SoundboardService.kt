package com.rutger.soundboard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat

private const val TAG = "Service"

/**
 * Foreground service that owns the BLE connection and audio playback.
 *
 * Because it runs in the foreground (with an ongoing notification), the
 * soundboard keeps working while the phone is used normally, screen off, or the
 * app UI is closed. The persistent notification shows the connection state and
 * the last button that was pressed.
 */
class SoundboardService : Service() {

    private lateinit var prefs: SharedPreferences
    private lateinit var audioPlayer: AudioPlayer
    private lateinit var bleManager: BleManager
    private lateinit var batteryHistory: BatteryHistory
    private val handler = Handler(Looper.getMainLooper())

    // Battery Level and Battery (raw) arrive as two separate notifications (or
    // reads). Collect both, then record one combined sample.
    private var batteryPercent: Int? = null
    private var batteryMillivolts: Int? = null
    private var batteryCharging = 0
    private val commitBattery = Runnable { commitBatteryReading() }

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        AppLog.i(TAG, "Service created")
        prefs = getSharedPreferences("soundboard_prefs", Context.MODE_PRIVATE)
        audioPlayer = AudioPlayer()
        reloadSlots()
        batteryHistory = BatteryHistory(this)
        SoundboardState.batterySession.value = batteryHistory.load()

        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())

        bleManager = BleManager(
            context = this,
            onButtonPressed = { index ->
                onButtonPressed(index)
                countPress()
            },
            onConnectionStateChanged = { connected ->
                AppLog.i(TAG, "Connected: $connected")
                SoundboardState.bleConnected.value = connected
                if (!connected) clearBattery()
                updateNotification()
            },
            onBatteryLevel = { percent ->
                batteryPercent = percent
                scheduleBatteryCommit()
            },
            onBatteryRaw = { millivolts, charging ->
                batteryMillivolts = millivolts
                batteryCharging = charging
                scheduleBatteryCommit()
            },
        )
        bleManager.scanNow()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> {
                val index = intent.getIntExtra(EXTRA_INDEX, -1)
                onButtonPressed(index)
            }
            ACTION_STOP -> audioPlayer.stop()
            ACTION_RELOAD -> reloadSlots()
            // Opening the app lands here, so it doubles as a manual retry.
            null -> bleManager.scanNow()
        }
        // Restart if killed by the system so the connection self-heals.
        return START_STICKY
    }

    private fun onButtonPressed(index: Int) {
        if (index !in BUTTON_IDS) return
        // First, so nothing below delays the sound.
        audioPlayer.play(index)
        SoundboardState.lastButton.value = index
        SoundboardState.lastPressAt.value = SystemClock.elapsedRealtime()
        SoundboardState.activeButton.value = index
        updateNotification()

        // Clear the transient "active" highlight after a short delay.
        handler.postDelayed({
            if (SoundboardState.activeButton.value == index) {
                SoundboardState.activeButton.value = null
            }
        }, 300)
    }

    /** Physical presses since the last charge, for the nerd stats. */
    private fun countPress() {
        updateSession(SoundboardState.batterySession.value.withPress())
    }

    private fun scheduleBatteryCommit() {
        handler.removeCallbacks(commitBattery)
        handler.postDelayed(commitBattery, BATTERY_COMMIT_DELAY_MS)
    }

    private fun commitBatteryReading() {
        // Battery Level is the one that matters; without it there's no sample.
        val percent = batteryPercent ?: return
        AppLog.i(TAG, "Battery sample: $percent %, ${batteryMillivolts ?: "-"} mV, charging $batteryCharging")
        SoundboardState.battery.value = BatteryReading(percent, batteryMillivolts, batteryCharging)
        updateSession(
            SoundboardState.batterySession.value.withSample(
                BatterySample(System.currentTimeMillis(), percent, batteryMillivolts),
            ),
        )
        updateNotification()
    }

    private fun updateSession(session: BatterySession) {
        SoundboardState.batterySession.value = session
        batteryHistory.save(session)
    }

    private fun clearBattery() {
        handler.removeCallbacks(commitBattery)
        batteryPercent = null
        batteryMillivolts = null
        batteryCharging = 0
        SoundboardState.battery.value = null
    }

    /** (Re)prepare the MediaPlayers for all configured slots from prefs. */
    private fun reloadSlots() {
        for (i in BUTTON_IDS) {
            val uriStr = prefs.getString("uri_$i", null)
            if (uriStr != null) {
                audioPlayer.preload(this, i, Uri.parse(uriStr))
            } else {
                audioPlayer.clear(i)
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Soundboard",
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = "Keeps the soundboard connection alive" }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val connected = SoundboardState.bleConnected.value
        val last = SoundboardState.lastButton.value

        val battery = SoundboardState.battery.value

        val status = if (connected) "Soundboard connected" else "Reconnecting…"
        val batteryText = battery?.let {
            " • Battery ${it.percent}%" + if (it.percent < LOW_BATTERY_PERCENT) " (low!)" else ""
        } ?: ""
        val lastText = last?.let { " • Last: button ${buttonLabel(it)}" } ?: ""

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Soundboard")
            .setContentText(status + batteryText + lastText)
            .setSmallIcon(R.drawable.ic_stat_soundboard)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIF_ID, buildNotification())
    }

    override fun onDestroy() {
        super.onDestroy()
        AppLog.i(TAG, "Service destroyed")
        handler.removeCallbacksAndMessages(null)
        bleManager.disconnect()
        audioPlayer.release()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "soundboard_service"
        private const val NOTIF_ID = 1
        const val ACTION_PLAY = "com.rutger.soundboard.action.PLAY"
        const val ACTION_STOP = "com.rutger.soundboard.action.STOP"
        const val ACTION_RELOAD = "com.rutger.soundboard.action.RELOAD"
        const val EXTRA_INDEX = "index"
        private const val BATTERY_COMMIT_DELAY_MS = 300L

        /** Start the service in the foreground (safe to call repeatedly). */
        fun start(context: Context) {
            send(context, Intent(context, SoundboardService::class.java))
        }

        /** Ask the service to (re)preload all slots from prefs. */
        fun reload(context: Context) {
            send(context, Intent(context, SoundboardService::class.java).apply {
                action = ACTION_RELOAD
            })
        }

        /** Ask the service to play the audio configured for [index]. */
        fun play(context: Context, index: Int) {
            send(context, Intent(context, SoundboardService::class.java).apply {
                action = ACTION_PLAY
                putExtra(EXTRA_INDEX, index)
            })
        }

        fun stop(context: Context) {
            send(context, Intent(context, SoundboardService::class.java).apply {
                action = ACTION_STOP
            })
        }

        // Android 14+ throws when a connectedDevice foreground service starts
        // without the Bluetooth permission, so wait until it has been granted.
        private fun send(context: Context, intent: Intent) {
            if (!hasBlePermissions(context)) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
