package plateit

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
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
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val CHANNEL = "plateit_reminders"
private const val ACTION_REMINDER_FIRE = "plateit.REMINDER_FIRE"
private const val ACTION_REMINDER_SNOOZE = "plateit.REMINDER_SNOOZE"
private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
private val worker = Executors.newSingleThreadExecutor()

private fun Context.notifications() = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

internal fun remindersAllowed(context: Context): Boolean {
    val manager = context.notifications()
    return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
}

private fun reminderUri(id: String) = Uri.Builder().scheme("plateit").authority("reminder").appendPath(id).build()

private fun Context.broadcast(action: String, id: String, due: Long = 0, snoozed: Boolean = false): PendingIntent {
    val uri = if (snoozed) reminderUri(id).buildUpon().query("snooze").build() else reminderUri(id)
    val intent = Intent(this, ReminderReceiver::class.java).setAction(action).setData(uri).putExtra("due", due)
    return PendingIntent.getBroadcast(this, 0, intent, FLAGS)
}

internal fun postReminder(context: Context, rule: ReminderRule) {
    if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    if (!remindersAllowed(context)) return
    val manager = context.notifications()
    manager.createNotificationChannel(NotificationChannel(CHANNEL, "Meal & measurement reminders", NotificationManager.IMPORTANCE_DEFAULT))
    val route = if (rule.targetKind == "meal") "Log food" else "Track"
    val open = Intent(context, MainActivity::class.java).setData(reminderUri(rule.id))
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra("reminder_route_title", route).putExtra("reminder_route_arg", rule.targetKey)
    val notification = Notification.Builder(context, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_popup_reminder)
        .setCategory(Notification.CATEGORY_REMINDER)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setContentTitle(rule.title)
        .setContentText(if (rule.targetKind == "meal") "Log this meal" else "Add a reading")
        .setContentIntent(PendingIntent.getActivity(context, 0, open, FLAGS))
        .setAutoCancel(true)
    if (rule.enabled) {
        val snooze = context.broadcast(ACTION_REMINDER_SNOOZE, rule.id)
        notification.addAction(Notification.Action.Builder(null, "Snooze 30 min", snooze).build())
    }
    manager.notify(rule.id, 0, notification.build())
}

private fun AlarmManager.schedule(due: Long, alarm: PendingIntent) {
    try {
        if (Build.VERSION.SDK_INT < 31 || canScheduleExactAlarms()) {
            setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, alarm)
            return
        }
    } catch (_: SecurityException) {
        Log.w("Reminders", "Exact alarm access changed. Using inexact delivery.")
    }
    setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, alarm)
}

private class ReminderAlarms(private val context: Context, private val diary: Diary) {
    private val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val scheduled = context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE)
    private val quiet = QuietHours(diary)
    private val rules = parseReminders(diary).filter { it.enabled && it.available(diary) }.associateBy { it.id }
    private val now = System.currentTimeMillis()
    private val zone = ZoneId.systemDefault()

    private fun cancel(id: String) {
        alarms.cancel(context.broadcast(ACTION_REMINDER_FIRE, id))
        alarms.cancel(context.broadcast(ACTION_REMINDER_FIRE, id, snoozed = true))
        context.notifications().cancel(id, 0)
        scheduled.edit().remove(id).apply()
    }

    private fun schedule(rule: ReminderRule) {
        val due = quiet.next(rule, now, zone) ?: return cancel(rule.id)
        alarms.schedule(due, context.broadcast(ACTION_REMINDER_FIRE, rule.id, due))
    }

    private fun snooze(id: String, due: Long) {
        alarms.schedule(due, context.broadcast(ACTION_REMINDER_FIRE, id, due, snoozed = true))
        scheduled.edit().putLong(id, due).apply()
    }

    fun syncReminders() {
        (scheduled.all.keys - rules.keys).forEach(::cancel)
        for (rule in rules.values) {
            schedule(rule)
            val until = scheduled.getLong(rule.id, 0)
            if (until > now) snooze(rule.id, until)
            else scheduled.edit().putLong(rule.id, 0).apply()
        }
    }

    fun receive(intent: Intent) {
        val id = intent.data?.lastPathSegment ?: return
        val rule = rules[id] ?: return cancel(id)
        if (intent.action == ACTION_REMINDER_SNOOZE) {
            context.notifications().cancel(id, 0)
            snooze(id, now + TimeUnit.MINUTES.toMillis(30))
            return
        }
        val due = intent.getLongExtra("due", 0)
        val snoozed = intent.data?.query == "snooze"
        if (snoozed) {
            if (due != scheduled.getLong(id, 0)) return
            scheduled.edit().putLong(id, 0).apply()
        } else schedule(rule)
        if (quiet.canDeliver(rule, diary, now, due, zone, snoozed)) postReminder(context, rule)
    }
}

fun syncReminders(context: Context, diary: Diary) {
    val application = context.applicationContext
    worker.execute { ReminderAlarms(application, diary).syncReminders() }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val application = context.applicationContext
        worker.execute {
            try {
                val diary = Store(application).use { it.load(0) } ?: Diary()
                val alarms = ReminderAlarms(application, diary)
                when (intent.action) {
                    ACTION_REMINDER_FIRE, ACTION_REMINDER_SNOOZE -> alarms.receive(intent)
                    Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> alarms.syncReminders()
                }
            } catch (error: Exception) {
                Log.e("Reminders", "Could not process reminder: ${error.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
        }
    }
}
