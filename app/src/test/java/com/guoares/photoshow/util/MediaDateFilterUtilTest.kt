package com.guoares.photoshow.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class MediaDateFilterUtilTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun `parses inclusive start and end millisecond bounds and handles reversed bounds`() {
        val startMs = MediaDateFilterUtil.parseStartOfDayMs("2025-05-01", zone)!!
        val endMs = MediaDateFilterUtil.parseEndOfDayMs("2025-05-01", zone)!!

        val exactStart = LocalDate.of(2025, 5, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val lateNight = LocalDateTime.of(2025, 5, 1, 23, 59, 59).atZone(zone).toInstant().toEpochMilli()
        val prevDayEnd = LocalDateTime.of(2025, 4, 30, 23, 59, 59).atZone(zone).toInstant().toEpochMilli()
        val nextDayStart = LocalDate.of(2025, 5, 2).atStartOfDay(zone).toInstant().toEpochMilli()

        assertTrue(MediaDateFilterUtil.matchesDateRange(exactStart, startMs, endMs))
        assertTrue(MediaDateFilterUtil.matchesDateRange(lateNight, startMs, endMs))
        assertFalse(MediaDateFilterUtil.matchesDateRange(prevDayEnd, startMs, endMs))
        assertFalse(MediaDateFilterUtil.matchesDateRange(nextDayStart, startMs, endMs))
        assertFalse(MediaDateFilterUtil.matchesDateRange(0L, startMs, endMs))
        assertTrue(MediaDateFilterUtil.matchesDateRange(0L, null, null))

        // Reversed range normalizes automatically
        val (normStart, normEnd) = MediaDateFilterUtil.normalizeRangeMs("2025-05-10", "2025-05-01", zone)
        val may05 = LocalDate.of(2025, 5, 5).atStartOfDay(zone).toInstant().toEpochMilli()
        assertTrue(MediaDateFilterUtil.matchesDateRange(may05, normStart, normEnd))
        assertNull(MediaDateFilterUtil.parseStartOfDayMs("invalid-date", zone))
    }

    @Test
    fun `monthOverlapsDateRange accurately skips non-overlapping months and formats summary`() {
        val (startMs, endMs) = MediaDateFilterUtil.normalizeRangeMs("2025-03-15", "2025-05-10", zone)

        assertFalse(MediaDateFilterUtil.monthOverlapsDateRange("2025-02", startMs, endMs, zone))
        assertTrue(MediaDateFilterUtil.monthOverlapsDateRange("2025-03", startMs, endMs, zone))
        assertTrue(MediaDateFilterUtil.monthOverlapsDateRange("2025-04", startMs, endMs, zone))
        assertTrue(MediaDateFilterUtil.monthOverlapsDateRange("2025-05", startMs, endMs, zone))
        assertFalse(MediaDateFilterUtil.monthOverlapsDateRange("2025-06", startMs, endMs, zone))

        assertEquals("不限日期", MediaDateFilterUtil.formatRangeSummary("", ""))
        assertEquals("2025-01-01 起", MediaDateFilterUtil.formatRangeSummary("2025-01-01", ""))
        assertEquals("至 2025-12-31", MediaDateFilterUtil.formatRangeSummary("", "2025-12-31"))
        assertEquals("2025-01-01 至 2025-12-31", MediaDateFilterUtil.formatRangeSummary("2025-12-31", "2025-01-01"))
    }
}
