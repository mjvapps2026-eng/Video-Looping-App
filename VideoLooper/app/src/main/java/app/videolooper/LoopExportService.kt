package app.videolooper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/** Runs the export, so it carries on when the user leaves the app or the screen turns off. */
class LoopExportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var lastNotified = ""

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            job?.cancel()
            if (job == null) stopSelf()
            return START_NOT_STICKY
        }
        notifications().createNotificationChannel(
            NotificationChannel(CHANNEL, "Export progress", NotificationManager.IMPORTANCE_LOW),
        )
        startForeground(
            NOTIFICATION_ID, progressNotification("Starting", 0f), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        val source = intent?.data
        if (source == null || job != null) {
            if (job == null) stopSelf()
            return START_NOT_STICKY
        }
        val options = ExportOptions(
            intent.getIntExtra(EXTRA_SECONDS, 60),
            intent.getIntExtra(EXTRA_SHORT_SIDE, 1080),
            intent.getBooleanExtra(EXTRA_AUDIO, true),
        )
        job = scope.launch { run(source, options) }
        return START_NOT_STICKY
    }

    private suspend fun run(source: Uri, options: ExportOptions) {
        val wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VideoLooper:export")
        wakeLock.acquire(6 * 3600 * 1000L)
        try {
            publish(LoopExporter(applicationContext).export(source, options, ::publish))
        } catch (e: CancellationException) {
            publish(ExportStatus.Idle)
            throw e
        } catch (e: Exception) {
            Log.e("VideoLooper", "Export failed", e)
            val message = when (e) {
                is IOException -> e.message
                is SecurityException -> "Access to the video was lost. Please choose it again."
                else -> null
            }
            publish(ExportStatus.Failed(message ?: "Something went wrong during the export."))
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun publish(status: ExportStatus) {
        mutableStatus.value = status
        val (text, progress) = when (status) {
            is ExportStatus.Encoding -> "Preparing the loop" to status.progress
            is ExportStatus.Saving -> "Saving the video" to status.progress
            else -> return
        }
        // Android drops notification updates that come too fast, so only send real changes.
        val shown = "$text ${(progress * 100).toInt()}"
        if (shown == lastNotified) return
        lastNotified = shown
        notifications().notify(NOTIFICATION_ID, progressNotification(text, progress))
    }

    private fun progressNotification(text: String, progress: Float): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val cancel = PendingIntent.getService(this, 1, cancelIntent(this), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(text)
            .setProgress(100, (progress * 100).toInt(), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Cancel", cancel).build())
            .build()
    }

    private fun notifications() = getSystemService(NotificationManager::class.java)

    /** Android 15 and later limit how long this kind of service may run. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        job?.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_CANCEL = "app.videolooper.CANCEL"
        private const val EXTRA_SECONDS = "seconds"
        private const val EXTRA_SHORT_SIDE = "shortSide"
        private const val EXTRA_AUDIO = "audio"
        private const val CHANNEL = "export"
        private const val NOTIFICATION_ID = 1

        private val mutableStatus = MutableStateFlow<ExportStatus>(ExportStatus.Idle)
        val status: StateFlow<ExportStatus> = mutableStatus.asStateFlow()

        fun start(context: Context, source: Uri, options: ExportOptions) {
            context.startForegroundService(
                Intent(context, LoopExportService::class.java)
                    .setData(source)
                    .putExtra(EXTRA_SECONDS, options.durationSeconds)
                    .putExtra(EXTRA_SHORT_SIDE, options.maxShortSide)
                    .putExtra(EXTRA_AUDIO, options.keepAudio),
            )
        }

        fun cancel(context: Context) {
            context.startService(cancelIntent(context))
        }

        fun clearResult() {
            if (!mutableStatus.value.isRunning) mutableStatus.value = ExportStatus.Idle
        }

        private fun cancelIntent(context: Context) =
            Intent(context, LoopExportService::class.java).setAction(ACTION_CANCEL)
    }
}
