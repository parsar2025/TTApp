package com.ttapp.integration

import android.Manifest
import android.app.*
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ttapp.MainActivity
import com.ttapp.R
import com.ttapp.TTApplication
import com.ttapp.domain.TimeMath
import com.ttapp.ui.TTThemeId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object TrackerNotification {
    const val CHANNEL = "tracking_live"
    private const val LEGACY_CHANNEL = "tracking_state"
    const val TRACKING_ID = 20

    internal val ACCENT_COLOR: Int get() = TTThemeId.CYAN.notifAccentColor
    internal val CHIP_BG_COLOR: Int get() = TTThemeId.CYAN.notifChipBgColor

    private val updates = Mutex()
    private var revision = 0L

    fun channel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel(LEGACY_CHANNEL)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                "Live time tracker",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Session status for lock screen, Now Bar, and Always-On Display"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
    }

    fun canPostLiveUpdates(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 36) return true
        return NotificationManagerCompat.from(context).canPostPromotedNotifications()
    }

    fun openLiveUpdateSettings(context: Context) {
        val primary = if (Build.VERSION.SDK_INT >= 36) {
            Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else null
        val fallback = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            if (primary != null) context.startActivity(primary) else context.startActivity(fallback)
        } catch (_: ActivityNotFoundException) {
            try {
                context.startActivity(fallback)
            } catch (_: ActivityNotFoundException) {
                // Ignore if Settings activity cannot be resolved.
            }
        }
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

    internal fun buildNotification(
        context: Context,
        title: String,
        elapsedMs: Long,
        running: Boolean,
        revealElapsed: Boolean,
        extraActiveCount: Int = 0,
        appTheme: TTThemeId = TTThemeId.CYAN
    ): Notification {
        val extraSuffix = if (extraActiveCount > 0) " · +$extraActiveCount running" else ""
        val text = when {
            revealElapsed -> "Elapsed ${TimeMath.format(elapsedMs)}$extraSuffix"
            running -> "Running$extraSuffix"
            else -> "Paused$extraSuffix"
        }
        val criticalText = when {
            revealElapsed -> TimeMath.format(elapsedMs)
            extraActiveCount > 0 -> "${extraActiveCount + 1} live"
            running -> "Live"
            else -> "Paused"
        }
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val accentColor = appTheme.notifAccentColor
        val chipBgColor = appTheme.notifChipBgColor

        val nowBarExtras = Bundle().apply {
            putInt("android.ongoingActivityNoti.style", 1)
            putString("android.ongoingActivityNoti.primaryInfo", title)
            putString("android.ongoingActivityNoti.secondaryInfo", text)
            putString("android.ongoingActivityNoti.nowbarPrimaryInfo", title)
            putString("android.ongoingActivityNoti.nowbarSecondaryInfo", text)
            putInt("android.ongoingActivityNoti.chipBgColor", chipBgColor)
            putParcelable(
                "android.ongoingActivityNoti.chipIcon",
                Icon.createWithResource(context, R.drawable.ic_tracking)
            )
            putParcelable(
                "android.ongoingActivityNoti.nowbarIcon",
                Icon.createWithResource(context, R.drawable.ic_tracking)
            )
            putInt("android.ongoingActivityNoti.actionType", 1)
            putInt("android.ongoingActivityNoti.actionPrimarySet", 0)
        }

        fun createBuilder(): NotificationCompat.Builder =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_tracking)
                .setColor(accentColor)
                .setContentTitle(title)
                .setContentText(text)
                .setShowWhen(false)
                .setUsesChronometer(false)
                .setShortCriticalText(criticalText)
                .setContentIntent(open)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_STOPWATCH)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setRequestPromotedOngoing(true)
                .addExtras(nowBarExtras)
                .addAction(
                    if (running) R.drawable.ic_action_pause else R.drawable.ic_action_play,
                    if (running) "Pause" else "Continue",
                    TrackerWidget.pending(context, TrackerWidget.ACTION_TOGGLE, 1)
                )
                .addAction(
                    R.drawable.ic_action_time,
                    "Show Time",
                    TrackerWidget.pending(context, TrackerWidget.ACTION_CHECK, 3)
                )
                .addAction(
                    R.drawable.ic_action_stop,
                    "Stop",
                    TrackerWidget.pending(context, TrackerWidget.ACTION_STOP, 2)
                )

        val publicVersion = createBuilder().build()
        return createBuilder()
            .setPublicVersion(publicVersion)
            .build()
    }

    private suspend fun render(context: Context, revealElapsed: Boolean = false) {
        channel(context)
        val manager = NotificationManagerCompat.from(context)
        if (!allowed(context)) return
        val repo = (context.applicationContext as TTApplication).repository
        val trackers = repo.dao.allActiveTrackers()
        val primary = trackers.firstOrNull()
        if (primary == null) {
            manager.cancel(TRACKING_ID)
            return
        }
        val title = repo.dao.task(primary.taskId)?.title ?: "Time tracking"
        val elapsedMs = if (revealElapsed) repo.checkTime(primary.id).sessionMs else 0L
        val extraCount = (trackers.size - 1).coerceAtLeast(0)
        val theme = TTThemeId.fromId(repo.getAppThemeId())
        val notification = buildNotification(
            context = context,
            title = title,
            elapsedMs = elapsedMs,
            running = primary.running,
            revealElapsed = revealElapsed,
            extraActiveCount = extraCount,
            appTheme = theme
        )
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
