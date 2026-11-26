package com.meditag

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

class MediTagApp : Application() {
    // Android 8–12: textos de avisos y receptores en el idioma elegido en la app
    override fun attachBaseContext(base: Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onCreate() {
        super.onCreate()
        MedRepo.init(this)
        Notifications.createChannels(this)
        AutoUpdate.createChannel(this)
        AutoUpdate.schedule(this)
        AutoBackup.schedule(this)
    }
}

object Notifications {
    const val CH_ALARM = "alarm"
    const val CH_REMIND = "reminder"
    const val ALARM_NOTIF_ID = 1
    const val CH_ALARM_DND = "alarm_dnd"
    fun reminderId(medId: Int, slot: Int) = 100_000 + Occ.key(medId, slot)
    fun missedId(medId: Int, slot: Int) = 200_000 + Occ.key(medId, slot)

    /** Canal de la alarma: si hay acceso a No molestar, uno que se lo salta. */
    fun alarmChannel(ctx: Context): String =
        if (ctx.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted) CH_ALARM_DND else CH_ALARM

    fun createChannels(base: Context) {
        val ctx = Lang.wrap(base)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_ALARM, ctx.getString(R.string.ch_alarm), NotificationManager.IMPORTANCE_HIGH).apply {
                description = ctx.getString(R.string.ch_alarm_desc)
                setSound(null, null) // el sonido lo genera el servicio
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
        if (nm.isNotificationPolicyAccessGranted && nm.getNotificationChannel(CH_ALARM_DND) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH_ALARM_DND, ctx.getString(R.string.ch_alarm_dnd), NotificationManager.IMPORTANCE_HIGH).apply {
                    description = ctx.getString(R.string.ch_alarm_dnd_desc)
                    setSound(null, null)
                    enableVibration(false)
                    setBypassDnd(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
            )
        }
        nm.createNotificationChannel(
            NotificationChannel(CH_REMIND, ctx.getString(R.string.ch_reminders), NotificationManager.IMPORTANCE_HIGH).apply {
                description = ctx.getString(R.string.ch_reminders_desc)
            }
        )
    }

    private fun canNotify(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

    fun showReminder(base: Context, med: Medication, i: Int) {
        val ctx = Lang.wrap(base)
        if (!canNotify(ctx)) return
        val pi = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, CH_REMIND)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(med.kind.reminder(ctx, med.name))
            .setContentText(
                ctx.getString(
                    when {
                        med.isMeasurement && med.usesAlarm -> R.string.notif_reminder_measure
                        med.isMeasurement -> R.string.notif_reminder_measure_noalarm
                        med.usesAlarm -> R.string.notif_reminder_scan
                        else -> R.string.notif_reminder_scan_noalarm
                    }, fmt(med.slots[i].end)
                )
            )
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(reminderId(med.id, i), n)
        } catch (_: SecurityException) { }
    }

    /** Aviso fijo de toma sin respuesta (se quita al escanear o cancelar la toma). */
    fun showMissed(base: Context, med: Medication, i: Int, text: String, fullScreen: Boolean = true) {
        val ctx = Lang.wrap(base)
        if (!canNotify(ctx)) return
        // Pantalla de aviso: con la pantalla apagada se abre ya sobre el bloqueo (sin encenderla),
        // así es lo primero que se ve al coger el móvil.
        val pi = PendingIntent.getActivity(
            ctx, 2,
            Intent(ctx, MissedActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, CH_REMIND)
            .setSmallIcon(R.drawable.ic_notif)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .apply { if (fullScreen) setFullScreenIntent(pi, true) }
            .setContentTitle(ctx.getString(R.string.notif_pending, med.name + med.slotSuffix(i)))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(missedId(med.id, i), n)
        } catch (_: SecurityException) { }
    }

    fun alarmNotification(base: Context, names: String): Notification {
        val ctx = Lang.wrap(base)
        val pi = PendingIntent.getActivity(
            ctx, 1,
            Intent(ctx, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(ctx, alarmChannel(ctx))
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(ctx.getString(R.string.notif_alarm_title))
            .setContentText(ctx.getString(R.string.notif_alarm_text, names))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .build()
    }
}
