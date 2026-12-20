package com.aaknitt.liveconsole

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Keeps the app a foreground "media playback" process while the console plays: the page's audio
 * and WebSocket carry on with the screen off. Holds a CPU wake lock and a Wi-Fi lock for the
 * same reason, and shows the notification Android requires, with Stop and Server actions.
 */
class PlaybackService : Service() {

    companion object {
        const val ACTION_STOP = "com.aaknitt.liveconsole.STOP"
        const val EXTRA_NAME = "name"
        private const val CHANNEL = "playback"
        private const val NOTIFICATION = 1
    }

    private var session: MediaSession? = null
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            MainActivity.current?.finishAndRemoveTask()
            stopSelf()
            return START_NOT_STICKY
        }
        start(intent?.getStringExtra(EXTRA_NAME) ?: "Live console")
        return START_NOT_STICKY
    }

    private fun start(name: String) {
        release() // started again for another instance: begin afresh under its name

        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW),
        )

        val s = MediaSession(this, "liveconsole").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onStop() = stopEverything()
                override fun onPause() = stopEverything()
            })
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_STOP or PlaybackState.ACTION_PAUSE)
                    .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                    .build(),
            )
            isActive = true
        }
        session = s

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val server = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_LIST, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, PlaybackService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle(name)
            .setContentText("Live console")
            .setContentIntent(open)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_preferences), "Instances", server,
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Stop", stop,
                ).build(),
            )
            .setStyle(Notification.MediaStyle().setMediaSession(s.sessionToken).setShowActionsInCompactView(1))
            .build()

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION, notification)
        }

        cpu = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "liveconsole:playback")
            .apply { acquire() }
        @Suppress("DEPRECATION")
        wifi = applicationContext.getSystemService(Context.WIFI_SERVICE).let { it as WifiManager }
            .createWifiLock(
                if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                "liveconsole:playback",
            )
            .apply { acquire() }
    }

    private fun stopEverything() {
        MainActivity.current?.finishAndRemoveTask()
        stopSelf()
    }

    private fun release() {
        session?.release()
        session = null
        cpu?.takeIf { it.isHeld }?.release()
        cpu = null
        wifi?.takeIf { it.isHeld }?.release()
        wifi = null
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }
}
