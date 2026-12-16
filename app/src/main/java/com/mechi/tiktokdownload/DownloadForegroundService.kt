package com.mechi.tiktokdownload

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

class DownloadForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(this)
        when (intent?.action) {
            ACTION_START -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "MeChi Save indiriyor"
                val notification = buildProgressNotification(this, title, 0, "Başlatılıyor...")
                val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            }

            ACTION_UPDATE -> {
                val pct = intent.getIntExtra(EXTRA_PERCENT, 0)
                val text = intent.getStringExtra(EXTRA_TEXT) ?: "İndiriliyor..."
                val manager = getSystemService(NotificationManager::class.java)
                manager.notify(NOTIFICATION_ID, buildProgressNotification(this, "MeChi Save", pct, text))
            }

            ACTION_FINISH -> {
                val msg = intent.getStringExtra(EXTRA_TEXT) ?: "İndirme tamamlandı"
                val isError = intent.getBooleanExtra(EXTRA_IS_ERROR, false)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                val manager = getSystemService(NotificationManager::class.java)
                val doneNotification = NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(if (isError) "MeChi Save - Hata" else "MeChi Save")
                    .setContentText(msg)
                    .setContentIntent(createContentIntent(this))
                    .setAutoCancel(true)
                    .build()
                manager.notify(DONE_NOTIFICATION_ID, doneNotification)
                stopSelf()
            }

            ACTION_STOP -> {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL_ID = "mechi_downloads"
        private const val NOTIFICATION_ID = 1001
        private const val DONE_NOTIFICATION_ID = 1002

        private const val ACTION_START = "com.mechi.tiktokdownload.action.START"
        private const val ACTION_UPDATE = "com.mechi.tiktokdownload.action.UPDATE"
        private const val ACTION_FINISH = "com.mechi.tiktokdownload.action.FINISH"
        private const val ACTION_STOP = "com.mechi.tiktokdownload.action.STOP"

        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_PERCENT = "extra_percent"
        private const val EXTRA_TEXT = "extra_text"
        private const val EXTRA_IS_ERROR = "extra_is_error"

        fun start(context: Context, title: String) {
            runCatching {
                val i = Intent(context, DownloadForegroundService::class.java).apply {
                    action = ACTION_START
                    putExtra(EXTRA_TITLE, title)
                }
                ContextCompat.startForegroundService(context, i)
            }
        }

        fun updateProgress(context: Context, percent: Int, text: String) {
            runCatching {
                val i = Intent(context, DownloadForegroundService::class.java).apply {
                    action = ACTION_UPDATE
                    putExtra(EXTRA_PERCENT, percent)
                    putExtra(EXTRA_TEXT, text)
                }
                context.startService(i)
            }
        }

        fun finish(context: Context, message: String, isError: Boolean = false) {
            runCatching {
                val i = Intent(context, DownloadForegroundService::class.java).apply {
                    action = ACTION_FINISH
                    putExtra(EXTRA_TEXT, message)
                    putExtra(EXTRA_IS_ERROR, isError)
                }
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            runCatching {
                val i = Intent(context, DownloadForegroundService::class.java).apply {
                    action = ACTION_STOP
                }
                context.startService(i)
            }
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(NotificationManager::class.java)
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "İndirmeler",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "MeChi Save indirme durumu bildirimleri"
                }
                manager.createNotificationChannel(channel)
            }
        }

        private fun createContentIntent(context: Context): PendingIntent {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            return PendingIntent.getActivity(
                context,
                0,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun buildProgressNotification(
            context: Context,
            title: String,
            percent: Int,
            text: String
        ) = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, percent.coerceIn(0, 100), percent <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(createContentIntent(context))
            .build()
    }
}
