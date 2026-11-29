package com.ttapp.integration

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ttapp.R
import com.ttapp.MainActivity
import com.ttapp.TTApplication
import com.ttapp.domain.TimeMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object TrackerNotification {
    const val CHANNEL = "tracking_state"
    const val TRACKING_ID = 20
    private val updates = Mutex()
    private var revision = 0L

    fun channel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(
            CHANNEL, "Time tracker", NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Optional session status without a ticking chronometer"
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
    }

    private fun allowed(context: Context) =
        Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    suspend fun sync(context: Context) = withContext(Dispatchers.IO) {
        updates.withLock {
            revision++
            render(context)
        }
    }

    suspend fun showElapsed(context: Context) = withContext(Dispatchers.IO) {
        val shownRevision = updates.withLock {
            revision++
            render(context, revealElapsed = true)
            revision
        }
        delay(3000)
        updates.withLock {
            if (revision == shownRevision) render(context)
        }
    }

    private suspend fun render(context: Context, revealElapsed: Boolean = false) {
        channel(context)
        val manager = NotificationManagerCompat.from(context)
        if (!allowed(context)) return
        val repo = (context.applicationContext as TTApplication).repository
        val state = repo.dao.tracking()
        if (state?.taskId == null) {
            manager.cancel(TRACKING_ID)
            return
        }
        val title = repo.dao.task(state.taskId)?.title ?: "Time tracking"
        val elapsed = repo.checkTime().sessionMs
        val text = if (revealElapsed || !state.running) "Elapsed " + TimeMath.format(elapsed)
        else "Running"
        val open = PendingIntent.getActivity(context, 0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_tracking)
            .setColor(0xff00d9e8.toInt())
            .setContentTitle(title).setContentText(text)
            .setWhen(System.currentTimeMillis() - elapsed)
            .setShowWhen(state.running)
            .setUsesChronometer(state.running)
            .setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_STOPWATCH)
            .setOnlyAlertOnce(true)
            .setOngoing(state.running)
            .setRequestPromotedOngoing(state.running)
            .addAction(0, if (state.running) "Pause" else "Resume",
                TrackerWidget.pending(context, TrackerWidget.ACTION_TOGGLE, 1))
            .addAction(0, "Check Time",
                TrackerWidget.pending(context, TrackerWidget.ACTION_CHECK, 3))
            .addAction(0, "Stop",
                TrackerWidget.pending(context, TrackerWidget.ACTION_STOP, 2))
            .build()
        post(manager, TRACKING_ID, notification)
    }

    private fun post(manager: NotificationManagerCompat, id: Int, notification: Notification) {
        try {
            manager.notify(id, notification)
        } catch (_: SecurityException) {
            // Notification permission can be revoked between the permission check and posting.
        }
    }
}
