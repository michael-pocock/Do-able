package com.michaelp.doable.reminders

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.michaelp.doable.DoableApp
import com.michaelp.doable.R
import com.michaelp.doable.data.ReminderAlarm
import com.michaelp.doable.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.OffsetDateTime

/**
 * My reminders as local alarms (docs/PLAN.md, "Reminders and notifications"): an exact alarm per
 * reminder of mine on an open task, kept in step with the database, so they ring offline too.
 */
class ReminderScheduler(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val prefs = context.getSharedPreferences("reminders", Context.MODE_PRIVATE)

    /** Sets an alarm for each reminder still to come and cancels the ones no longer wanted. */
    @Synchronized
    fun sync(reminders: List<ReminderAlarm>, now: Long = System.currentTimeMillis()) {
        val wanted = plan(reminders, now)
        val before = prefs.getStringSet(KEY_SCHEDULED, emptySet()).orEmpty()
        for (taskId in before - wanted.keys) alarms.cancel(ringIntent(taskId, null))
        for ((taskId, entry) in wanted) {
            val (at, alarm) = entry
            val pending = ringIntent(taskId, alarm)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarms.canScheduleExactAlarms()) {
                    alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending) // may come a little late
                } else {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Exact alarm refused, using an inexact one", e)
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            }
        }
        prefs.edit { putStringSet(KEY_SCHEDULED, wanted.keys) }
    }

    /** Forgets every alarm, for signing out. */
    fun cancelAll() {
        for (taskId in prefs.getStringSet(KEY_SCHEDULED, emptySet()).orEmpty()) alarms.cancel(ringIntent(taskId, null))
        prefs.edit { remove(KEY_SCHEDULED) }
    }

    private fun ringIntent(taskId: String, alarm: ReminderAlarm?): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction(ReminderReceiver.ACTION_RING)
            .setData(Uri.parse("doable://task/$taskId")) // one alarm per task
        if (alarm != null) {
            intent.putExtra(ReminderReceiver.EXTRA_TITLE, alarm.title).putExtra(ReminderReceiver.EXTRA_LIST, alarm.listName)
        }
        return PendingIntent.getBroadcast(
            context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val TAG = "DoableReminders"
        private const val KEY_SCHEDULED = "scheduled"
        private const val KEY_ASKED_EXACT = "asked_exact"

        /**
         * Android 14 and later don't let apps set exact alarms until the person allows it. Opens
         * that setting once; without it reminders still ring, a few minutes late at most.
         */
        fun askForExactAlarms(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
            val alarms = context.getSystemService(AlarmManager::class.java)
            val prefs = context.getSharedPreferences("reminders", Context.MODE_PRIVATE)
            if (alarms.canScheduleExactAlarms() || prefs.getBoolean(KEY_ASKED_EXACT, false)) return
            prefs.edit { putBoolean(KEY_ASKED_EXACT, true) }
            runCatching {
                context.startActivity(
                    Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")),
                )
            }
        }

        /** The alarms to set: task id to (time in epoch ms, reminder), only those still to come. */
        fun plan(reminders: List<ReminderAlarm>, now: Long): Map<String, Pair<Long, ReminderAlarm>> =
            reminders.mapNotNull { r ->
                val at = runCatching { OffsetDateTime.parse(r.remindAt).toInstant().toEpochMilli() }.getOrNull()
                if (at == null || at <= now) null else r.taskId to (at to r)
            }.toMap()
    }
}

/** Rings a reminder, and handles its Complete and Snooze buttons. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val taskId = intent.data?.lastPathSegment ?: return
        when (intent.action) {
            ACTION_RING -> show(context, taskId, intent.getStringExtra(EXTRA_TITLE) ?: "Reminder", intent.getStringExtra(EXTRA_LIST))
            ACTION_COMPLETE, ACTION_SNOOZE -> {
                NotificationManagerCompat.from(context).cancel(taskId.hashCode())
                val app = context.applicationContext as? DoableApp ?: return
                val done = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val repo = app.container.repo
                        if (intent.action == ACTION_COMPLETE) {
                            repo.setCompleted(taskId, true)
                        } else {
                            repo.setReminder(taskId, OffsetDateTime.now().plusMinutes(SNOOZE_MINUTES).withNano(0))
                        }
                    } finally {
                        done.finish()
                    }
                }
            }
        }
    }

    private fun show(context: Context, taskId: String, title: String, listName: String?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        createChannel(context)
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse("doable://task/$taskId")),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        fun action(action: String) = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, ReminderReceiver::class.java).setAction(action).setData(Uri.parse("doable://task/$taskId")),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(listName)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(0, "Complete", action(ACTION_COMPLETE))
            .addAction(0, "Snooze 1 hour", action(ACTION_SNOOZE))
            .build()
        try {
            NotificationManagerCompat.from(context).notify(taskId.hashCode(), notification)
        } catch (e: SecurityException) {
            Log.w("DoableReminders", "Notifications are off", e)
        }
    }

    companion object {
        const val ACTION_RING = "com.michaelp.doable.reminder.RING"
        const val ACTION_COMPLETE = "com.michaelp.doable.reminder.COMPLETE"
        const val ACTION_SNOOZE = "com.michaelp.doable.reminder.SNOOZE"
        const val EXTRA_TITLE = "title"
        const val EXTRA_LIST = "list"
        private const val CHANNEL = "reminders"
        private const val SNOOZE_MINUTES = 60L

        fun createChannel(context: Context) {
            val channel = NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Reminders you set on tasks" }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }
}

/** Alarms are lost when the phone restarts or the app is updated: set them again. */
class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // After a restart or an update, or once exact alarms are allowed.
        if (intent.action !in SET_AGAIN) return
        val app = context.applicationContext as? DoableApp ?: return
        val done = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                app.container.reminders.sync(app.container.db.dao().reminderAlarms())
            } finally {
                done.finish()
            }
        }
    }

    private companion object {
        val SET_AGAIN = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
        )
    }
}
