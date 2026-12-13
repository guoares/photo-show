package com.guoares.photoshow.system

import java.time.LocalTime
import java.time.ZonedDateTime

object PowerScheduleCalculator {

    fun isInSleepWindow(
        now: LocalTime,
        sleepTime: LocalTime,
        wakeTime: LocalTime
    ): Boolean {
        if (sleepTime == wakeTime) return false
        return if (sleepTime.isAfter(wakeTime)) {
            // Crosses midnight, e.g. 23:00 -> 07:00
            !now.isBefore(sleepTime) || now.isBefore(wakeTime)
        } else {
            // Same-day window, e.g. 13:00 -> 15:00
            !now.isBefore(sleepTime) && now.isBefore(wakeTime)
        }
    }

    fun nextWakeTimeMillis(
        now: ZonedDateTime,
        wakeTime: LocalTime
    ): Long {
        var target = now.toLocalDate().atTime(wakeTime).atZone(now.zone)
        if (!target.isAfter(now)) {
            target = target.plusDays(1)
        }
        return target.toInstant().toEpochMilli()
    }
}
