package com.videograbber.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedQueue

/** Foreground service: keeps downloads alive when the app is in the background / screen is off. */
class DownloadService : Service() {

    companion object {
        const val ACTION_CANCEL = "com.videograbber.app.CANCEL"
        private const val EXTRA_URLS = "urls"
        private const val EXTRA_REF = "ref"
        private const val EXTRA_COURSE = "course"
        private const val EXTRA_FILES = "files"
        private const val CH = "vg_downloads"
        private const val NID = 1

        /** Quality / format / playlist options are read from the saved settings when the job starts. */
        fun start(
            ctx: Context, urls: List<String>, referer: String?,
            course: Boolean = false, files: List<String> = emptyList()
        ) {
            val i = Intent(ctx, DownloadService::class.java)
                .putStringArrayListExtra(EXTRA_URLS, ArrayList(urls))
                .putStringArrayListExtra(EXTRA_FILES, ArrayList(files))
                .putExtra(EXTRA_REF, referer)
                .putExtra(EXTRA_COURSE, course)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun cancel(ctx: Context) {
            ctx.startService(Intent(ctx, DownloadService::class.java).setAction(ACTION_CANCEL))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = ConcurrentLinkedQueue<Downloader.Req>()
    private var worker: Job? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            queue.clear()
            Downloader.cancel()
            return START_NOT_STICKY
        }
        ensureChannel()
        ServiceCompat.startForeground(
            this, NID, buildNotif("Starting…", 0),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
        val urls = intent?.getStringArrayListExtra(EXTRA_URLS).orEmpty()
        val files = intent?.getStringArrayListExtra(EXTRA_FILES).orEmpty()
        val ref = intent?.getStringExtra(EXTRA_REF)
        val course = intent?.getBooleanExtra(EXTRA_COURSE, false) ?: false
        val prefs = getSharedPreferences("vg", MODE_PRIVATE)
        val h = prefs.getInt("height", 720)
        val mode = prefs.getString("mode", "video") ?: "video"
        val playlist = course || prefs.getBoolean("playlist", false)
        urls.forEachIndexed { idx, u ->
            // extra documents travel with the first link only
            queue.add(Downloader.Req(u, h, ref, mode, playlist, course, if (idx == 0) files else emptyList()))
        }
        if (worker?.isActive != true) worker = scope.launch { runQueue() }
        return START_NOT_STICKY
    }

    private suspend fun runQueue() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vg:download").apply { acquire(6 * 60 * 60 * 1000L) }
        val nm = getSystemService(NotificationManager::class.java)
        val notifier = scope.launch {
            DownloadState.state.collect { s ->
                nm.notify(NID, buildNotif(s.status, s.progress))
                delay(1000)
            }
        }
        DownloadState.state.update { it.copy(running = true, progress = 0, status = "Starting…") }
        var ok = 0
        var fail = 0
        try {
            while (true) {
                val req = queue.poll() ?: break
                Downloader.cancelRequested = false
                DownloadState.log("▶ ${req.url}")
                when (val o = Downloader.download(applicationContext, req)) {
                    is Downloader.Outcome.Ok -> {
                        ok++
                        DownloadState.log("✔ Saved ${o.count} file(s)")
                        o.warnings.forEach { DownloadState.log("⚠ $it") }
                    }
                    is Downloader.Outcome.Fail -> { fail++; DownloadState.log("✘ ${o.reason}") }
                }
            }
        } finally {
            notifier.cancel()
            wake?.let { if (it.isHeld) it.release() }
            val msg = "Finished: $ok saved, $fail failed"
            DownloadState.state.update {
                it.copy(running = false, progress = if (ok > 0 && fail == 0) 100 else it.progress, status = msg)
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            nm.notify(NID + 1, finalNotif(msg))
            stopSelf()
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "Downloads", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun buildNotif(text: String, p: Int): Notification {
        val cancel = PendingIntent.getService(
            this, 0, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Video Grabber")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, p, p <= 0)
            .setContentIntent(open)
            .addAction(0, "Cancel", cancel)
            .build()
    }

    private fun finalNotif(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Video Grabber")
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
    }

    override fun onDestroy() {
        scope.coroutineContext[Job]?.cancel()
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}
