package net.iegy.mofile.ops

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import net.iegy.mofile.MainActivity
import net.iegy.mofile.MoFileApp
import net.iegy.mofile.R
import net.iegy.mofile.storage.engine.LiveProgress

/**
 * dataSync foreground service for user-started copy/move. Shows progress with a Cancel action.
 * File names are hidden on the lock screen (public version without names). On Android 15+ the
 * system time limit triggers [onTimeout]: everything is cancelled at a safe point and the service stops.
 */
class FileOpsService : LifecycleService() {
    private var worker: Job? = null
    private val container get() = (application as MoFileApp).container

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.notif_channel_ops), NotificationManager.IMPORTANCE_LOW).apply {
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                    setShowBadge(false)
                },
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_CANCEL) {
            container.ops.cancelAll()
            return START_NOT_STICKY
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIF_ID, build(null), type)
        if (worker?.isActive != true) worker = lifecycleScope.launch { loop() }
        return START_NOT_STICKY
    }

    private suspend fun loop() {
        val progressJob = lifecycleScope.launch {
            container.engine.progress.sample(500).collect { map ->
                val id = container.ops.running ?: return@collect
                notifyProgress(build(map[id]))
            }
        }
        try {
            while (true) {
                val id = container.ops.next() ?: break
                notifyProgress(build(null))
                val r = try { container.engine.run(id) } finally { container.ops.finished() }
                container.ops.onResult(r)
            }
        } finally {
            progressJob.cancel()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun notifyProgress(n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
    }

    private fun build(p: LiveProgress?): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "ops").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, FileOpsService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = if (p == null) getString(R.string.notif_preparing)
        else getString(R.string.notif_progress_fmt, p.filesDone, p.totalFiles)
        val publicVersion = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_mofile)
            .setContentTitle(getString(R.string.notif_public))
            .build()
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_mofile)
            .setContentTitle(title)
            .setContentText(p?.currentName ?: "")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.cancel), cancel)
        val total = p?.totalBytes
        if (p != null && total != null && total > 0) {
            b.setProgress(1000, ((p.bytesDone.toDouble() / total) * 1000).toInt().coerceIn(0, 1000), false)
        } else if (p != null && p.totalFiles > 0) {
            b.setProgress(p.totalFiles, p.filesDone.coerceAtMost(p.totalFiles), false)
        } else b.setProgress(0, 0, true)
        return b.build()
    }

    /** Android 15+: the dataSync time budget ran out. Stop at a safe point now; state is already persisted per item. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        container.ops.cancelAll()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        const val CHANNEL = "ops"
        const val NOTIF_ID = 42
        const val ACTION_CANCEL = "net.iegy.mofile.CANCEL_OPS"
    }
}
