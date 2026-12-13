package com.guoares.photoshow.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class PowerScheduleCalculatorTest {

    @Test
    fun `cross-midnight sleep window handles night and morning boundaries`() {
        val sleep = LocalTime.of(23, 0)
        val wake = LocalTime.of(7, 0)

        assertFalse(PowerScheduleCalculator.isInSleepWindow(LocalTime.of(22, 59), sleep, wake))
        assertTrue(PowerScheduleCalculator.isInSleepWindow(LocalTime.of(23, 0), sleep, wake))
        assertTrue(PowerScheduleCalculator.isInSleepWindow(LocalTime.of(0, 30), sleep, wake))
        assertTrue(PowerScheduleCalculator.isInSleepWindow(LocalTime.of(6, 59), sleep, wake))
        assertFalse(PowerScheduleCalculator.isInSleepWindow(LocalTime.of(7, 0), sleep, wake))
        assertFalse(PowerScheduleCalculator.isInSleepWindow(LocalTime.of(14, 0), sleep, wake))
    }

    @Test
    fun `same-day sleep window works accurately`() {
        val sleep = LocalTime.of(13, 0)
        val wake = LocalTime.of(15, 0)

        assertFalse(PowerScheduleCalculator.isInSleepWindow(LocalTime.of(12, 59), sleep, wake))
        assertTrue(PowerScheduleCalculator.isInSleepWindow(LocalTime.of(13, 30), sleep, wake))
        assertFalse(PowerScheduleCalculator.isInSleepWindow(LocalTime.of(15, 0), sleep, wake))
    }

    @Test
    fun `nextWakeTimeMillis schedules today if wake time has not passed, else tomorrow`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val wake = LocalTime.of(7, 0)

        val at2330 = ZonedDateTime.of(2026, 12, 13, 23, 30, 0, 0, zone)
        val expectedTomorrow = ZonedDateTime.of(2026, 12, 14, 7, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expectedTomorrow, PowerScheduleCalculator.nextWakeTimeMillis(at2330, wake))

        val at0530 = ZonedDateTime.of(2026, 12, 13, 5, 30, 0, 0, zone)
        val expectedToday = ZonedDateTime.of(2026, 12, 13, 7, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expectedToday, PowerScheduleCalculator.nextWakeTimeMillis(at0530, wake))
    }
}
