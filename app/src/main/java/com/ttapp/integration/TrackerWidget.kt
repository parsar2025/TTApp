package com.ttapp.integration

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import com.ttapp.MainActivity
import com.ttapp.R
import com.ttapp.TTApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

class TrackerWidget : AppWidgetProvider() {
    override fun onAppWidgetOptionsChanged(
        context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle
    ) {
        onUpdate(context, manager, intArrayOf(appWidgetId))
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { refresh(context) } finally { pending.finish() }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action !in listOf(ACTION_TOGGLE, ACTION_CHECK, ACTION_STOP)) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repo = (context.applicationContext as TTApplication).repository
                val primary = repo.dao.allActiveTrackers().firstOrNull()
                when (intent.action) {
                    ACTION_TOGGLE -> {
                        if (primary != null) {
                            if (primary.running) repo.pause(primary.id)
                            else repo.resume(primary.id)
                        }
                    }
                    ACTION_STOP -> {
                        if (primary != null) repo.stop(primary.id)
                    }
                    ACTION_CHECK -> {
                        TrackerNotification.showElapsed(context)
                        return@launch
                    }
                }
                refresh(context)
                TrackerNotification.sync(context)
            } finally { pending.finish() }
        }
    }

    companion object {
        const val ACTION_TOGGLE = "com.ttapp.TOGGLE"
        const val ACTION_STOP = "com.ttapp.STOP"
        const val ACTION_CHECK = "com.ttapp.CHECK"

        fun pending(context: Context, action: String, requestCode: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context, requestCode,
                Intent(context, TrackerWidget::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        suspend fun refresh(context: Context) {
            val repo = (context.applicationContext as TTApplication).repository
            val trackers = repo.dao.allActiveTrackers()
            val primary = trackers.firstOrNull()
            val extra = (trackers.size - 1).coerceAtLeast(0)
            val baseTitle = primary?.taskId?.let { repo.dao.task(it)?.title } ?: "No active task"
            val title = if (extra > 0) "$baseTitle (+$extra)" else baseTitle
            val sessionStart = primary?.sessionId?.let { repo.dao.session(it)?.startedAt }
            val started = if (primary?.running == true)
                "Started " + DateFormat.getTimeInstance(DateFormat.SHORT)
                    .format(Date(sessionStart ?: primary.startWallMs))
            else if (primary != null) "Paused" else "Ready"

            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, TrackerWidget::class.java)
            val ids = manager.getAppWidgetIds(component)
            for (id in ids) {
                val view = RemoteViews(context.packageName, R.layout.widget_tracker)
                val options = manager.getAppWidgetOptions(id)
                val compact = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110) < 110 ||
                    options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250) < 200
                if (compact) {
                    val inset = (4 * context.resources.displayMetrics.density).toInt()
                    view.setViewPadding(R.id.widget_root, inset, 0, inset, 0)
                }
                view.setViewVisibility(R.id.widget_start, if (compact) View.GONE else View.VISIBLE)
                view.setTextViewText(R.id.widget_title, title)
                view.setTextViewText(R.id.widget_start, started)
                view.setTextViewText(
                    R.id.widget_toggle,
                    if (primary?.running == true) "Pause" else "Resume"
                )
                view.setOnClickPendingIntent(R.id.widget_toggle, pending(context, ACTION_TOGGLE, 1))
                view.setOnClickPendingIntent(R.id.widget_stop, pending(context, ACTION_STOP, 2))
                view.setOnClickPendingIntent(R.id.widget_check, pending(context, ACTION_CHECK, 3))
                view.setOnClickPendingIntent(
                    R.id.widget_title,
                    PendingIntent.getActivity(
                        context, 0, Intent(context, MainActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                )
                view.setViewVisibility(
                    R.id.widget_controls,
                    if (primary == null) View.GONE else View.VISIBLE
                )
                manager.updateAppWidget(id, view)
            }
        }
    }
}
