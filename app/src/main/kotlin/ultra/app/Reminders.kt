package ultra.app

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
import androidx.core.app.NotificationCompat
import ultra.core.Reminder

const val EXTRA_REMINDER = "reminder"
/** On an alarm that starts a recording. */
private const val EXTRA_RECORD = "record"
private const val CHANNEL = "reminders"

/** Sets the alarms behind programme reminders, a minute before the start. */
class Reminders(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    fun set(r: Reminder, record: Boolean = false) {
        val at = maxOf(r.programme.start - 60_000, System.currentTimeMillis() + 500)
        if (Build.VERSION.SDK_INT in 31..32 && !alarms.canScheduleExactAlarms()) alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(r, record))
        else alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(r, record))
    }

    fun cancel(r: Reminder, record: Boolean = false) = alarms.cancel(intent(r, record))

    private fun intent(r: Reminder, record: Boolean) = PendingIntent.getBroadcast(
        context, 0, Intent(context, ReminderReceiver::class.java).setData(Uri.parse((if (record) "record:" else "reminder:") + Uri.encode(r.id))).putExtra(if (record) EXTRA_RECORD else EXTRA_REMINDER, r.id), PendingIntent.FLAG_IMMUTABLE,
    )
}

fun canNotify(context: Context) = Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as UltraApp
        val user = app.store.user()
        intent.getStringExtra(EXTRA_RECORD)?.let { id ->
            val r = user.plans.firstOrNull { it.id == id } ?: return
            Words.use(user.language)
            return app.model.record(r)
        }
        val id = intent.getStringExtra(EXTRA_REMINDER)
        if (id == null) {
            // The device was restarted or the app was updated, which clears all alarms.
            if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                user.reminders.filter { it.programme.start > System.currentTimeMillis() }.forEach { app.reminders.set(it) }
                user.plans.filter { it.programme.end > System.currentTimeMillis() }.forEach { app.reminders.set(it, true) }
            }
            return
        }
        val r = user.reminders.firstOrNull { it.id == id } ?: return
        if (app.visible) app.model.due = r else { Words.use(user.language); notify(context, r) }
    }

    private fun notify(context: Context, r: Reminder) {
        if (!canNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, tr("Programme reminders"), NotificationManager.IMPORTANCE_HIGH))
        val open = Intent(context, MainActivity::class.java).setData(Uri.parse("reminder:" + Uri.encode(r.id))).putExtra(EXTRA_REMINDER, r.id)
        manager.notify(
            r.id, 1,
            NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(r.programme.title).setContentText(tr("%1\$s, %2\$s", r.item.name, clock(r.programme.start)))
                .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
                .setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).build(),
        )
    }
}
