package jp.solutus.skydiveremote.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import jp.solutus.skydiveremote.MainActivity
import jp.solutus.skydiveremote.R
import jp.solutus.skydiveremote.SkydiveApplication

/**
 * Keeps the Skydive Remote WebSocket and audio playback session alive when the phone screen
 * turns off, another app is in the foreground, or Android Auto / AARE projection is running.
 */
class SkydiveForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "skydive_remote_session"
        private const val NOTIFICATION_ID = 8787
        private const val ACTION_START_OR_UPDATE = "jp.solutus.skydiveremote.action.START_OR_UPDATE"
        private const val ACTION_DISCONNECT = "jp.solutus.skydiveremote.action.DISCONNECT"
        private const val EXTRA_STATUS_TITLE = "extra_status_title"
        private const val EXTRA_STATUS_BODY = "extra_status_body"

        fun startOrUpdate(context: Context, title: String, body: String) {
            val intent = Intent(context, SkydiveForegroundService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_STATUS_TITLE, title)
                putExtra(EXTRA_STATUS_BODY, body)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
                // Android 12+ background start restrictions: service will start next time foregrounded
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, SkydiveForegroundService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            (application as? SkydiveApplication)?.sessionRepository?.disconnect()
            stopSelf()
            return START_NOT_STICKY
        }

        val title = intent?.getStringExtra(EXTRA_STATUS_TITLE) ?: getString(R.string.app_name)
        val body = intent?.getStringExtra(EXTRA_STATUS_BODY) ?: "MacBook リモートセッション維持中"
        val notification = buildNotification(title, body)
        promoteToForeground(notification)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val hasMicPerm = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            val fullType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMicPerm) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            }

            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fullType)
            } catch (_: SecurityException) {
                // Fallback on Android 14+ if microphone FGS type isn't currently eligible from background
                runCatching {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    )
                }
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(title: String, body: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disconnectIntent = Intent(this, SkydiveForegroundService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPending = PendingIntent.getService(
            this,
            1,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_car_mic)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "切断", disconnectPending)
            .build()
    }

    private fun ensureChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Skydive Remote 接続維持",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "画面オフ時や車載投影中の MacBook 接続・音声セッションを維持します"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}
