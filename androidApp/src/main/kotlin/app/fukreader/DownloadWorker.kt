package app.fukreader

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.fukreader.engine.library.OfflineState
import kotlinx.coroutines.flow.first

/** Keeps the app alive while issues download, and continues when the network returns. */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        val note = NotificationCompat.Builder(applicationContext, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("Downloading comics").setProgress(0, 0, true).setOngoing(true).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(1, note)
    }

    override suspend fun doWork(): Result {
        runCatching { setForeground(getForegroundInfo()) } // not allowed from the background; the work still runs
        val engine = (applicationContext as ReaderApp).engine
        engine.downloads.resume()
        engine.downloads.active.first { !it }
        val waiting = engine.store.library.first { it.loaded }.issues.any { it.offline == OfflineState.QUEUED }
        return if (waiting) Result.retry() else Result.success()
    }

    companion object {
        private const val CHANNEL = "downloads"
        fun start(context: Context) {
            val work = OneTimeWorkRequestBuilder<DownloadWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork("downloads", ExistingWorkPolicy.KEEP, work)
        }
    }
}
