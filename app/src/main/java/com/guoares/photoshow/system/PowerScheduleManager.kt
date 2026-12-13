package com.guoares.photoshow.system

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.guoares.photoshow.domain.model.SlideshowSettings
import java.time.LocalTime
import java.time.ZonedDateTime

class PowerScheduleManager(private val context: Context) {

    fun isCurrentlySleepTime(settings: SlideshowSettings, now: LocalTime = LocalTime.now()): Boolean {
        if (!settings.nightScheduleEnabled) return false
        val sleep = LocalTime.of(settings.sleepHour.coerceIn(0, 23), settings.sleepMinute.coerceIn(0, 59))
        val wake = LocalTime.of(settings.wakeHour.coerceIn(0, 23), settings.wakeMinute.coerceIn(0, 59))
        return PowerScheduleCalculator.isInSleepWindow(now, sleep, wake)
    }

    fun syncWakeAlarm(settings: SlideshowSettings) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = createWakePendingIntent()
        if (!settings.nightScheduleEnabled) {
            alarmManager.cancel(pi)
            return
        }
        val wakeTime = LocalTime.of(settings.wakeHour.coerceIn(0, 23), settings.wakeMinute.coerceIn(0, 59))
        val triggerAtMillis = PowerScheduleCalculator.nextWakeTimeMillis(ZonedDateTime.now(), wakeTime)

        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }

        if (canExact) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            } else {
                alarmManager.setExact(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            }
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            } else {
                alarmManager.set(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            }
        }
    }

    private fun createWakePendingIntent(): PendingIntent {
        val intent = Intent(context, WakeAlarmReceiver::class.java).apply {
            action = ACTION_WAKE_UP_FRAME
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, REQUEST_CODE_WAKE, intent, flags)
    }

    companion object {
        const val ACTION_WAKE_UP_FRAME = "com.guoares.photoshow.ACTION_WAKE_UP_FRAME"
        private const val REQUEST_CODE_WAKE = 2001
    }
}
